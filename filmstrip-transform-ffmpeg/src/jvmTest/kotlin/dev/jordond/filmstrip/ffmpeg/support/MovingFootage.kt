package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.ffmpeg.internal.motion.FrameLuma
import dev.jordond.filmstrip.ffmpeg.internal.motion.rawFormatNamed
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.MotionField
import dev.jordond.filmstrip.transform.internal.MotionLuma
import dev.jordond.filmstrip.transform.internal.SHUTTER_TAPS
import dev.jordond.filmstrip.transform.internal.motionField
import dev.jordond.filmstrip.transform.internal.motionSizeOf
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.shutterScale
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class Moves(
  private val shutter: Duration?,
) : EffectSpec {
  override val id: EffectId = EffectId("test.moves")

  override fun motionShutter(): Duration? = shutter

  companion object {
    val FULL = Moves(FULL_SHUTTER)
    val HARDLY = Moves(FULL_SHUTTER / 10_000)
    val STILL = Moves(null)

    val RESOLVER =
      EffectResolver { spec, _, _ ->
        if (spec is Moves) {
          EffectResolution.Resolved(PlatformEffect(FilterFragment(chain = listOf(FilterNode("null")))))
        } else {
          null
        }
      }
  }
}

internal class MovingFootage(
  val times: List<Duration>,
  private val size: Size = Size(320, 180),
  private val audio: Boolean = false,
  private val picture: (frame: Int, x: Int, y: Int) -> Double = { frame, x, y -> textureAt(x - PAN * frame, y) },
) {
  private val frames: List<Picture> by lazy {
    times.indices.map { frame ->
      Picture(size, DoubleArray(size.width * size.height) { picture(frame, it % size.width, it / size.width) })
    }
  }

  val sharp: MediaSource by lazy { written(frames) }

  fun blurred(
    clipStart: Duration = Duration.ZERO,
    shutter: Duration = FULL_SHUTTER,
  ): MediaSource =
    written(
      frames.mapIndexed { shown, frame ->
        val reference = shutterReference(times, shown, clipStart)
        if (reference == null) {
          frame
        } else {
          val field = motionField(lumaOf(frames[reference]), lumaOf(frame))
          frame.rounded().alongMotion(field, shutterScale(shutter, times[shown], times[reference]))
        }
      },
    )

  private val luma = FrameLuma(checkNotNull(rawFormatNamed(PLANES_FORMAT)), size, "bt709", isFullRange = false)

  private fun lumaOf(frame: Picture): MotionLuma = luma.of(frame.planes())

  private fun written(pictures: List<Picture>): MediaSource {
    val video = File.createTempFile("moving", ".mkv").apply { deleteOnExit() }
    val timestamps = times.joinToString("+") { time -> "eq(N\\,${times.indexOf(time)})*${time.inWholeMilliseconds}" }
    val graph = File.createTempFile("moving", ".graph").apply { deleteOnExit() }
    graph.writeText("[0:v]settb=1/1000,setpts=$timestamps[v]")
    val sound = listOf("-f", "lavfi", "-t", "${(times.last().inWholeMilliseconds + 40) / 1000.0}", "-i", "sine=f=440")
    val command =
      listOf(hostFfmpeg, "-y", "-v", "error", "-f", "rawvideo", "-pix_fmt", PLANES_FORMAT) +
        listOf("-s", "${size.width}x${size.height}", "-r", "25", "-colorspace", "bt709", "-color_range", "tv") +
        listOf("-i", "pipe:0") +
        (if (audio) sound else emptyList()) +
        listOf("-/filter_complex", graph.path, "-map", "[v]") +
        (if (audio) listOf("-map", "1:a", "-c:a", "pcm_s16le") else emptyList()) +
        listOf("-fps_mode", "passthrough", "-enc_time_base", "1/1000", "-c:v", "ffv1", "-color_range", "tv") +
        listOf("-colorspace", "bt709", video.path)
    val encode =
      ProcessBuilder(command)
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .start()
    encode.outputStream.use { output -> pictures.forEach { output.write(it.planes()) } }
    encode.waitFor() shouldBe 0
    return MediaSource.ofPath(video.path)
  }

  companion object {
    const val PAN = 6

    fun timesAt(
      rate: Int,
      count: Int,
    ): List<Duration> = List(count) { (it * 1000.0 / rate).roundToInt().milliseconds }

    fun textureAt(
      x: Int,
      y: Int,
    ): Double {
      val waves = 24 * sin(x / 9.0 + 1.3 * sin(y / 25.0)) + 24 * sin(y / 13.0 - x / 31.0)
      val blocks = if (sin(x / 23.0 + y / 41.0) + sin(y / 17.0 - x / 37.0) > 0) 48 else -48
      return 126 + waves + blocks
    }
  }
}

