package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.animatedBy
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.AUDIO_SAMPLE_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.CLIP_BLUES
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.DRAWN_DIFFERENCE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.ENVELOPE_WINDOW_SAMPLES
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FRAME_LEAD
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.INDEXED_SIZE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.INDEX_FLOOR
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.INDEX_STEP
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.MICROS_PER_SECOND
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.MIDDLE_CROP
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.PRIMARY_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.RGB_CHANNELS
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TONE_WINDOW_SAMPLES
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.CHANNEL_DRIFT
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.OVERLAY_SIZE
import dev.jordond.filmstrip.ffmpeg.support.OverlayConstants.PROBE_SIDE
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.ratioText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.toList
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

internal fun luminance(pixel: Triple<Int, Int, Int>): Int = pixel.first + pixel.second + pixel.third

internal fun decodedAudio(path: String): FloatArray {
  val process =
    ProcessBuilder(
      hostFfmpeg,
      "-hide_banner",
      "-loglevel",
      "error",
      "-i",
      path,
      "-vn",
      "-filter:a",
      "aformat=sample_fmts=flt:sample_rates=$AUDIO_SAMPLE_RATE:channel_layouts=mono",
      "-f",
      "f32le",
      "-",
    ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
  val bytes = process.inputStream.readAllBytes()
  process.waitFor()

  val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
  return FloatArray(buffer.remaining()).also { buffer.get(it) }
}

internal fun FloatArray.levelAt(at: Duration): Float {
  val centre = (at.toDouble(DurationUnit.SECONDS) * AUDIO_SAMPLE_RATE).toInt()
  val half = ENVELOPE_WINDOW_SAMPLES / 2
  val from = (centre - half).coerceIn(0, size)
  val to = (centre + half).coerceIn(0, size)
  withClue("the export carried no samples around $at") { (to > from).shouldBeTrue() }
  var sum = 0.0
  for (index in from until to) sum += this[index].toDouble() * this[index]
  return sqrt(sum / (to - from)).toFloat()
}

internal val ResolvedTrack.onlyClip: ResolvedClip get() = clips.single()

internal fun FloatArray.toneAt(
  at: Duration,
  frequencyHz: Int,
): Float =
  ToneAnalysis.amplitudeOver(
    samples = this,
    from = (at.toDouble(DurationUnit.SECONDS) * AUDIO_SAMPLE_RATE).toInt() - TONE_WINDOW_SAMPLES / 2,
    length = TONE_WINDOW_SAMPLES,
    frequencyHz = frequencyHz,
    sampleRate = AUDIO_SAMPLE_RATE,
  )

internal fun assertOnTheGrid(
  frames: List<WrittenFrame>,
  slots: Long,
  frameRate: FrameRate,
  what: String,
) {
  withClue(what) {
    frames.size shouldBe slots.toInt()
    frames.forEachIndexed { slot, frame ->
      val onSlot = outputSlotTime(slot.toLong(), frameRate)
      withClue("frame $slot is presented at ${frame.time}, where its slot sits at $onSlot") {
        ((frame.time - onSlot).absoluteValue <= 1.microseconds).shouldBeTrue()
      }
    }
  }
}

internal fun indexedClip(
  frameRate: FrameRate,
  length: Duration,
  blue: Int,
  sound: Duration? = null,
  soundExpression: String? = null,
): File {
  val target = File.createTempFile("filmstrip-grid-source", ".mp4")
  val seconds = length.toDouble(DurationUnit.SECONDS)
  val picture =
    "color=c=black:s=${INDEXED_SIZE.width}x${INDEXED_SIZE.height}:r=${frameRate.ratioText}:d=$seconds,format=gbrp," +
      "geq=r='$INDEX_FLOOR+mod(N\\,10)*$INDEX_STEP':g='$INDEX_FLOOR+trunc(N/10)*$INDEX_STEP':b=$blue"
  val command =
    buildList {
      addAll(listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", picture))
      sound?.let {
        val seconds = it.toDouble(DurationUnit.SECONDS)
        val tone =
          soundExpression?.let { expression ->
            "aevalsrc=exprs='$expression':s=$AUDIO_SAMPLE_RATE:d=$seconds"
          } ?: "sine=frequency=$PRIMARY_HZ:sample_rate=$AUDIO_SAMPLE_RATE:duration=$seconds"
        addAll(listOf("-f", "lavfi", "-i", tone, "-c:a", "aac"))
      }
      addAll(listOf("-c:v", "libx264", "-pix_fmt", "yuv420p", target.absolutePath))
    }
  val process = ProcessBuilder(command).redirectErrorStream(true).start()
  val log = process.inputStream.readAllBytes().decodeToString()
  withClue("ffmpeg could not write the indexed clip: $log") { (process.waitFor() == 0).shouldBeTrue() }
  return target
}

internal fun writtenFrames(
  path: String,
  middleOnly: Boolean = false,
  probe: Pair<Int, Int>? = null,
): List<WrittenFrame> {
  val crop =
    when {
      probe != null -> "crop=$PROBE_SIDE:$PROBE_SIDE:${probe.first}:${probe.second},"
      middleOnly -> "$MIDDLE_CROP,"
      else -> ""
    }
  val probe =
    ProcessBuilder(
      hostFfprobe,
      "-v",
      "error",
      "-select_streams",
      "v:0",
      "-show_entries",
      "frame=pts_time",
      "-of",
      "csv=p=0",
      path,
    ).start()
  val times =
    probe
      .inputReader()
      .readText()
      .lineSequence()
      .mapNotNull { line ->
        line
          .trim()
          .trimEnd(',')
          .toDoubleOrNull()
          ?.let { (it * MICROS_PER_SECOND).roundToLong().microseconds }
      }.toList()
  probe.waitFor()

  val decode =
    ProcessBuilder(
      hostFfmpeg,
      "-hide_banner",
      "-loglevel",
      "error",
      "-i",
      path,
      "-map",
      "0:v:0",
      "-fps_mode",
      "passthrough",
      "-vf",
      "${crop}scale=1:1:flags=area",
      "-f",
      "rawvideo",
      "-pix_fmt",
      "rgb24",
      "-",
    ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
  val colors = decode.inputStream.readAllBytes()
  decode.waitFor()

  val count = colors.size / RGB_CHANNELS
  withClue("ffmpeg decoded $count frames of $path where ffprobe listed ${times.size}") {
    (count == times.size).shouldBeTrue()
  }
  return times.mapIndexed { index, time ->
    val base = index * RGB_CHANNELS
    WrittenFrame(
      time = time,
      red = colors[base].toInt() and 0xFF,
      green = colors[base + 1].toInt() and 0xFF,
      blue = colors[base + 2].toInt() and 0xFF,
    )
  }
}

internal data class WrittenFrame(
  val time: Duration,
  val red: Int,
  val green: Int,
  val blue: Int,
) {
  val shown: Shown?
    get() {
      if (blue < INDEX_FLOOR) return null
      val units = ((red - INDEX_FLOOR).toFloat() / INDEX_STEP).roundToInt()
      val tens = ((green - INDEX_FLOOR).toFloat() / INDEX_STEP).roundToInt()
      val clip = CLIP_BLUES.minBy { abs(it - blue) }
      return Shown(clip, tens * 10 + units)
    }
}

internal data class Shown(
  val blue: Int,
  val index: Int,
)

internal fun pixelAt(
  path: String,
  x: Int,
  y: Int,
  at: Duration = Duration.ZERO,
): Triple<Int, Int, Int> {
  val pixels = regionOf(path, x, y, side = 2, at = at)
  return Triple(pixels[0].toInt() and 0xFF, pixels[1].toInt() and 0xFF, pixels[2].toInt() and 0xFF)
}

internal fun regionAverage(
  path: String,
  x: Int,
  y: Int,
  side: Int,
  at: Duration,
): Triple<Double, Double, Double> {
  val pixels = regionOf(path, x, y, side, at)
  withClue("ffmpeg read ${pixels.size} bytes at $at of $path") {
    (pixels.size >= side * side * RGB_CHANNELS).shouldBeTrue()
  }
  val sums = DoubleArray(RGB_CHANNELS)
  pixels.forEachIndexed { index, byte -> sums[index % RGB_CHANNELS] += (byte.toInt() and 0xFF).toDouble() }
  val count = (pixels.size / RGB_CHANNELS).toDouble()
  return Triple(sums[0] / count, sums[1] / count, sums[2] / count)
}

internal fun regionOf(
  path: String,
  x: Int,
  y: Int,
  side: Int,
  at: Duration,
): ByteArray {
  val seek = if (at > Duration.ZERO) listOf("-ss", formatSeconds(at.toDouble(DurationUnit.SECONDS))) else emptyList()
  val process =
    ProcessBuilder(
      listOf(hostFfmpeg, "-y", "-hide_banner", "-loglevel", "error") + seek +
        listOf(
          "-i",
          path,
          "-vf",
          "format=rgb24,crop=$side:$side:$x:$y",
          "-vframes",
          "1",
          "-f",
          "rawvideo",
          "-pix_fmt",
          "rgb24",
          "-",
        ),
    ).start()
  val pixels = process.inputStream.readNBytes(side * side * RGB_CHANNELS)
  process.waitFor()
  return pixels
}

internal class ExportedOverlay(
  val file: File,
  val plan: ExportPlan,
)

internal fun assertReads(
  frames: List<WrittenFrame>,
  color: Triple<Int, Int, Int>,
  what: String,
  drift: Int = CHANNEL_DRIFT,
) {
  withClue("no frames read for $what") { frames.isNotEmpty().shouldBeTrue() }
  frames.forEachIndexed { index, frame ->
    val read = Triple(frame.red, frame.green, frame.blue)
    withClue("$what read $read on frame $index, expected $color") { read.isNear(color, drift).shouldBeTrue() }
  }
}

internal fun centreOf(
  rect: NormalizedRect,
  frame: Size,
): Pair<Int, Int> = pointIn(rect.left + rect.width / 2, rect.top + rect.height / 2, frame)

internal fun opensOn(
  index: Int,
  plan: ExportPlan,
): Duration = frameTime(index, plan.output.frameRate) - FRAME_LEAD

internal fun frameTime(
  index: Int,
  rate: FrameRate,
): Duration = (index.toDouble() * rate.denominator / rate.numerator).seconds

internal fun drawnRect(
  spec: ImageOverlay,
  frame: Size,
  span: TimeRange,
  at: Duration,
  image: Size = OVERLAY_SIZE,
): NormalizedRect =
  spec
    .placedOn(frame, image)
    .animatedBy(spec.frameAt(at, span).shouldNotBeNull())
    .rectOn(frame)

internal fun drawnProbe(
  spec: ImageOverlay,
  frame: Size,
  span: TimeRange,
  at: Duration,
  image: Size = OVERLAY_SIZE,
): Pair<Int, Int> = centreOf(drawnRect(spec, frame, span, at, image), frame)

internal fun pointIn(
  x: Float,
  y: Float,
  frame: Size,
): Pair<Int, Int> = (x * frame.width).toInt() / 2 * 2 to (y * frame.height).toInt() / 2 * 2

internal fun drawnAt(
  bare: ExportedOverlay,
  marked: ExportedOverlay,
  probe: Pair<Int, Int>,
  at: Duration,
): Boolean {
  val under = regionAverage(bare.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at)
  val over = regionAverage(marked.file.absolutePath, probe.first, probe.second, PROBE_SIDE, at)
  return under.toList().zip(over.toList()).maxOf { (a, b) -> abs(a - b) } > DRAWN_DIFFERENCE
}

internal fun ffprobe(path: String): String {
  val process =
    ProcessBuilder(
      hostFfprobe,
      "-v",
      "error",
      "-show_entries",
      "stream=codec_type,codec_name,width,height,avg_frame_rate",
      "-of",
      "default=noprint_wrappers=1",
      path,
    ).start()
  val output = process.inputReader().readText()
  process.waitFor()

  val fields =
    output
      .lineSequence()
      .mapNotNull { line -> line.split("=", limit = 2).takeIf { it.size == 2 } }
      .groupBy({ it[0].trim() }, { it[1].trim() })

  return "${fields["width"]!!.first()}x${fields["height"]!!.first()} " +
    "${fields["avg_frame_rate"]!!.first()} " +
    fields["codec_name"]!!.joinToString(" ")
}
