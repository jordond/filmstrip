package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal object ExportConstants {
  val TIMEOUT = kotlin.time.Duration.parse("2m")

  val CLIP_BLUES = listOf(60, 140, 220)
  val FIRST_BLUE = CLIP_BLUES[0]
  val SECOND_BLUE = CLIP_BLUES[1]
  val THIRD_BLUE = CLIP_BLUES[2]
  const val INDEX_FLOOR = 20
  const val INDEX_STEP = 20
  val INDEXED_SIZE = Size(320, 180)

  const val MIDDLE_CROP = "crop=w=iw/4:h=ih/4"

  const val MICROS_PER_SECOND = 1_000_000.0

  val ENCODE_DEADLINE = kotlin.time.Duration.parse("30s")
  val RED = ArgbColor(0xFFFF0000)
  const val HALF = 0.5f
  const val BRIGHTER = 1.5f

  val COLOR_READ_BITRATE = Bitrate.mbps(20)

  val COLOR_READ_HDR_SPEC = ExportSpec(hdr = HdrMode.KeepHdr, videoRate = VideoRate.Fixed(COLOR_READ_BITRATE))

  const val CODE_TOLERANCE = 2

  const val AUDIO_SAMPLE_RATE = 48_000

  const val ENVELOPE_WINDOW_SAMPLES = AUDIO_SAMPLE_RATE / 50

  const val BED_HZ = 880
  const val PRIMARY_HZ = 440

  const val BED_GAIN = 0.5f

  val BED_START = 1_000.milliseconds

  val QUIET_READING = 500.milliseconds

  val FIXTURE_READING = 1_000.milliseconds

  const val TONE_WINDOW_SAMPLES = AUDIO_SAMPLE_RATE / 10

  const val RGB_CHANNELS = 3

  val FRAME = 40.milliseconds

  const val DRAWN_DIFFERENCE = 50.0

  val RAMP = 2.seconds

  const val BLEND_RANGE_FLOOR = 1_000.0
  val INSIDE_WINDOW = 3.seconds
  val OUTSIDE_WINDOW = listOf(2_200.milliseconds, 3_800.milliseconds)

  val FRAME_LEAD = 10.milliseconds

  const val SEAM_RATE = 30
  const val GRID_RATE = 25
}
