package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.effect.fullChromaFormat
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MixSide
import dev.jordond.filmstrip.ffmpeg.internal.lowering.fullChromaLift
import dev.jordond.filmstrip.ffmpeg.internal.lowering.fullChromaReturn
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.ffmpeg.internal.lowering.transitionMixNode
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.motion.Easing
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test

class FfmpegTransitionMixMediaTest {
  private val rate = FrameRate.of(25)

  @Test
  fun `every eight bit pair on a full chroma frame mixes to the shared code on both sides`() =
    MixSide.entries.forEach { side ->
      assertMixes(Layout.Full8, mixTransition(2L..8L, rate), side, listOf(1, 2, 5, 8, 9))
    }

  @Test
  fun `every eight bit pair on a subsampled frame mixes to the shared code on both sides`() =
    MixSide.entries.forEach { side ->
      assertMixes(Layout.Subsampled8, mixTransition(2L..8L, rate), side, listOf(1, 2, 5, 8, 9))
    }

  @Test
  fun `a ten bit sweep mixes to the shared code on both sides`() =
    MixSide.entries.forEach { side ->
      assertMixes(Layout.Full10, mixTransition(2L..6L, rate), side, listOf(1, 2, 4, 6, 7))
    }

  @Test
  fun `an ease in out window mixes to the shared code`() =
    MixSide.entries.forEach { side ->
      assertMixes(Layout.Full8, mixTransition(2L..8L, rate, Easing.EaseInOut), side, listOf(1, 2, 4, 5, 8, 9))
    }

  @Test
  fun `a three hundred slot window mixes to the shared code at its first middle and last slot`() =
    MixSide.entries.forEach { side ->
      assertMixes(Layout.Full8, mixTransition(2L..301L, rate), side, listOf(1, 2, 150, 301, 302))
    }

  @Test
  fun `the full chroma lift and its return give back every subsampled output format sample for sample`() =
    LIFTED_FORMATS.forEach { (format, codes) ->
      val drawn = if (codes == TEN_BIT_CODES) "yuv420p10le" else format
      val source =
        "color=c=black:s=$LIFT_SIZE:r=${rate.numerator}:d=1,format=$drawn," +
          "geq=lum='mod(X*37+Y*11+T*5,$codes)':cb='mod(X*13+Y*29,$codes)':cr='mod(X*7+Y*17+50,$codes)'," +
          "scale=flags=neighbor,format=$format"
      val plain = framesHashOf(source)
      val lifted = framesHashOf(source + "," + (fullChromaLift(format) + fullChromaReturn(format)).render())
      val resampled = framesHashOf("$source,scale,format=${fullChromaFormat(format)},scale,format=$format")

      withClue("$format through ${fullChromaFormat(format)} and back") {
        lifted shouldBe plain
        resampled shouldNotBe plain
      }
    }

  private fun framesHashOf(source: String): List<String> {
    val command =
      listOf(hostFfmpeg, "-hide_banner", "-loglevel", "error", "-nostdin", "-f", "lavfi", "-i", source) +
        listOf("-f", "framemd5", "-")
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val lines = process.inputStream.bufferedReader().readLines()
    process.waitFor() shouldBe 0
    return lines.filterNot { it.startsWith("#") }.also { it.size shouldBe rate.numerator }
  }

  private fun assertMixes(
    layout: Layout,
    transition: ResolvedTransition,
    side: MixSide,
    checked: List<Int>,
  ) {
    val frames = framesOf(layout, transition, side)
    checked.forEach { slot ->
      val progress = transitionProgressAt(slot.toLong(), transition.slots, transition.easing)
      val misses = layout.misses(frames, slot, side, progress.takeIf { slot.toLong() in transition.slots })
      withClue("$side $layout slot $slot progress $progress") { misses shouldBe 0 }
    }
  }

  private fun framesOf(
    layout: Layout,
    transition: ResolvedTransition,
    side: MixSide,
  ): ByteArray {
    val count = transition.slots.last + 2
    val graph =
      "[0:v][1:v]" +
        transitionMixNode(
          transition,
          rate,
          side,
          Size(layout.width, layout.height),
        ).render().replace(WINDOW_CLOCK, "0") +
        "[mixed]"
    val command =
      listOf(hostFfmpeg, "-hide_banner", "-loglevel", "error", "-nostdin") +
        listOf("-f", "lavfi", "-i", layout.source("X", count, rate)) +
        listOf("-f", "lavfi", "-i", layout.source("Y", count, rate)) +
        listOf("-filter_complex", graph, "-map", "[mixed]", "-frames:v", "$count") +
        listOf("-f", "rawvideo", "-pix_fmt", layout.format, "-")
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val bytes = process.inputStream.readBytes()
    process.waitFor() shouldBe 0
    bytes.size shouldBe layout.frameBytes * count.toInt()
    return bytes
  }

  private enum class Layout(
    val format: String,
    val width: Int,
    val height: Int,
    val chromaWidth: Int,
    val chromaHeight: Int,
    val lumaDivisor: Int,
    val bytesPerSample: Int,
  ) {
    Full8("yuv444p", 256, 256, 256, 256, 1, 1),
    Subsampled8("yuv420p", 512, 512, 256, 256, 2, 1),
    Full10("yuv444p10le", 1024, 1024, 1024, 1024, 1, 2),
    ;

    val frameBytes: Int get() = (width * height + 2 * chromaWidth * chromaHeight) * bytesPerSample

    fun source(
      ramp: String,
      frames: Long,
      rate: FrameRate,
    ): String {
      val luma = if (lumaDivisor == 1) ramp else "floor($ramp/$lumaDivisor)"
      return "color=c=black:s=${width}x$height:r=${rate.numerator}:d=${frames.toDouble() / rate.numerator}," +
        "format=$format,geq=lum='$luma':cb='$ramp':cr='$ramp'"
    }

    fun misses(
      bytes: ByteArray,
      slot: Int,
      side: MixSide,
      progress: Double?,
    ): Int {
      var misses = 0
      var offset = slot * frameBytes
      val planes =
        listOf(
          Triple(width, height, lumaDivisor),
          Triple(chromaWidth, chromaHeight, 1),
          Triple(chromaWidth, chromaHeight, 1),
        )
      planes.forEach { (planeWidth, planeHeight, divisor) ->
        for (y in 0 until planeHeight) {
          for (x in 0 until planeWidth) {
            val frame = x / divisor
            val colour = y / divisor
            val expected =
              when {
                progress == null -> frame
                side == MixSide.Earlier -> dissolvedCode(frame, colour, progress)
                else -> dissolvedCode(colour, frame, progress)
              }
            if (sampleAt(bytes, offset) != expected) misses++
            offset += bytesPerSample
          }
        }
      }
      return misses
    }

    private fun sampleAt(
      bytes: ByteArray,
      offset: Int,
    ): Int =
      if (bytesPerSample == 1) {
        bytes[offset].toInt() and 0xFF
      } else {
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
      }
  }

  private companion object {
    const val LIFT_SIZE = "34x18"
    const val EIGHT_BIT_CODES = 256
    const val TEN_BIT_CODES = 1024
    val LIFTED_FORMATS = listOf("yuv420p" to EIGHT_BIT_CODES, "yuv420p10le" to TEN_BIT_CODES, "p010le" to TEN_BIT_CODES)
  }
}
