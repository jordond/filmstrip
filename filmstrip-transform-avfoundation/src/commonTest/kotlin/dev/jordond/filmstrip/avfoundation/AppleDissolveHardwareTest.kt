package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.copyFormatDescription
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoCodecTypeH264
import platform.AVFoundation.AVVideoCodecTypeHEVC
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoColorPrimaries_SMPTE_C
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_601_4
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.AVFoundation.naturalSize
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.kCMVideoCodecType_H264
import platform.CoreMedia.kCMVideoCodecType_HEVC
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private typealias MixCodes = Triple<Int, Int, Int>

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleDissolveHardwareTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `two clips dissolve by the shared mix on the compositor route`() =
    runTest(timeout = TIMEOUT) {
      val edit = pair(source(PLAIN, "plain"), source(OTHER, "other"))

      withExport(edit, "pair") { read ->
        drawnByCompositor(edit) shouldBe true
        val window = windowOf(edit, clip = 1)
        read.frames shouldBe RATE * 2 - window.slots.count()
        assertPureRamp(read, window)
      }
    }

  @Test
  fun `a frame outside the window reads as the same edit without the transition`() =
    runTest(timeout = TIMEOUT) {
      val first = source(PLAIN, "plain")
      val second = source(OTHER, "other")
      val plainEdit = pair(first, second, dissolved = false)

      withExport(plainEdit, "route-plain") { plain ->
        withExport(pair(first, second), "route") { read ->
          drawnByCompositor(plainEdit) shouldBe false
          val outgoing = plain.at(OUTSIDE)
          val incoming = plain.at(plain.frames - 1)
          withClue("a wrong side must miss by more than twice the route tolerance: $outgoing against $incoming") {
            (widest(outgoing, incoming) > 2 * ROUTE_TOLERANCE).shouldBeTrue()
          }
          assertNear(read.at(OUTSIDE), outgoing, "the outgoing clip before the window", ROUTE_TOLERANCE)
          assertNear(read.at(read.frames - 1), incoming, "the incoming clip after the window", ROUTE_TOLERANCE)
        }
      }
    }

  @Test
  fun `a last clip dissolved into fades out over its own tail`() =
    runTest(timeout = TIMEOUT) {
      val first = source(OTHER, "other")
      val second = source(PLAIN, "plain-long", LONG_FRAMES)
      val edit =
        compositionOf {
          clip(first) { trim(Duration.ZERO, 1.seconds) }
          clip(second) {
            trim(Duration.ZERO, 2.seconds)
            transitionIn(TransitionKind.Dissolve, WINDOW)
            transitionOut(TransitionKind.FadeThrough(COLOUR), TAIL)
          }
        }

      withExport(edit, "last") { read ->
        val into = windowOf(edit, clip = 1)
        val tail = windowOf(edit, clip = 1, out = true)
        val incoming = read.at((into.slots.last + 1).toInt())
        assertRamp(read, into, outgoing = { read.at(OUTSIDE) }, incoming = { incoming })
        assertSeparated(incoming, AUTHORED)
        assertRamp(read, tail, outgoing = { incoming }, incoming = { AUTHORED })
        assertNear(read.at(read.frames - 1), AUTHORED, "the last frame is the colour")
      }
    }

  @Test
  fun `clips of unlike sizes and rotations each dissolve in their own frame`() =
    runTest(timeout = TIMEOUT) {
      val turned = source(OTHER, "turned", width = TURNED_WIDTH, height = TURNED_HEIGHT, turned = true)
      val edit = pair(source(PLAIN, "plain"), turned)

      withExport(edit, "turned") { read ->
        val window = windowOf(edit, clip = 1)
        listOf(LEFT, BAR).forEach { x ->
          val incoming = read.at(read.frames - 1, x)
          assertSeparated(read.at(OUTSIDE, x), incoming)
          assertRamp(read, window, x, outgoing = { read.at(OUTSIDE, x) }, incoming = { incoming })
        }
      }
    }

  @Test
  fun `an sd clip dissolves into a bt709 clip by the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val edit = pair(source(PLAIN, "sd", sd = true), source(OTHER, "other"))

      withExport(edit, "sd") { read -> assertPureRamp(read, windowOf(edit, clip = 1)) }
    }

  @Test
  fun `a clip dissolves into a ramped clip by the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val first = source(PLAIN, "plain")
      val second = source(OTHER, "other")
      val edit =
        compositionOf {
          clip(first) { trim(Duration.ZERO, 1.seconds) }
          clip(second) {
            trim(Duration.ZERO, 1.seconds)
            speed(RAMP)
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      withExport(edit, "ramped") { read -> assertPureRamp(read, windowOf(edit, clip = 1)) }
    }

  @Test
  fun `unlike codecs on the two lanes export the planned format either way round`() =
    runTest(timeout = TIMEOUT) {
      val avc = source(PLAIN, "plain")
      val hevc = source(OTHER, "hevc", codec = AVVideoCodecTypeHEVC)

      listOf(pair(avc, hevc) to "avc-hevc", pair(hevc, avc) to "hevc-avc").forEach { (edit, name) ->
        val planned = resolvedOf(edit).output
        withExport(edit, name) { read ->
          val track =
            AVURLAsset(uRL = NSURL.fileURLWithPath(read.path), options = null)
              .tracksWithMediaType(AVMediaTypeVideo)
              .single() as AVAssetTrack
          val format = track.copyFormatDescription().shouldNotBeNull()
          try {
            CMFormatDescriptionGetMediaSubType(format) shouldBe codecTypeOf(planned.videoCodec)
          } finally {
            CFRelease(format)
          }
          track.naturalSize.useContents { Size(width.toInt(), height.toInt()) } shouldBe planned.size
          assertPureRamp(read, windowOf(edit, clip = 1))
        }
      }
    }

  @Test
  fun `a tone mapped hdr clip dissolves into an sdr clip`() =
    runTest(timeout = TIMEOUT) {
      val hdr = MediaSource.ofPath(hdrFixture(HdrTransfer.Pq))
      val clip = source(THIRD, "third")

      fun edit(dissolved: Boolean): Composition =
        compositionOf {
          clip(hdr) { trim(Duration.ZERO, 500.milliseconds) }
          clip(clip) {
            trim(Duration.ZERO, 1.seconds)
            if (dissolved) transitionIn(TransitionKind.Dissolve, HDR_WINDOW)
          }
        }

      withExport(edit(dissolved = false), "hdr-plain", MAPPED) { plain ->
        withExport(edit(dissolved = true), "hdr", MAPPED) { read ->
          drawnByCompositor(edit(dissolved = true), MAPPED) shouldBe true
          val window = windowOf(edit(dissolved = true), clip = 1, spec = MAPPED)
          val incoming = read.at(read.frames - 1)
          assertSeparated(plain.at(window.slots.first.toInt()), incoming)
          assertRamp(read, window, outgoing = { slot -> plain.at(slot) }, incoming = { incoming })
        }
      }
    }

  @Test
  fun `three clips dissolve twice by the shared mix`() =
    runTest(timeout = TIMEOUT) {
      val first = source(PLAIN, "plain")
      val second = source(OTHER, "other")
      val third = source(THIRD, "third")
      val edit =
        compositionOf {
          clip(first) { trim(Duration.ZERO, 1.seconds) }
          clip(second) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, SHORT_WINDOW)
          }
          clip(third) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, SHORT_WINDOW)
          }
        }

      withExport(edit, "three") { read ->
        val first = windowOf(edit, clip = 1)
        val second = windowOf(edit, clip = 2)
        val between = read.at(((first.slots.last + second.slots.first) / 2).toInt())
        val last = read.at(read.frames - 1)
        assertSeparated(read.at(OUTSIDE), between)
        assertSeparated(between, last)
        assertRamp(read, first, outgoing = { read.at(OUTSIDE) }, incoming = { between })
        assertRamp(read, second, outgoing = { between }, incoming = { last })
      }
    }

  @Test
  fun `a looping primary dissolves from its last clip into its first on the next pass`() =
    runTest(timeout = TIMEOUT) {
      val first = source(PLAIN, "plain")
      val second = source(OTHER, "other")
      val edit =
        compositionOf {
          track {
            looping()
            clip(first) {
              trim(Duration.ZERO, 1.seconds)
              transitionIn(TransitionKind.Dissolve, SHORT_WINDOW)
            }
            clip(second) {
              trim(Duration.ZERO, 1.seconds)
              transitionIn(TransitionKind.Dissolve, SHORT_WINDOW)
            }
          }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(fixture("apple_export_a.mp4"))) { trim(TimeRange.of(Duration.ZERO, LOOP_RUN)) }
          }
        }

      withExport(edit, "looping") { read ->
        val clips = resolvedOf(edit).videoTrack?.clips.orEmpty()
        val wrap = checkNotNull(clips[2].transitionIn)
        (wrap.partner is TransitionPartner.Clip).shouldBeTrue()
        val into = checkNotNull(clips[1].transitionIn)
        val next = checkNotNull(clips[3].transitionIn)
        val outgoing = read.at(((into.slots.last + wrap.slots.first) / 2).toInt())
        val incoming = read.at(((wrap.slots.last + next.slots.first) / 2).toInt())
        assertSeparated(outgoing, incoming)
        assertRamp(read, wrap, outgoing = { outgoing }, incoming = { incoming })
      }
    }

  private fun pair(
    first: MediaSource,
    second: MediaSource,
    dissolved: Boolean = true,
  ): Composition =
    compositionOf {
      clip(first) { trim(Duration.ZERO, 1.seconds) }
      clip(second) {
        trim(Duration.ZERO, 1.seconds)
        if (dissolved) transitionIn(TransitionKind.Dissolve, WINDOW)
      }
    }

  private suspend fun withExport(
    composition: Composition,
    name: String,
    spec: ExportSpec = SPEC,
    body: suspend (Read) -> Unit,
  ) {
    val path = TestScratch.directory + "filmstrip-apple-dissolve-$name.mp4"
    filmstrip.exportOrFail(composition, spec, path)
    try {
      body(Read(path, videoSamplesOf(path).map { it.at }))
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private suspend fun resolvedOf(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): ResolvedComposition =
    withContext(Dispatchers.Default) {
      val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
      when (val result = avFoundationExportEngine(components).resolve(composition, spec)) {
        is ResolveResult.Refused -> error(result.error.message)
        is ResolveResult.Resolved -> result.composition
      }
    }

  private suspend fun windowOf(
    composition: Composition,
    clip: Int,
    out: Boolean = false,
    spec: ExportSpec = SPEC,
  ): ResolvedTransition {
    val laid = resolvedOf(composition, spec).videoTrack?.clips.orEmpty()[clip]
    return checkNotNull(if (out) laid.transitionOut else laid.transitionIn)
  }

  private suspend fun drawnByCompositor(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): Boolean = resolvedOf(composition, spec).toAvComposition().drawnByCompositor

  private fun assertPureRamp(
    read: Read,
    window: ResolvedTransition,
  ) {
    val outgoing = read.at(OUTSIDE)
    val incoming = read.at(read.frames - 1)
    assertSeparated(outgoing, incoming)
    assertRamp(read, window, outgoing = { outgoing }, incoming = { incoming })
  }

  private fun assertRamp(
    read: Read,
    window: ResolvedTransition,
    x: Float = LEFT,
    outgoing: (Int) -> MixCodes,
    incoming: (Int) -> MixCodes,
  ) {
    val slots = window.slots
    val count = (slots.last - slots.first + 1).toInt()
    listOf(count / 4 - 1, count / 2 - 1, count * 3 / 4 - 1).forEach { offset ->
      val slot = slots.first.toInt() + offset
      val progress = transitionProgressAt(slot.toLong(), slots, window.easing)
      assertNear(read.at(slot, x), mixed(outgoing(slot), incoming(slot), progress), "slot $slot at $x and $progress")
    }
  }

  private fun mixed(
    from: MixCodes,
    to: MixCodes,
    progress: Double,
  ): MixCodes =
    Triple(
      dissolvedCode(from.first, to.first, progress),
      dissolvedCode(from.second, to.second, progress),
      dissolvedCode(from.third, to.third, progress),
    )

  private fun assertNear(
    read: MixCodes,
    expected: MixCodes,
    what: String,
    tolerance: Int = READ_TOLERANCE,
  ) {
    withClue("$what read $read against $expected") { (widest(read, expected) <= tolerance).shouldBeTrue() }
  }

  private fun assertSeparated(
    one: MixCodes,
    other: MixCodes,
  ) {
    withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $one against $other") {
      (widest(one, other) * WEIGHT_STEP > 2 * READ_TOLERANCE).shouldBeTrue()
    }
  }

  private fun widest(
    one: MixCodes,
    other: MixCodes,
  ): Int = maxOf(abs(one.first - other.first), abs(one.second - other.second), abs(one.third - other.third))

  private fun codecTypeOf(codec: VideoCodec): UInt =
    when (codec) {
      VideoCodec.Hevc -> kCMVideoCodecType_HEVC
      else -> kCMVideoCodecType_H264
    }

  private suspend fun source(
    colour: MixCodes,
    name: String,
    frames: Int = FLAT_FRAMES,
    sd: Boolean = false,
    width: Int = WIDTH,
    height: Int = HEIGHT,
    codec: String? = null,
    turned: Boolean = false,
  ): MediaSource {
    val path = TestScratch.directory + "filmstrip-apple-dissolve-source-$name.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        val primaries = if (sd) AVVideoColorPrimaries_SMPTE_C else AVVideoColorPrimaries_ITU_R_709_2
        val matrix = if (sd) AVVideoYCbCrMatrix_ITU_R_601_4 else AVVideoYCbCrMatrix_ITU_R_709_2
        writeTaggedBars(
          path,
          frames,
          primaries.orEmpty(),
          matrix.orEmpty(),
          listOf(colour),
          width,
          height,
          codec ?: AVVideoCodecTypeH264,
          turned,
        )
      }
    }
    return MediaSource.ofPath(path)
  }

  private class Read(
    val path: String,
    private val times: List<Duration>,
  ) {
    val frames: Int get() = times.size

    fun at(
      slot: Int,
      x: Float = LEFT,
    ): MixCodes =
      frameOf(AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null), null, times[slot], inFileCodes = true)
        .average(x, MIDDLE)
  }

  private companion object {
    const val RATE = 30
    const val FLAT_FRAMES = 36
    const val LONG_FRAMES = 66
    const val WIDTH = 640
    const val HEIGHT = 360
    const val TURNED_WIDTH = 480
    const val TURNED_HEIGHT = 270
    const val OUTSIDE = 3
    const val LEFT = 0.4375f
    const val BAR = 0.1f
    const val MIDDLE = 0.5f
    const val READ_TOLERANCE = 4
    const val ROUTE_TOLERANCE = 2
    const val WEIGHT_STEP = 0.1
    val PLAIN = Triple(30, 180, 90)
    val OTHER = Triple(200, 60, 150)
    val THIRD = Triple(90, 110, 220)
    val AUTHORED = Triple(200, 40, 160)
    val COLOUR = ArgbColor(0xFF000000L or (200L shl 16) or (40L shl 8) or 160L)
    val WINDOW = 800.milliseconds
    val SHORT_WINDOW = 400.milliseconds
    val HDR_WINDOW = 400.milliseconds
    val TAIL = 800.milliseconds
    val LOOP_RUN = 2.seconds
    val RAMP =
      ClipSpeed.Ramp(
        listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(500.milliseconds, 0.5), SpeedPoint(1.seconds, 1.0)),
      )
    val TIMEOUT = 5.minutes
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(FrameRate.of(RATE))
    val MAPPED = SPEC.withHdr(HdrMode.ToneMapToSdr)
  }
}
