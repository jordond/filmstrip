package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.filters.film.Film
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.preview.PREVIEW_AUDIO_CHANNELS
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewAt
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WindowedConcatParityMediaTest : FfmpegPreviewCase() {
  private val rate = FrameRate.of(RATE)
  private val sourceFile = counted()
  private val source = MediaSource.ofPath(sourceFile.absolutePath)

  @AfterTest
  fun deleteSource() {
    sourceFile.delete()
  }

  private fun clip(
    from: Double,
    to: Double,
    speed: ClipSpeed = ClipSpeed.Normal,
    transitionIn: Transition? = null,
    effects: List<dev.jordond.filmstrip.effect.EffectSpec> = emptyList(),
    media: MediaSource = source,
  ): Clip =
    Clip(
      media,
      TimeRange.of(from.seconds, to.seconds),
      effects = effects,
      speed = speed,
      transitionIn = transitionIn,
    )

  private fun edits(): Map<String, Pair<Composition, List<Long>>> {
    val hdr = MediaSource.ofPath(File(fixtures, "export_hdr.mp4").absolutePath)
    val dissolve = Transition(TransitionKind.Dissolve, 400.milliseconds)
    val wipe = Transition(TransitionKind.Wipe(TransitionEdge.Start), 400.milliseconds)
    val fadeThrough = Transition(TransitionKind.FadeThrough(), 400.milliseconds)
    val push = Transition(TransitionKind.Push(TransitionEdge.Start), 400.milliseconds)
    val slide = Transition(TransitionKind.Slide(TransitionEdge.Start), 400.milliseconds)
    val look = Film(grain = 0f, halation = 0.5f, seed = 7)
    val marked = watermark(animation = fade(inDuration = 800.milliseconds))
    return mapOf(
      "three cut clips" to
        (
          Composition(listOf(Track(listOf(clip(0.0, 1.0), clip(2.0, 3.2), clip(4.0, 5.0))))) to
            listOf(5L, 29L, 30L, 31L, 45L, 66L, 80L)
        ),
      "a dissolve across the window" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.2), clip(2.0, 3.2, transitionIn = dissolve), clip(4.0, 5.0)))),
          ) to listOf(20L, 30L, 36L, 42L, 48L, 55L, 80L)
        ),
      "a fade through colour across the window" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.2), clip(2.0, 3.2, transitionIn = fadeThrough), clip(4.0, 5.0)))),
          ) to listOf(20L, 30L, 36L, 42L, 48L, 55L, 80L)
        ),
      "a push across the window" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.2), clip(2.0, 3.2, transitionIn = push), clip(4.0, 5.0)))),
          ) to listOf(20L, 30L, 36L, 42L, 48L, 55L, 80L)
        ),
      "a slide across the window" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.2), clip(2.0, 3.2, transitionIn = slide), clip(4.0, 5.0)))),
          ) to listOf(20L, 30L, 36L, 42L, 48L, 55L, 80L)
        ),
      "a muted dissolve" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.2), clip(2.0, 3.2, transitionIn = dissolve), clip(4.0, 5.0)))),
            audio = dev.jordond.filmstrip.edit.AudioSpec.Mute,
          ) to listOf(20L, 30L, 42L, 55L)
        ),
      "a wipe whose partner is the dropped clip" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.0), clip(2.0, 3.0, transitionIn = wipe), clip(4.0, 5.0)))),
          ) to listOf(20L, 24L, 28L, 40L, 55L)
        ),
      "speed two" to
        (
          Composition(
            listOf(
              Track(
                listOf(
                  clip(0.0, 2.0, ClipSpeed.Constant(2.0)),
                  clip(2.0, 4.0, ClipSpeed.Constant(2.0)),
                  clip(4.0, 5.0),
                ),
              ),
            ),
          ) to listOf(10L, 30L, 45L, 61L, 75L)
        ),
      "a speed ramp" to
        (
          Composition(
            listOf(
              Track(
                listOf(
                  clip(0.0, 1.0),
                  clip(2.0, 4.0, ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(2.seconds, 2.0)))),
                  clip(4.0, 5.0),
                ),
              ),
            ),
          ) to listOf(20L, 45L, 60L, 75L)
        ),
      "a text overlay fading across the window" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.0), clip(2.0, 3.2, effects = listOf(marked)), clip(4.0, 5.0)))),
          ) to
            listOf(29L, 35L, 45L, 60L)
        ),
      "an animated composition effect" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.0), clip(2.0, 3.2), clip(4.0, 5.0)))),
            effects = listOf(marked),
          ) to
            listOf(10L, 29L, 36L, 50L)
        ),
      "a solid between clips" to
        (
          Composition(
            listOf(
              Track(
                listOf(
                  clip(0.0, 1.0),
                  clip(0.0, 1.0, media = MediaSource.ofSolid(ArgbColor(0xFF2255CC.toInt()), 1.seconds)),
                  clip(2.0, 3.0),
                ),
              ),
            ),
          ) to listOf(10L, 35L, 60L)
        ),
      "a looping bed under the cuts" to
        (
          Composition(
            listOf(
              Track(listOf(clip(0.0, 1.0), clip(2.0, 3.2), clip(4.0, 5.0))),
              Track(listOf(clip(1.0, 1.5)), content = TrackContent.Audio, looping = true),
            ),
          ) to listOf(10L, 40L, 75L)
        ),
      "an audio track that starts late" to
        (
          Composition(
            listOf(
              Track(listOf(clip(0.0, 1.0), clip(2.0, 3.2), clip(4.0, 5.0))),
              Track(listOf(clip(1.0, 2.0)), content = TrackContent.Audio, start = 1500.milliseconds),
            ),
          ) to listOf(10L, 40L, 46L, 60L, 80L)
        ),
      "a film look on the middle clip" to
        (
          Composition(
            listOf(
              Track(
                listOf(
                  clip(0.0, 1.0),
                  clip(2.0, 3.2, effects = listOf(Film(grain = 0f, halation = 0.5f, seed = 7))),
                  clip(4.0, 5.0),
                ),
              ),
            ),
          ) to listOf(10L, 35L, 40L, 60L, 75L)
        ),
      "an hdr source" to
        (
          Composition(
            listOf(
              Track(
                listOf(
                  clip(0.0, 0.6, media = hdr),
                  clip(0.6, 1.2, media = hdr),
                  clip(1.2, 1.8, media = hdr),
                ),
              ),
            ),
          ) to listOf(10L, 25L, 40L)
        ),
      "a film look across every clip" to
        (
          Composition(
            listOf(Track(listOf(clip(0.0, 1.2), clip(2.0, 3.2), clip(4.0, 5.0)))),
            effects = listOf(look),
          ) to listOf(6L, 20L, 36L, 42L, 55L)
        ),
      "an hdr source with a dissolve" to
        (
          Composition(
            listOf(
              Track(listOf(clip(0.0, 0.8, media = hdr), clip(0.8, 1.6, media = hdr, transitionIn = dissolve))),
            ),
          ) to listOf(10L, 20L, 28L)
        ),
      "a held tail past the last clip" to
        (
          Composition(
            listOf(
              Track(listOf(clip(0.0, 1.0), clip(2.0, 3.0))),
              Track(listOf(clip(0.0, 2.5)), content = TrackContent.Audio),
            ),
          ) to listOf(10L, 40L, 62L, 70L)
        ),
    )
  }

  @Test
  fun `a multi clip preview opened at a slot draws the frames the head open preview draws from that slot`() =
    runTest(timeout = TIMEOUT) {
      val failures = mutableListOf<String>()
      edits().forEach { (name, plan) -> failures += frameFailures(name, plan.first, plan.second, rate) }
      withClue(failures.joinToString("\n")) { failures.isEmpty().shouldBeTrue() }
    }

  private suspend fun frameFailures(
    name: String,
    edit: Composition,
    slots: List<Long>,
    rate: FrameRate,
  ): List<String> {
    val failures = mutableListOf<String>()
    val total = outputSlotOf(resolved(edit).duration, rate).toInt()
    val head = frames(edit, Duration.ZERO, total)
    slots.forEach { slot ->
      if (slot >= total) return@forEach
      val at = outputSlotTime(slot, rate)
      if (!seeks(edit, at)) failures += "$name at slot $slot opened from the head"
      val count = minOf(WINDOW_FRAMES.toLong(), total - slot).toInt()
      val got = mutableListOf<ByteArray>()
      val stream = open(edit, at)
      try {
        repeat(count) { stream.next()?.let { got += it } }
        if (got.size < count) {
          val why = stream.errors().replace("\n", " ").takeLast(ERROR_TAIL)
          failures += "$name at slot $slot: ${got.size} of $count $why"
        }
      } finally {
        stream.close()
      }
      val differing = got.indices.filter { !got[it].contentEquals(head[slot.toInt() + it]) }
      if (differing.isNotEmpty()) failures += "$name at slot $slot: frames ${differing.take(6)} of $count differ"
    }
    return failures
  }

  @Test
  fun `a clip draws the same frames wherever it sits in the edit`() =
    runTest(timeout = TIMEOUT) {
      val look = listOf(Film(grain = 0f, halation = 0.5f, seed = 7))
      val looked = clip(2.0, 3.2, effects = look)
      val plain = clip(4.0, 5.0)
      val before = frames(Composition(listOf(Track(listOf(looked)))), Duration.ZERO, LOOKED_SLOTS)
      val after = frames(Composition(listOf(Track(listOf(plain, looked)))), Duration.ZERO, PLAIN_SLOTS)
      val edit = Composition(listOf(Track(listOf(clip(0.0, 1.0), looked, plain))))
      val inside = frames(edit, Duration.ZERO, LOOKED_AT + LOOKED_SLOTS + PLAIN_SLOTS)

      val failures = mutableListOf<String>()
      before.indices.filter { !before[it].contentEquals(inside[LOOKED_AT + it]) }.let {
        if (it.isNotEmpty()) failures += "the film clip differs from itself alone at slots ${it.take(6)}"
      }
      after.indices.filter { !after[it].contentEquals(inside[LOOKED_AT + LOOKED_SLOTS + it]) }.let {
        if (it.isNotEmpty()) {
          failures +=
            "the clip after the film clip differs from itself before it at slots ${it.take(6)}"
        }
      }
      withClue(failures.joinToString("\n")) { failures.isEmpty().shouldBeTrue() }
    }

  @Test
  fun `a multi clip preview on a 23 976 source opens at the slot the head open preview draws`() =
    runTest(timeout = TIMEOUT) {
      val ntsc = counted(NTSC_RATE)
      try {
        val media = MediaSource.ofPath(ntsc.absolutePath)
        val cuts = listOf(clip(0.0, 1.0, media = media), clip(2.0, 3.2, media = media), clip(4.0, 5.0, media = media))
        val slots = listOf(5L, 23L, 24L, 25L, 28L, 47L, 48L, 49L, 70L, 71L, 72L, 90L)
        val ntscRate = FrameRate.of(NTSC_NUMERATOR, NTSC_DENOMINATOR)

        val failures = frameFailures("three cut clips at 23.976", Composition(listOf(Track(cuts))), slots, ntscRate)

        withClue(failures.joinToString("\n")) { failures.isEmpty().shouldBeTrue() }
      } finally {
        ntsc.delete()
      }
    }

  @Test
  fun `a multi clip preview opened at a slot writes the samples the head open preview writes from that sample`() =
    runTest(timeout = TIMEOUT) {
      val failures = mutableListOf<String>()
      edits().filterKeys { it !in SPED_UP }.forEach { (name, plan) ->
        val (edit, slots) = plan
        val whole = pcmOf(edit, Duration.ZERO)
        slots.forEach { slot ->
          val windowed = pcmOf(edit, outputSlotTime(slot, rate))
          val start = (slot * SAMPLES_PER_SECOND / RATE).toInt()
          val expected = whole.size - start * FRAME_BYTES
          if (windowed.size != expected) failures += "$name at slot $slot: ${windowed.size} bytes against $expected"
          val differing = windowed.samplesDiffering(whole, start)
          if (differing != 0) failures += "$name at slot $slot: $differing samples differ"
        }
      }
      withClue(failures.joinToString("\n")) { failures.isEmpty().shouldBeTrue() }
    }

  private suspend fun pcmOf(
    composition: Composition,
    at: Duration,
  ): ByteArray =
    coroutineScope {
      val opened = engine.openPreview(composition, ExportSpec(), at = at, audio = true)
      val stream =
        withClue((opened as? PreviewStreamResult.Refused)?.error?.toString().orEmpty()) {
          opened.shouldBeInstanceOf<PreviewStreamResult.Opened>().stream
        }
      try {
        val audio = stream.audio.shouldNotBeNull()
        val frames =
          launch(Dispatchers.IO) {
            var frame = stream.next()
            while (frame != null) frame = stream.next()
          }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BYTES)
        var read = audio.read(buffer)
        while (read >= 0) {
          out.write(buffer, 0, read)
          read = audio.read(buffer)
        }
        frames.join()
        out.toByteArray()
      } finally {
        stream.close()
      }
    }

  private fun ByteArray.samplesDiffering(
    whole: ByteArray,
    startSample: Int,
  ): Int {
    val mine = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val theirs = ByteBuffer.wrap(whole).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val offset = startSample * PREVIEW_AUDIO_CHANNELS
    var differing = 0
    for (index in 0 until minOf(mine.limit(), theirs.limit() - offset)) {
      if (mine[index] != theirs[offset + index]) differing++
    }
    return differing
  }

  private suspend fun seeks(
    edit: Composition,
    at: Duration,
  ): Boolean {
    val lowered = withContext(PreviewAt(at)) { engine.runs.lowered(edit, ExportSpec(), null) }
    val (_, invocation) = lowered.graph.shouldNotBeNull()
    return invocation.seeks.isNotEmpty()
  }

  private companion object {
    const val RATE = 30
    const val WINDOW_FRAMES = 12
    const val LOOKED_AT = 30
    const val LOOKED_SLOTS = 36
    const val PLAIN_SLOTS = 30
    const val ERROR_TAIL = 110
    const val SAMPLES_PER_SECOND = 48_000L
    val FRAME_BYTES = PREVIEW_AUDIO_CHANNELS * 2
    const val READ_BYTES = 16_384
    val SPED_UP = setOf("speed two", "a speed ramp", "an hdr source", "an hdr source with a dissolve")

    const val NTSC_NUMERATOR = 24_000
    const val NTSC_DENOMINATOR = 1_001
    const val NTSC_RATE = "24000/1001"

    fun counted(rate: String = RATE.toString()): File {
      val target = File.createTempFile("filmstrip-counted", ".mov").also { it.deleteOnExit() }
      val command =
        listOf(
          hostFfmpeg,
          "-y",
          "-hide_banner",
          "-loglevel",
          "error",
          "-f",
          "lavfi",
          "-i",
          "testsrc2=s=160x120:r=$rate:d=6",
          "-f",
          "lavfi",
          "-i",
          "sine=f=440:r=48000:d=6",
          "-c:v",
          "libx264",
          "-g",
          "15",
          "-pix_fmt",
          "yuv420p",
          "-c:a",
          "pcm_s16le",
          "-ac",
          "2",
          "-shortest",
          target.absolutePath,
        )
      val process = ProcessBuilder(command).redirectErrorStream(true).start()
      val log = process.inputStream.readAllBytes().decodeToString()
      withClue("ffmpeg could not write the source: $log") { process.waitFor() shouldBe 0 }
      return target
    }
  }
}
