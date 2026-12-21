package dev.jordond.filmstrip.sample.playground

import dev.jordond.filmstrip.effects.filters.camcorder.CamcorderBuilder

internal enum class CamcorderMode(
  val label: String,
) {
  Off("OFF"),
  OnTape("ON TAPE"),
  Clean("CLEAN"),
}

internal enum class CamcorderPart(
  val label: String,
  val code: List<String>,
  val add: CamcorderBuilder.() -> Unit,
) {
  Rec("REC", listOf("rec()"), { rec() }),
  DateAndClock("DATE", listOf("date()", "clock()"), {
    date()
    clock()
  }),
  Counter("COUNTER", listOf("counter(withFrames = true)"), { counter(withFrames = true) }),
  Battery("BATTERY", listOf("battery(${floatLiteral(LOW_BATTERY)})"), { battery(LOW_BATTERY) }),
}

internal data class CamcorderSettings(
  val mode: CamcorderMode = CamcorderMode.Off,
  val parts: Set<CamcorderPart> = setOf(CamcorderPart.Rec, CamcorderPart.DateAndClock),
) {
  val shown: Boolean get() = mode != CamcorderMode.Off && parts.isNotEmpty()

  val ordered: List<CamcorderPart> get() = CamcorderPart.entries.filter { it in parts }

  fun toggle(part: CamcorderPart): CamcorderSettings = copy(parts = if (part in parts) parts - part else parts + part)

  fun addTo(builder: CamcorderBuilder) {
    ordered.forEach { it.add(builder) }
  }
}

private const val LOW_BATTERY = 0.25f
