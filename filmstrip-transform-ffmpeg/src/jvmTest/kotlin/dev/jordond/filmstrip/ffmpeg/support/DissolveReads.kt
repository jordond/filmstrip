package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal data class Codes(
  val y: Int,
  val cb: Int,
  val cr: Int,
)

internal data class Probe(
  val x: Int,
  val y: Int,
)

internal class WrittenFrames(
  val size: Size,
  val frames: List<Yuv420Frame>,
) {
  fun codesAt(
    slot: Int,
    probe: Probe = Probe(size.width / 2, size.height / 2),
  ): Codes {
    val frame = frames[slot]
    return Codes(frame.luma(probe.x, probe.y), frame.cb(probe.x / 2, probe.y / 2), frame.cr(probe.x / 2, probe.y / 2))
  }
}

internal suspend fun FfmpegExportFixture.writtenFrames(plan: ExportPlan): WrittenFrames {
  val output = File.createTempFile("filmstrip-dissolve", ".mp4").also { it.delete() }
  exported(plan, output)
  val size = plan.output.size
  val frame = size.width * size.height * 3 / 2
  val bytes = decodedYuv420(output)
  output.delete()
  return WrittenFrames(
    size,
    List(bytes.size / frame) {
      Yuv420Frame(size.width, size.height, bytes.copyOfRange(it * frame, (it + 1) * frame))
    },
  )
}

private fun decodedYuv420(file: File): ByteArray {
  val process =
    ProcessBuilder(
      hostFfmpeg,
      "-hide_banner",
      "-loglevel",
      "error",
      "-i",
      file.absolutePath,
      "-fps_mode",
      "passthrough",
      "-pix_fmt",
      "yuv420p",
      "-f",
      "rawvideo",
      "-",
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
  val bytes = process.inputStream.readBytes()
  process.waitFor() shouldBe 0
  return bytes
}

internal fun flatClip(
  color: ArgbColor,
  length: Duration,
  size: Size,
  rate: Int,
): File {
  val target = File.createTempFile("filmstrip-flat", ".mp4").also { it.deleteOnExit() }
  val rgb = (color.argb and 0xFFFFFF).toString(16).padStart(6, '0')
  val picture = "color=c=0x$rgb:s=${size.width}x${size.height}:r=$rate:d=${length.toDouble(DurationUnit.SECONDS)}"
  val process =
    ProcessBuilder(
      hostFfmpeg,
      "-y",
      "-hide_banner",
      "-loglevel",
      "error",
      "-f",
      "lavfi",
      "-i",
      "$picture,format=yuv420p",
      "-c:v",
      "libx264",
      "-pix_fmt",
      "yuv420p",
      target.absolutePath,
    ).redirectErrorStream(true).start()
  val log = process.inputStream.readAllBytes().decodeToString()
  withClue("ffmpeg could not write the flat clip: $log") { process.waitFor() shouldBe 0 }
  return target
}

internal fun mixedCodes(
  from: Codes,
  to: Codes,
  progress: Double,
): Codes =
  Codes(
    dissolvedCode(from.y, to.y, progress),
    dissolvedCode(from.cb, to.cb, progress),
    dissolvedCode(from.cr, to.cr, progress),
  )

internal fun assertCodesNear(
  read: Codes,
  expected: Codes,
  tolerance: Int,
  what: String,
) {
  withClue("$what read $read against $expected") {
    listOf(read.y - expected.y, read.cb - expected.cb, read.cr - expected.cr).forEach {
      (abs(it) <= tolerance) shouldBe true
    }
  }
}

internal fun assertCodesSeparated(
  from: Codes,
  to: Codes,
  tolerance: Int,
) {
  withClue("a wrong weight of a tenth must miss by more than twice the read tolerance: $from against $to") {
    (abs(from.y - to.y) * WEIGHT_STEP).roundToInt() shouldBeGreaterThan 2 * tolerance
    (max(abs(from.cb - to.cb), abs(from.cr - to.cr)) * WEIGHT_STEP).roundToInt() shouldBeGreaterThan 2 * tolerance
  }
}

internal fun authoredCodes(color: ArgbColor): Codes {
  val red = (color.argb shr 16) and 0xFF
  val green = (color.argb shr 8) and 0xFF
  val blue = color.argb and 0xFF
  return Codes(
    (16 + 0.18259 * red + 0.61423 * green + 0.06201 * blue).roundToInt(),
    (128 - 0.10064 * red - 0.33857 * green + 0.43922 * blue).roundToInt(),
    (128 + 0.43922 * red - 0.39894 * green - 0.04027 * blue).roundToInt(),
  )
}

private const val WEIGHT_STEP = 0.1
