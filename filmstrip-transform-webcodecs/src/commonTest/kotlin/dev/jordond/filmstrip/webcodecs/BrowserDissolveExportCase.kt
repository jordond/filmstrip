@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferTarget
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Output
import dev.jordond.filmstrip.webcodecs.internal.interop.Quality
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSource
import dev.jordond.filmstrip.webcodecs.internal.interop.WebMOutputFormat
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import io.kotest.assertions.fail
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
abstract class BrowserDissolveExportCase {
  internal inner class Run(
    val plan: ResolvedComposition,
    val frames: List<OutputFrame>,
    val decoded: List<List<OutputFrame>>,
  ) {
    fun edgeInto(index: Int): ResolvedTransition =
      plan.tracks
        .first()
        .clips[index]
        .transitionIn
        .shouldNotBeNull()

    fun sourceRead(
      clipIndex: Int,
      slot: Long,
    ): Rgb {
      val clip = plan.tracks.first().clips[clipIndex]
      val source = decoded[clip.sourceIndex]
      val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, RATE, clip.runStart)
      val index = nearestSourceFrame(source.map { it.timestampUs.microseconds }, time).shouldNotBeNull()
      return source[index].at(MIDDLE, MIDDLE)
    }

    fun assertPure(
      outgoing: Int,
      slot: Long,
      where: String,
    ) {
      val read = frames.read(slot)
      val expected = sourceRead(outgoing, slot)
      withClue("$where: slot $slot read $read where the source reads $expected") {
        read.isNear(expected, ENCODE) shouldBe true
      }
    }

    fun assertWindow(
      into: Int,
      k: Int,
      where: String,
    ) {
      val edge = edgeInto(into)
      val slot = edge.slots.first + k
      val weight = transitionProgressAt(slot, edge.slots, edge.easing)
      val from = sourceRead(into - 1, slot)
      val to = sourceRead(into, slot)
      val expected = dissolvedRgb(from, to, weight)
      val rivals =
        mapOf(
          "the earlier side alone" to from,
          "the later side alone" to to,
          "the sides swapped" to dissolvedRgb(to, from, weight),
          "the earlier side one slot on" to dissolvedRgb(sourceRead(into - 1, slot + 1), to, weight),
          "the later side one slot on" to dissolvedRgb(from, sourceRead(into, slot + 1), weight),
        )
      rivals.forEach { (name, rival) ->
        withClue("$where: the fixture cannot tell $name ($rival) from the mix $expected") {
          (rival.distanceTo(expected) > 2 * ENCODE) shouldBe true
        }
      }
      val read = frames.read(slot)
      withClue("$where: slot $slot read $read where the shared mix at $weight is $expected") {
        read.isNear(expected, ENCODE) shouldBe true
      }
    }

