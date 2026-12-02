package dev.jordond.filmstrip.effects.spatial

import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.GRADE_WITH_ALPHA_TO_FLOAT
import dev.jordond.filmstrip.effects.HdrGradeTables
import dev.jordond.filmstrip.effects.LINEAR
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.lut1d
import dev.jordond.filmstrip.effects.shiftedSignalToGrade
import dev.jordond.filmstrip.effects.signalFromGrade
import dev.jordond.filmstrip.media.HdrTransfer

internal class SpatialSignal(
  transfer: HdrTransfer,
) {
  private val tables = HdrGradeTables(ColorMatrix(), transfer)
  private val read = mutableListOf<Sidecar>()

  val opening: List<FilterNode> =
    buildList {
      addAll(GRADE_WITH_ALPHA_TO_FLOAT)
      addAll(read.signalFromGrade())
      tables.decodeWarp?.let { add(read.lut1d(it, LINEAR)) }
      add(read.lut1d(tables.curve, LINEAR))
    }

  val closing: List<FilterNode> =
    buildList {
      add(read.lut1d(tables.encodeWarp, LINEAR))
      add(read.lut1d(tables.encode, LINEAR))
      addAll(read.shiftedSignalToGrade(alpha = true))
    }

  val sidecars: List<Sidecar> get() = read.distinct()
}