internal class Picture(
  private val size: Size,
  private val codes: DoubleArray,
) {
  fun rounded(): Picture = Picture(size, DoubleArray(codes.size) { codes[it].roundToInt().toDouble() })

  fun planes(): ByteArray =
    ByteArray(codes.size * PLANES_BYTES_PER_TWO_PIXELS / 2) {
      if (it < codes.size) codes[it].roundToInt().toByte() else NEUTRAL
    }

  fun motionLuma(): MotionLuma {
    val cells = motionSizeOf(size)
    return MotionLuma(
      cells.width,
      cells.height,
      FloatArray(cells.width * cells.height) { cell ->
        val across = spanOf(cell % cells.width, cells.width, size.width)
        val down = spanOf(cell / cells.width, cells.height, size.height)
        var sum = 0.0
        var area = 0.0
        for (y in down.samples()) {
          for (x in across.samples()) {
            val share = across.shareOf(x) * down.shareOf(y)
            sum += share * (codes[y * size.width + x] - 16) * 255 / 219
            area += share
          }
        }
        (sum / area).toFloat()
      },
    )
  }

  fun alongMotion(
    field: MotionField,
    scale: Double,
  ): Picture =
    Picture(
      size,
      DoubleArray(codes.size) { index ->
        val x = index % size.width
        val y = index / size.width
        val column = (x + 0.5) * field.width / size.width - 0.5
        val row = (y + 0.5) * field.height / size.height - 0.5
        val moveX = bilinear(field.width, field.height, column, row) { field.x[it].toDouble() } * size.width * scale
        val moveY = bilinear(field.width, field.height, column, row) { field.y[it].toDouble() } * size.height * scale
        (0 until SHUTTER_TAPS).sumOf { tap ->
          val along = tap / (SHUTTER_TAPS - 1.0) - 0.5
          bilinear(size.width, size.height, x + moveX * along, y + moveY * along) { codes[it] }
        } / SHUTTER_TAPS
      },
    )
}

internal inline fun bilinear(
  width: Int,
  height: Int,
  x: Double,
  y: Double,
  value: (Int) -> Double,
): Double {
  val column = x.coerceIn(0.0, width - 1.0)
  val row = y.coerceIn(0.0, height - 1.0)
  val left = floor(column).toInt()
  val top = floor(row).toInt()
  val right = min(left + 1, width - 1)
  val bottom = min(top + 1, height - 1)
  val upper = value(top * width + left) * (left + 1 - column) + value(top * width + right) * (column - left)
  val lower = value(bottom * width + left) * (left + 1 - column) + value(bottom * width + right) * (column - left)
  return upper * (top + 1 - row) + lower * (row - top)
}

internal fun spanOf(
  cell: Int,
  cells: Int,
  samples: Int,
): ClosedFloatingPointRange<Double> = cell.toDouble() * samples / cells..(cell + 1.0) * samples / cells

internal fun ClosedFloatingPointRange<Double>.samples(): IntRange = floor(start).toInt()..ceil(endInclusive).toInt() - 1

internal fun ClosedFloatingPointRange<Double>.shareOf(sample: Int): Double =
  max(0.0, min(endInclusive, sample + 1.0) - max(start, sample.toDouble()))

private const val NEUTRAL: Byte = -128
