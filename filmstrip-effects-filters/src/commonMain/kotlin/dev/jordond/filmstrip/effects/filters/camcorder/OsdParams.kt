package dev.jordond.filmstrip.effects.filters.camcorder

internal object OsdParams {
  const val TEXT_SIZE = 0.045f

  const val SAFE_X = 0.08

  const val SAFE_Y = 0.08

  const val LINE_PITCH_DOTS = 10

  const val GLYPH_GAP_DOTS = 1

  const val BLINK_RATE = 1.0

  const val STATE_CLOCK_MICROS = 20L

  const val FALLBACK_FRAME_RATE = 30.0

  const val TEXT_COLOUR: Int = 0xFFF2F2F2.toInt()
  const val EDGE_COLOUR: Int = 0xFF000000.toInt()
  const val RECORD_COLOUR: Int = 0xFFE8231C.toInt()

  const val STAMP_COLOUR: Int = 0xFFFF8A1E.toInt()
  const val STAMP_TEXT_SIZE = 0.05f
}