    fun assertWindowAgainstPureSlots(
      into: Int,
      k: Int,
      where: String,
    ) {
      val edge = edgeInto(into)
      val slot = edge.slots.first + k
      val weight = transitionProgressAt(slot, edge.slots, edge.easing)
      val from = frames.read(edge.slots.first - 1)
      val to = frames.read(edge.slots.last + 1)
      val expected = dissolvedRgb(from, to, weight)
      withClue("$where: the sources cannot tell the sides apart") {
        (from.distanceTo(to) > 4 * ENCODE) shouldBe true
      }
      withClue("$where: the mix cannot be told from the later side") {
        (expected.distanceTo(to) > 2 * ENCODE) shouldBe true
      }
      withClue("$where: the mix cannot be told from the earlier side") {
        (expected.distanceTo(from) > 2 * ENCODE) shouldBe true
      }
      val read = frames.read(slot)
      withClue("$where: slot $slot read $read where the shared mix of $from and $to at $weight is $expected") {
        read.isNear(expected, ENCODE) shouldBe true
      }
    }
  }

  internal suspend fun twoClips(): Run {
    val fade = Transition(TransitionKind.Dissolve, WINDOW)
    val composition =
      Composition(
        tracks = listOf(Track(listOf(Clip(clipA()), Clip(clipB()).withTransitionIn(fade)))),
        audio = AudioSpec.Remove,
      )
    return runOf(composition)
  }

  internal suspend fun runOf(
    composition: Composition,
    spec: ExportSpec = SPEC,
    decodeSources: Boolean = true,
  ): Run {
    val plan =
      webCodecsExportEngine(
        components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
        prober = BrowserProber(),
      ).resolve(composition, spec)
        .shouldBeInstanceOf<ResolveResult.Resolved>()
        .composition
    val frames = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), spec)))
    val decoded =
      if (decodeSources) {
        composition.tracks
          .first()
          .clips
          .map { decodeFrames(it.source) }
      } else {
        emptyList()
      }
    return Run(plan, frames, decoded)
  }

  internal suspend fun clipA(): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, RATE) { index, _ -> colourA(index) })

  internal suspend fun clipB(): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, FRAMES, RATE) { index, _ -> colourB(index) })

  internal suspend fun clipC(frames: Int = FRAMES): MediaSource =
    MediaSource.ofBytes(makeClip(WIDTH, HEIGHT, frames, RATE) { index, _ -> colourC(index) })

  internal suspend fun hdrSource(nits: FloatArray): ByteArray =
    makeHdrClip(HdrTransfer.Pq, WIDTH, HEIGHT, FRAMES, RATE) { _ -> nits }

  internal suspend fun alphaWebm(alpha: Int): ByteArray {
    val target = BufferTarget()
    val output = Output(JsOptions().put("format", WebMOutputFormat()).put("target", target).build())
    val video =
      VideoSampleSource(
        JsOptions()
          .put("codec", "vp9")
          .put("alpha", "keep")
          .put("quality", Quality(JsOptions().put("bitrate", FIXTURE_BITRATE).build()))
          .put("keyFrameInterval", 1.0)
          .build(),
      )
    output.addVideoTrack(video, JsOptions().put("frameRate", RATE.toDouble()).build())
    output.start().await()
    val colour = if (alpha == ALPHA_A) ALPHA_RED else ALPHA_BLUE
    val pixels = ByteArray(WIDTH * HEIGHT * RGBA_CHANNELS)
    for (i in 0 until WIDTH * HEIGHT) {
      pixels[i * RGBA_CHANNELS] = colour.red.toByte()
      pixels[i * RGBA_CHANNELS + 1] = colour.green.toByte()
      pixels[i * RGBA_CHANNELS + 2] = colour.blue.toByte()
      pixels[i * RGBA_CHANNELS + 3] = alpha.toByte()
    }
    for (index in 0 until FRAMES) {
      val sample =
        VideoSample(
          pixels.toUint8Array(),
          JsOptions()
            .put("format", "RGBA")
            .put("codedWidth", WIDTH)
            .put("codedHeight", HEIGHT)
            .put("timestamp", index.toDouble() / RATE.toDouble())
            .put("duration", 1.0 / RATE.toDouble())
            .build(),
        )
      try {
        video.add(sample).await()
      } finally {
        sample.close()
      }
    }
    output.finalize().await()
    return (target.buffer ?: fail("the fixture muxer produced no buffer")).toByteArray()
  }

  internal fun List<OutputFrame>.read(slot: Long): Rgb = this[slot.toInt()].at(MIDDLE, MIDDLE)

  internal fun Rgb.distanceTo(other: Rgb): Int =
    maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))

  internal companion object {
    val RATE = FrameRate.of(25)
    val SPEC =
      ExportSpec(
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.None,
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        frameRate = RATE,
      )
    val TONE_MAP = SPEC.withHdr(HdrMode.ToneMapToSdr)
    val SLOT = 40.milliseconds
    val WINDOW = 200.milliseconds
    val LOOP_WINDOW = 120.milliseconds
    val TAIL = 120.milliseconds
    const val WIDTH = 64
    const val HEIGHT = 64
    const val FRAMES = 10
    const val BED_FRAMES = 40
    const val MIDDLE = 0.5
    const val MIDDLE_OF_FIVE = 2
    const val ENCODE = 4
    const val RAMP_END = 2.0
    const val STEP = 26
    const val FIRST = 8
    const val FIXTURE_BITRATE = 2_000_000
    const val RGBA_CHANNELS = 4
    const val ALPHA_A = 128
    const val ALPHA_B = 160
    val ALPHA_RED = Rgb(230, 40, 40)
    val ALPHA_BLUE = Rgb(40, 40, 230)
    val HDR_A = floatArrayOf(800f, 300f, 100f)
    val HDR_B = floatArrayOf(100f, 400f, 900f)
    val FILL = ArgbColor(0xFF204060)

    fun colourA(index: Int) = Rgb(FIRST + STEP * index, 242 - STEP * index, 20)

    fun colourB(index: Int) = Rgb(20, FIRST + STEP * index, 242 - STEP * index)

    fun colourC(index: Int) = Rgb(242 - STEP * index, 20, FIRST + STEP * index)
  }
}
