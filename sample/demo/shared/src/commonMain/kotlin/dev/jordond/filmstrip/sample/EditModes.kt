package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.effects.filters.betamax.BetaSpeed
import dev.jordond.filmstrip.effects.filters.hi8.Hi8Speed
import dev.jordond.filmstrip.effects.filters.tape.TapeStock
import dev.jordond.filmstrip.effects.filters.vhs.TapeSpeed
import dev.jordond.filmstrip.geometry.Fill

public enum class CropMode {
  Off,
  Aspect,
  Rect,
}

public enum class TapeTrackingMode {
  Events,
  Rolling,
  Off,
}

public enum class TapeFormat(
  public val label: String,
  public val stocks: List<Pair<String, TapeStock>>,
  public val default: TapeStock,
) {
  Vhs("VHS", TapeSpeed.entries.map { it.name to it }, TapeSpeed.EP),
  Betamax("Betamax", BetaSpeed.entries.map { it.name to it }, BetaSpeed.II),
  Hi8("Hi8", Hi8Speed.entries.map { it.name to it }, Hi8Speed.SP),
  ;

  public companion object {
    public fun of(stock: TapeStock): TapeFormat = entries.first { format -> format.stocks.any { it.second == stock } }
  }
}

public enum class FillMode {
  Solid,
  Blurred,
}

public enum class FrameMode {
  Auto,
  Aspect,
  Fixed,
}

public enum class AudioMode {
  Keep,
  Volume,
  Mute,
  Remove,
  AudioOnly,
}

public enum class TimelineView {
  Sequence,
  Clip,
}

public enum class PanEnd {
  Start,
  End,
}

public enum class EditorTool {
  Clip,
  Crop,
  Transform,
  Scale,
  Adjust,
  Text,
  Watermark,
  Stories,
  Audio,
  Tracks,
  Background,
}
