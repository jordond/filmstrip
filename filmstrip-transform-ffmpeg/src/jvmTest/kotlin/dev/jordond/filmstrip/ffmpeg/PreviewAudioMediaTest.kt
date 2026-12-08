package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.EnvelopePoint
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegExportEngine
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import dev.jordond.filmstrip.ffmpeg.internal.preview.JAVA_SOUND_LINE_RATE
import dev.jordond.filmstrip.ffmpeg.internal.preview.PREVIEW_AUDIO_CHANNELS
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.ffmpeg.internal.preview.openPreview
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PreviewAudioMediaTest {
  private val primaryFile = pcmClip("sine=f=$PRIMARY_HZ:r=$JAVA_SOUND_LINE_RATE:d=$CLIP_SECONDS", CLIP_SECONDS)
  private val bedFile = pcmClip("sine=f=$BED_HZ:r=$JAVA_SOUND_LINE_RATE:d=$BED_SECONDS", BED_SECONDS)
  private val silentFile = silentClip()

  private val engine =
    FfmpegExportEngine(
      ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      FfmpegRuntime.of(FfmpegConfig()),
    )

  @AfterTest
  fun deleteSources() {
    primaryFile.delete()
    bedFile.delete()
    silentFile.delete()
  }

  @Test
  fun `a preview opened at the head writes the whole mix at the line's rate and layout`() =
    runTest(timeout = TIMEOUT) {
      val whole = pcmOf(edit(), Duration.ZERO)

      val seconds = whole.size.toDouble() / (JAVA_SOUND_LINE_RATE * PREVIEW_AUDIO_CHANNELS * BYTES_PER_SAMPLE)
      abs(seconds - CLIP_SECONDS) shouldBeLessThan LENGTH_SLACK
    }

  @Test
  fun `a windowed preview writes the samples the head open preview writes from that sample at speed one`() =
    runTest(timeout = TIMEOUT) {
      val edit = edit()
      val whole = pcmOf(edit, Duration.ZERO)

      WINDOWS.forEach { at ->
        val windowed = pcmOf(edit, at)
        withClue("at $at the length differed from the rest of the head open mix") {
          windowed.size shouldBe whole.size - startSampleOf(at) * FRAME_BYTES
        }
        withClue("at $at the windowed mix differed from the head open mix") {
          windowed.samplesDiffering(whole, startSampleOf(at)) shouldBe 0
        }
      }
    }

  @Test
  fun `a windowed preview of a sped up clip holds the head open preview's level from its first block`() =
    runTest(timeout = TIMEOUT) {
      val edit = edit(ClipSpeed.Constant(SPEED))
      val whole = pcmOf(edit, Duration.ZERO)

      FAST_WINDOWS.forEach { at ->
        val windowed = pcmOf(edit, at)
        val levels = windowed.levelsAgainst(whole, startSampleOf(at))
        withClue("at $at the level left the head open mix by ${levels.worst} in the worst block ${levels.worstBlock}") {
          levels.worst shouldBeLessThan LEVEL_TOLERANCE
        }
      }
    }

  @Test
  fun `a clip with no audio opens no audio stream`() =
    runTest(timeout = TIMEOUT) {
      val edit = compositionOf { clip(MediaSource.ofPath(silentFile.absolutePath)) }

      val opened = engine.openPreview(edit, ExportSpec(heightPx = PREVIEW_HEIGHT), audio = true)

      val stream = opened.shouldBeInstanceOf<PreviewStreamResult.Opened>().stream
      try {
        stream.audio.shouldBeNull()
      } finally {
        stream.close()
      }
    }

  @Test
  fun `a preview opened without audio carries no audio stream`() =
    runTest(timeout = TIMEOUT) {
      val opened = engine.openPreview(edit(), ExportSpec(heightPx = PREVIEW_HEIGHT))

      val stream = opened.shouldBeInstanceOf<PreviewStreamResult.Opened>().stream
      try {
        stream.audio.shouldBeNull()
      } finally {
        stream.close()
      }
    }

  private fun startSampleOf(at: Duration): Int {
    val rate = FrameRate.of(RATE)
    val landing = outputSlotTime(outputSlotOf(at, rate), rate)
    return (landing.inWholeNanoseconds * JAVA_SOUND_LINE_RATE / NANOS_PER_SECOND).toInt()
  }

  private fun edit(speed: ClipSpeed = ClipSpeed.Constant(1.0)): Composition {
    val primary = MediaSource.ofPath(primaryFile.absolutePath)
    val bed = MediaSource.ofPath(bedFile.absolutePath)
    val fadeIn = AudioLevel.Envelope(listOf(EnvelopePoint(Duration.ZERO, 0f), EnvelopePoint(FADE, 1f)))
    return compositionOf {
      clip(primary) {
        audio(fadeIn)
        speed(speed)
      }
      track(TrackContent.Audio) {
        clip(bed)
        start(BED_START)
      }
    }
  }

  private suspend fun pcmOf(
    composition: Composition,
    at: Duration,
  ): ByteArray =
    coroutineScope {
      val opened = engine.openPreview(composition, ExportSpec(heightPx = PREVIEW_HEIGHT), at = at, audio = true)
      val stream = opened.shouldBeInstanceOf<PreviewStreamResult.Opened>().stream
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
    val mine = shorts()
    val theirs = whole.shorts()
    val offset = startSample * PREVIEW_AUDIO_CHANNELS
    var differing = 0
    for (index in 0 until minOf(mine.limit(), theirs.limit() - offset)) {
      if (mine[index] != theirs[offset + index]) differing++
    }
    return differing
  }

  private fun ByteArray.levelsAgainst(
    whole: ByteArray,
    startSample: Int,
  ): Levels {
    val mine = shorts()
    val theirs = whole.shorts()
    val base = startSample * PREVIEW_AUDIO_CHANNELS
    val blocks = minOf(mine.limit(), theirs.limit() - base) / PREVIEW_AUDIO_CHANNELS / BLOCK
    var worst = 0.0
    var worstBlock = 0
    for (block in 0 until blocks) {
      var ours = 0.0
      var reference = 0.0
      for (index in 0 until BLOCK) {
        val at = (block * BLOCK + index) * PREVIEW_AUDIO_CHANNELS
        ours += mine[at].toDouble() * mine[at]
        reference += theirs[base + at].toDouble() * theirs[base + at]
      }
      val error = abs(sqrt(ours) - sqrt(reference)) / sqrt(reference)
      if (error > worst) {
        worst = error
        worstBlock = block
      }
    }
    return Levels(worst, worstBlock, blocks)
  }

  private fun ByteArray.shorts() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

  private class Levels(
    val worst: Double,
    val worstBlock: Int,
    val blocks: Int,
  )

  private companion object {
    val TIMEOUT = 5.minutes
    val WINDOWS = listOf(1.seconds, 2_500.milliseconds, 6_200.milliseconds, 9.seconds)
    val FAST_WINDOWS = listOf(1.seconds, 3_200.milliseconds)
    val FADE = 2.seconds
    val BED_START = 5.seconds
    const val CLIP_SECONDS = 12
    const val BED_SECONDS = 3
    const val PRIMARY_HZ = 440
    const val BED_HZ = 1_320
    const val RATE = 30
    const val SPEED = 2.0
    const val BLOCK = 1_200
    const val LEVEL_TOLERANCE = 0.02
    const val LENGTH_SLACK = 0.1
    const val PREVIEW_HEIGHT = 240
    const val BYTES_PER_SAMPLE = 2
    val FRAME_BYTES = PREVIEW_AUDIO_CHANNELS * BYTES_PER_SAMPLE
    const val READ_BYTES = 16_384
    const val NANOS_PER_SECOND = 1_000_000_000L

    fun pcmClip(
      audio: String,
      seconds: Int,
    ): File =
      written(
        "filmstrip-pcm",
        listOf("-f", "lavfi", "-i", audio, "-f", "lavfi", "-i", picture(seconds), "-c:a", "pcm_s16le", "-ac", "2"),
      )

    fun silentClip(): File = written("filmstrip-silent", listOf("-f", "lavfi", "-i", picture(1), "-an"))

    private fun picture(seconds: Int) = "color=c=gray:s=160x120:r=$RATE:d=$seconds,format=yuv420p"

    private fun written(
      prefix: String,
      arguments: List<String>,
    ): File {
      val target = File.createTempFile(prefix, ".mov").also { it.deleteOnExit() }
      val command =
        listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error") + arguments +
          listOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-shortest", target.absolutePath)
      val process = ProcessBuilder(command).redirectErrorStream(true).start()
      val log = process.inputStream.readAllBytes().decodeToString()
      withClue("ffmpeg could not write the source: $log") { process.waitFor() shouldBe 0 }
      return target
    }
  }
}
