package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.motion.RawFormat
import dev.jordond.filmstrip.ffmpeg.internal.motion.RawPlane
import dev.jordond.filmstrip.ffmpeg.internal.motion.RawPlaneKind
import dev.jordond.filmstrip.ffmpeg.internal.motion.ShutterBlur
import dev.jordond.filmstrip.ffmpeg.internal.motion.rawFormatNamed
import dev.jordond.filmstrip.ffmpeg.support.bilinear
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test

class ShutterBlurTest {
  @Test
  fun `every plane averages its samples along the motion`() {
    listOf("yuv420p", "yuv422p10le", "yuv444p16le", "gbrp", "gray").forEach { name ->
      val format = rawFormatNamed(name).shouldNotBeNull()
      val frame = noise(format)
      val blurred = run(format, frame)
      format.planesOf(SIZE).forEach { plane ->
        assertPlane(format, plane, blurred, "$name ${plane.kind}") { x, y, moveX, moveY ->
          (0 until SHUTTER_TAPS).sumOf { tap ->
            val along = tap / (SHUTTER_TAPS - 1.0) - 0.5
            bilinear(plane.width, plane.height, x + moveX * along, y + moveY * along) {
              format.sample(frame, plane, it).toDouble()
            }
          } / SHUTTER_TAPS
        }
      }
    }
  }

  @Test
  fun `colour averages by how opaque it is`() {
    listOf("yuva444p", "gbrap10le").forEach { name ->
      val format = rawFormatNamed(name).shouldNotBeNull()
      val frame = noise(format)
      val blurred = run(format, frame)
      val planes = format.planesOf(SIZE)
      val alpha = planes.single { it.kind == RawPlaneKind.Alpha }
      planes.filter { it != alpha }.forEach { plane ->
        assertPlane(format, plane, blurred, "$name ${plane.kind}") { x, y, moveX, moveY ->
          var colour = 0.0
          var cover = 0.0
          repeat(SHUTTER_TAPS) { tap ->
            val along = tap / (SHUTTER_TAPS - 1.0) - 0.5
            val covers = { at: Int -> format.sample(frame, alpha, at).toDouble() }
            cover += bilinear(plane.width, plane.height, x + moveX * along, y + moveY * along, covers)
            colour +=
              bilinear(plane.width, plane.height, x + moveX * along, y + moveY * along) {
                covers(it) * format.sample(frame, plane, it)
              }
          }
          colour / cover
        }
      }
    }
  }

  @Test
  fun `a clear picture keeps its codes`() {
    val format = rawFormatNamed("yuva420p").shouldNotBeNull()
    val frame = noise(format)
    val alpha = format.planesOf(SIZE).single { it.kind == RawPlaneKind.Alpha }
    frame.fill(0, alpha.offset, alpha.offset + alpha.width * alpha.height)

    run(format, frame) shouldBe frame
  }

  @Test
  fun `a field with no motion moves nothing`() {
    val format = rawFormatNamed("yuv420p").shouldNotBeNull()
    val frame = noise(format)
    val blur = ShutterBlur(format, SIZE)
    val cells = motionSizeOf(SIZE)
    val none = MotionField(cells.width, cells.height, FloatArray(CELLS), FloatArray(CELLS))
    val into = ByteArray(frame.size)
    blur.bands(frame, none, 1.0, into).forEach { it() }

    blur.movesAny(none, 1.0) shouldBe false
    blur.movesAny(FIELD, 1.0) shouldBe true
    into shouldBe frame
  }

  @Test
  fun `a source is carried at its own depth and chroma`() {
    RawFormat.of("yuv422p10le", keepsAlpha = false).name shouldBe "yuv422p10le"
    RawFormat.of("nv12", keepsAlpha = false).name shouldBe "yuv420p"
    RawFormat.of("p010le", keepsAlpha = false).name shouldBe "yuv420p10le"
    RawFormat.of("rgba", keepsAlpha = true).name shouldBe "gbrap"
    RawFormat.of("rgb48be", keepsAlpha = false).name shouldBe "gbrp16le"
    RawFormat.of("yuv440p10le", keepsAlpha = false).name shouldBe "yuv444p16le"
    RawFormat.of(null, keepsAlpha = false).name shouldBe "yuv444p16le"
    RawFormat.of("yuv420p", keepsAlpha = true).name shouldBe "yuva420p"
    RawFormat.of("yuv444p12le", keepsAlpha = true).name shouldBe "yuva444p12le"
    RawFormat.of("yuv440p", keepsAlpha = true).name shouldBe "yuva444p16le"
  }

  private fun run(
    format: RawFormat,
    frame: ByteArray,
  ): ByteArray =
    ByteArray(frame.size).also { into ->
      ShutterBlur(format, SIZE).bands(frame, FIELD, SCALE, into).forEach { it() }
    }

  private fun assertPlane(
    format: RawFormat,
    plane: RawPlane,
    blurred: ByteArray,
    clue: String,
    expected: (x: Int, y: Int, moveX: Double, moveY: Double) -> Double,
  ) {
    val worst =
      (0 until plane.width * plane.height).maxOf { index ->
        val x = index % plane.width
        val y = index / plane.width
        val column = (x + 0.5) * FIELD.width / plane.width - 0.5
        val row = (y + 0.5) * FIELD.height / plane.height - 0.5
        val move = { of: FloatArray -> bilinear(FIELD.width, FIELD.height, column, row) { of[it].toDouble() } * SCALE }
        abs(
          format.sample(blurred, plane, index) -
            expected(x, y, move(FIELD.x) * plane.width, move(FIELD.y) * plane.height),
        )
      }
    withClue(clue) { worst shouldBeLessThan 0.5 + (1 shl format.depth) / 128.0 }
  }

  private fun noise(format: RawFormat): ByteArray {
    val random = Random(7)
    val codes = 1 shl format.depth
    return ByteArray(format.bytesOf(SIZE)).also { frame ->
      format.planesOf(SIZE).forEach { plane ->
        repeat(plane.width * plane.height) { index ->
          val code = random.nextInt(codes / 8, codes)
          if (format.bytesPerSample == 1) {
            frame[plane.offset + index] = code.toByte()
          } else {
            frame[plane.offset + index * 2] = code.toByte()
            frame[plane.offset + index * 2 + 1] = (code shr 8).toByte()
          }
        }
      }
    }
  }

  private fun RawFormat.sample(
    frame: ByteArray,
    plane: RawPlane,
    index: Int,
  ): Int =
    if (bytesPerSample == 1) {
      frame[plane.offset + index].toInt() and 0xFF
    } else {
      (frame[plane.offset + index * 2].toInt() and 0xFF) or
        ((frame[plane.offset + index * 2 + 1].toInt() and 0xFF) shl 8)
    }

  private companion object {
    val SIZE = Size(130, 74)
    val CELLS = motionSizeOf(SIZE).let { it.width * it.height }
    const val SCALE = 0.7
    val FIELD =
      motionSizeOf(SIZE).let { cells ->
        MotionField(
          cells.width,
          cells.height,
          FloatArray(CELLS) { (0.12 * sin(it % cells.width / 40.0)).toFloat() },
          FloatArray(CELLS) { (0.1 * sin(it / cells.width / 30.0)).toFloat() },
        )
      }
  }
}
