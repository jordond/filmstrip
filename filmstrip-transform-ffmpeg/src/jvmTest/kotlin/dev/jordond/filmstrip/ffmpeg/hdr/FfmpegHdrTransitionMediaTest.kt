package dev.jordond.filmstrip.ffmpeg.hdr

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPaintCodes
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CODE_TOLERANCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.COLOR_READ_HDR_SPEC
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegHdrTransitionMediaTest {
  private val fixture = FfmpegExportFixture()
  private val rate = FrameRate.of(RATE)
  private val spec = COLOR_READ_HDR_SPEC.withFrameRate(rate)

  @Test
  fun `a fade through a colour between two PQ clips mixes in light`() =
    runTest(timeout = TIMEOUT) { assertFadeThrough(HdrTransfer.Pq) }

  @Test
  fun `a fade through a colour between two HLG clips mixes in light`() =
    runTest(timeout = TIMEOUT) { assertFadeThrough(HdrTransfer.Hlg) }

  @Test
  fun `a first PQ clip fades in from the fill in light`() = runTest(timeout = TIMEOUT) { assertFadeIn(HdrTransfer.Pq) }

  @Test
  fun `a first HLG clip fades in from the fill in light`() =
    runTest(timeout = TIMEOUT) { assertFadeIn(HdrTransfer.Hlg) }

  @Test
  fun `a last PQ clip's transition out fades through a colour in light`() =
    runTest(timeout = TIMEOUT) { assertFadeOut(HdrTransfer.Pq) }

  @Test
  fun `a last HLG clip's transition out fades through a colour in light`() =
    runTest(timeout = TIMEOUT) { assertFadeOut(HdrTransfer.Hlg) }

  @Test
  fun `two PQ clips dissolve in light`() = runTest(timeout = TIMEOUT) { assertDissolve(HdrTransfer.Pq) }

  @Test
  fun `two HLG clips dissolve in light`() = runTest(timeout = TIMEOUT) { assertDissolve(HdrTransfer.Hlg) }

  private suspend fun assertFadeThrough(transfer: HdrTransfer) {
    val green = clipOf(AuthoredColors.MID_GREEN, transfer, 1.seconds)
    val composition =
      compositionOf {
        clip(green)
        clip(green) { transitionIn(TransitionKind.FadeThrough(ArgbColor.White), 800.milliseconds) }
      }

    val read = exported(composition)

    read.size shouldBe 2 * RATE
    val clip = read.codesAt(5)
    assertNear(clip, hdrPaintCodes(AuthoredColors.MID_GREEN, transfer), "the clip keeps its grade")
    val colour = read.codesAt(24)
    assertNear(colour, hdrPaintCodes(ArgbColor.White, transfer), "the last out slot is the colour")
    read.assertMixes(15..24L, clip, colour, transfer, "out", laterFollows = false)
    read.assertMixes(25..34L, colour, clip, transfer, "in")
  }

  private suspend fun assertFadeIn(transfer: HdrTransfer) {
    val composition =
      compositionOf {
        clip(clipOf(AuthoredColors.MID_GREEN, transfer, 1200.milliseconds)) {
          transitionIn(TransitionKind.Dissolve, 400.milliseconds)
        }
        fill(Fill.Solid(ArgbColor.White))
      }

    val read = exported(composition)

    val clip = read.codesAt(20)
    assertNear(clip, hdrPaintCodes(AuthoredColors.MID_GREEN, transfer), "the clip keeps its grade")
    read.assertMixes(0..9L, hdrPaintCodes(ArgbColor.White, transfer), clip, transfer, "in")
  }

  private suspend fun assertFadeOut(transfer: HdrTransfer) {
    val composition =
      compositionOf {
        clip(clipOf(AuthoredColors.MID_GREEN, transfer, 1200.milliseconds)) {
          transitionOut(TransitionKind.FadeThrough(ArgbColor.White), 800.milliseconds)
        }
      }

    val read = exported(composition)

    read.size shouldBe 30
    val colour = read.codesAt(29)
    assertNear(colour, hdrPaintCodes(ArgbColor.White, transfer), "the last frame is the colour")
    val clip = read.codesAt(5)
    assertNear(clip, hdrPaintCodes(AuthoredColors.MID_GREEN, transfer), "the clip keeps its grade")
    read.assertMixes(20..29L, clip, colour, transfer, "tail")
  }

  private suspend fun assertDissolve(transfer: HdrTransfer) {
    val composition =
      compositionOf {
        clip(clipOf(AuthoredColors.MID_GREEN, transfer, 1.seconds))
        clip(clipOf(ArgbColor.White, transfer, 1.seconds)) { transitionIn(TransitionKind.Dissolve, 400.milliseconds) }
      }

    val read = exported(composition)

    read.size shouldBe 40
    val outgoing = read.codesAt(5)
    val incoming = read.codesAt(35)
    assertNear(outgoing, hdrPaintCodes(AuthoredColors.MID_GREEN, transfer), "the outgoing clip keeps its grade")
    assertNear(incoming, hdrPaintCodes(ArgbColor.White, transfer), "the incoming clip keeps its grade")
    read.assertMixes(15..24L, outgoing, incoming, transfer, "dissolve")
  }

  private fun Frames.assertMixes(
    slots: LongRange,
    from: IntArray,
    to: IntArray,
    transfer: HdrTransfer,
    what: String,
    laterFollows: Boolean = true,
  ) {
    val first = slots.first.toInt()
    val last = slots.last.toInt()
    if (first > 0) assertNear(codesAt(first - 1), from, "$what the slot before is the earlier side")
    if (laterFollows && last + 1 < size) assertNear(codesAt(last + 1), to, "$what the slot after is the later side")
    val count = last - first + 1
    val middle = first + count / 2 - 1
    listOf(middle, first + count / 4).forEach { slot ->
      val progress = transitionProgressAt(slot.toLong(), slots, Easing.Linear)
      val light = dissolvedHdrCodes(from, to, progress, transfer)
      assertNear(codesAt(slot), light, "$what slot $slot at $progress")
      val signal = IntArray(3) { dissolvedCode(from[it], to[it], progress) }
      withClue("$what slot $slot: a mix on signal codes ${signal.toList()} must miss ${light.toList()}") {
        light.indices.maxOf { abs(light[it] - signal[it]) } shouldBeGreaterThan 2 * CODE_TOLERANCE
      }
    }
  }

  private fun assertNear(
    read: IntArray,
    expected: IntArray,
    what: String,
  ) {
    withClue("$what read ${read.toList()} against ${expected.toList()}") {
      read.indices.maxOf { abs(read[it] - expected[it]) } shouldBeLessThanOrEqual CODE_TOLERANCE
    }
  }

  private suspend fun exported(composition: Composition): Frames {
    val plan = fixture.plannedRun(composition, spec)
    val output = File.createTempFile("filmstrip-hdr-transition", ".mp4").also { it.delete() }
    fixture.exported(plan, output)
    val frames = Frames(plan.output.size, decoded(output))
    output.delete()
    return frames
  }

  private fun decoded(file: File): ByteArray {
    val command =
      listOf(hostFfmpeg, "-hide_banner", "-loglevel", "error", "-i", file.absolutePath) +
        listOf("-fps_mode", "passthrough", "-pix_fmt", TEN_BIT, "-f", "rawvideo", "-")
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.readBytes()
    process.waitFor() shouldBe 0
    return bytes
  }

  private fun clipOf(
    color: ArgbColor,
    transfer: HdrTransfer,
    length: Duration,
  ): MediaSource {
    val (luma, cb, cr) = hdrPaintCodes(color, transfer)
    val target = File.createTempFile("filmstrip-hdr-flat", ".mkv").also { it.deleteOnExit() }
    val seconds = length.toDouble(DurationUnit.SECONDS)
    val size = "${CLIP_SIZE.width}x${CLIP_SIZE.height}"
    val trc = if (transfer == HdrTransfer.Pq) "smpte2084" else "arib-std-b67"
    val grade = "setparams=range=tv:color_primaries=bt2020:color_trc=$trc:colorspace=bt2020nc"
    val picture = "color=c=black:s=$size:r=$RATE:d=$seconds,format=$TEN_BIT,lutyuv=y=$luma:u=$cb:v=$cr,$grade"
    val tags = listOf("-color_primaries", "bt2020", "-color_trc", trc, "-colorspace", "bt2020nc", "-color_range", "tv")
    val command =
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture) + tags +
        listOf("-c:v", "ffv1", "-pix_fmt", TEN_BIT, target.absolutePath)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val log = process.inputStream.readAllBytes().decodeToString()
    withClue("ffmpeg could not write the flat clip: $log") { process.waitFor() shouldBe 0 }
    return MediaSource.ofPath(target.absolutePath)
  }

  private class Frames(
    val frame: Size,
    bytes: ByteArray,
  ) {
    private val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    private val lumaSamples = frame.width * frame.height
    private val frameSamples = lumaSamples * 3 / 2
    val size: Int = samples.remaining() / frameSamples

    fun codesAt(slot: Int): IntArray {
      val base = slot * frameSamples
      val chroma = lumaSamples / 4
      val chromaWidth = frame.width / 2
      return intArrayOf(
        mean(base, frame.width, frame.width / 2, frame.height / 2),
        mean(base + lumaSamples, chromaWidth, chromaWidth / 2, frame.height / 4),
        mean(base + lumaSamples + chroma, chromaWidth, chromaWidth / 2, frame.height / 4),
      )
    }

    private fun mean(
      plane: Int,
      stride: Int,
      x: Int,
      y: Int,
    ): Int {
      val reads =
        (-PROBE..PROBE).flatMap { dy ->
          (-PROBE..PROBE).map { dx -> samples.get(plane + (y + dy) * stride + x + dx).toInt() and 0xFFFF }
        }
      return reads.average().roundToInt()
    }
  }

  private companion object {
    const val RATE = 25
    const val PROBE = 2
    const val TEN_BIT = "yuv420p10le"
    val CLIP_SIZE = Size(320, 192)
  }
}
