package dev.jordond.filmstrip.effects.filters.camcorder

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.time.Duration

internal data class OsdState(
  val lines: List<OsdLine>,
)

internal data class OsdLine(
  val corner: OsdCorner,
  val runs: List<OsdRun>,
)

internal data class OsdRun(
  val text: String,
  val colour: Int,
  val edge: Boolean = true,
)

internal fun blinkOn(time: Duration): Boolean = time.inWholeMicroseconds.coerceAtLeast(0) / BLINK_HALF_MICROS % 2 == 0L

internal val BLINK_HALF_MICROS: Long = (MICROS_PER_SECOND / (2 * OsdParams.BLINK_RATE)).roundToLong()

internal fun osdStateAt(
  spec: Camcorder,
  time: Duration,
  frameRate: Double,
): OsdState {
  val micros = time.inWholeMicroseconds.coerceAtLeast(0)
  val wholeSeconds = micros / MICROS_PER_SECOND
  val blink = blinkOn(time)
  val lines =
    spec.elements.map { element ->
      val runs =
        when (val arm = element) {
          is OsdElement.Rec -> listOf(OsdRun(OsdFont.RECORD.toString(), recordColour(blink)), text(" REC"))
          is OsdElement.Transport -> transportRuns(arm.mode)
          is OsdElement.Date -> listOf(text(dateText(spec.recordedAt.plusSeconds(wholeSeconds), arm.style)))
          is OsdElement.Clock -> listOf(text(clockText(spec.recordedAt.plusSeconds(wholeSeconds), arm.style)))
          is OsdElement.Counter -> counterRuns(arm, micros, frameRate)
          is OsdElement.Battery -> listOf(batteryRun(arm, blink))
          is OsdElement.Tape -> listOf(text(arm.speed.label))
          is OsdElement.Label -> listOf(text(arm.text))
          is OsdElement.Stamp -> listOf(stampRun(spec.recordedAt.plusSeconds(wholeSeconds)))
        }
      OsdLine(element.corner, runs)
    }
  return OsdState(lines)
}

internal fun dateText(
  at: RecordedAt,
  style: DateStyle,
): String {
  val month = MONTH_NAMES[at.month - 1]
  val day = at.day.toString().padStart(2, ' ')
  val year = at.year.toString().padStart(4, '0')
  return when (style) {
    DateStyle.MonthDayYear -> "$month.$day $year"
    DateStyle.DayMonthYear -> "$day.$month $year"
    DateStyle.YearMonthDay -> "$year.${twoDigits(at.month)}.${twoDigits(at.day)}"
  }
}

internal fun stampText(at: RecordedAt): String = "'${twoDigits(at.year % CENTURY)} ${at.month} ${at.day}"

internal fun clockText(
  at: RecordedAt,
  style: ClockStyle,
): String =
  when (style) {
    ClockStyle.TwelveHour -> {
      val half = if (at.hour < NOON) "AM" else "PM"
      val hour = (at.hour % NOON).takeIf { it != 0 } ?: NOON
      "$half $hour:${twoDigits(at.minute)}:${twoDigits(at.second)}"
    }
    ClockStyle.TwentyFourHour -> {
      "${twoDigits(at.hour)}:${twoDigits(at.minute)}:${twoDigits(at.second)}"
    }
  }

internal fun counterText(
  counter: OsdElement.Counter,
  micros: Long,
  frameRate: Double,
): String {
  val total = counter.start.inWholeMicroseconds + micros
  val seconds = total / MICROS_PER_SECOND
  val clock = "${seconds / SECONDS_PER_HOUR}:${twoDigits(seconds / 60 % 60)}:${twoDigits(seconds % 60)}"
  if (!counter.withFrames) return clock
  return "$clock:${frameWithinSecond(total, frameRate).toString().padStart(frameDigits(frameRate), '0')}"
}

internal fun frameDigits(frameRate: Double): Int =
  max(MIN_FRAME_DIGITS, (ceil(frameRate).toLong() - 1).toString().length)

private fun counterRuns(
  counter: OsdElement.Counter,
  micros: Long,
  frameRate: Double,
): List<OsdRun> {
  val shown = counterText(counter, micros, frameRate)
  if (!counter.withFrames) return listOf(text(shown))
  val split = shown.lastIndexOf(':') + 1
  return listOf(text(shown.substring(0, split)), text(shown.substring(split)))
}

internal fun framesHidden(
  spec: Camcorder,
  state: OsdState,
): OsdState =
  OsdState(
    state.lines.mapIndexed { index, line ->
      val element = spec.elements[index]
      if (element is OsdElement.Counter && element.withFrames) {
        val count = line.runs.last()
        line.copy(runs = line.runs.dropLast(1) + OsdRun("0".repeat(count.text.length), HIDDEN))
      } else {
        line
      }
    },
  )

internal fun framesOnly(
  state: OsdState,
  frameLines: List<Int>,
): OsdState =
  OsdState(
    state.lines.mapIndexed { index, line ->
      val count = if (index in frameLines) line.runs.last() else null
      line.copy(runs = line.runs.map { if (it === count) it else it.copy(colour = HIDDEN) })
    },
  )

internal fun framesCleared(
  state: OsdState,
  frameLines: List<Int>,
): OsdState =
  if (frameLines.isEmpty()) {
    state
  } else {
    OsdState(
      state.lines.mapIndexed { index, line ->
        if (index in
          frameLines
        ) {
          line.copy(runs = line.runs.dropLast(1) + line.runs.last().copy(colour = HIDDEN))
        } else {
          line
        }
      },
    )
  }

internal fun frameWithinSecond(
  micros: Long,
  frameRate: Double,
): Long {
  val fraction = (micros % MICROS_PER_SECOND).toDouble() / MICROS_PER_SECOND
  val last = ceil(frameRate).toLong() - 1
  return floor(fraction * frameRate + FRAME_MARGIN).toLong().coerceAtMost(last)
}

internal fun batteryBars(level: Float): Int =
  ceil(level * OsdFont.BATTERY_BARS - LEVEL_MARGIN).toInt().coerceIn(0, OsdFont.BATTERY_BARS)

private fun transportRuns(mode: TransportMode): List<OsdRun> {
  val (icon, label) =
    when (mode) {
      TransportMode.Play -> OsdFont.PLAY to "PLAY"
      TransportMode.Pause -> OsdFont.PAUSE to "PAUSE"
      TransportMode.Stop -> OsdFont.STOP to "STOP"
      TransportMode.Rewind -> OsdFont.REWIND to "REW"
      TransportMode.FastForward -> OsdFont.FAST_FORWARD to "FF"
    }
  return listOf(text(icon.toString()), text(" $label"))
}

private fun batteryRun(
  battery: OsdElement.Battery,
  blink: Boolean,
): OsdRun {
  val bars = batteryBars(battery.level)
  val hidden = battery.blinkWhenLow && bars <= 1 && !blink
  return OsdRun(OsdFont.battery(bars).toString(), if (hidden) HIDDEN else OsdParams.TEXT_COLOUR)
}

private fun recordColour(blink: Boolean): Int = if (blink) OsdParams.RECORD_COLOUR else HIDDEN

private fun text(value: String): OsdRun = OsdRun(value, OsdParams.TEXT_COLOUR)

private fun stampRun(at: RecordedAt): OsdRun = OsdRun(stampText(at), OsdParams.STAMP_COLOUR, edge = false)

private fun twoDigits(value: Int): String = value.toString().padStart(2, '0')

private fun twoDigits(value: Long): String = value.toString().padStart(2, '0')

internal const val HIDDEN = 0
internal const val MICROS_PER_SECOND = 1_000_000L
private const val SECONDS_PER_HOUR = 3_600L
private const val NOON = 12
private const val CENTURY = 100
internal const val FRAME_MARGIN = 1e-3
private const val LEVEL_MARGIN = 1e-6
private const val MIN_FRAME_DIGITS = 2

private val MONTH_NAMES =
  listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
