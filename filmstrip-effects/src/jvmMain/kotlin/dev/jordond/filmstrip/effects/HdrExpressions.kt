package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.color.BT2020_LUMA_B
import dev.jordond.filmstrip.color.BT2020_LUMA_G
import dev.jordond.filmstrip.color.BT2020_LUMA_R
import dev.jordond.filmstrip.color.HLG_A
import dev.jordond.filmstrip.color.HLG_B
import dev.jordond.filmstrip.color.HLG_C
import dev.jordond.filmstrip.color.HLG_SYSTEM_GAMMA
import dev.jordond.filmstrip.color.PQ_C1
import dev.jordond.filmstrip.color.PQ_C2
import dev.jordond.filmstrip.color.PQ_C3
import dev.jordond.filmstrip.color.PQ_M1
import dev.jordond.filmstrip.color.PQ_M2
import dev.jordond.filmstrip.media.HdrTransfer

private fun pqScaled(light: String): String = "pow($light,$PQ_M1)"

private fun pqSignalFromScaled(scaled: String): String = "pow(($PQ_C1+$PQ_C2*$scaled)/(1+$PQ_C3*$scaled),$PQ_M2)"

internal fun hlgSignal(scene: String): String =
  "if(lte($scene,1/12),sqrt(3*$scene),$HLG_A*log(12*$scene-$HLG_B)+$HLG_C)"

internal fun signalFromDisplayLight(
  transfer: HdrTransfer,
  light: List<String>,
): List<String> =
  when (transfer) {
    HdrTransfer.Pq -> {
      light.map { stored(0, pqScaled("clip($it,0,1)")) + "clip(${pqSignalFromScaled(loaded(0))},0,1)" }
    }
    HdrTransfer.Hlg -> {
      val shown = stored(0, luminance(light.map { "max($it,0)" }))
      val divisor = "pow(${loaded(0)},${(HLG_SYSTEM_GAMMA - 1.0) / HLG_SYSTEM_GAMMA})"
      light.map {
        val scene = stored(1, "if(gt(${loaded(0)},0),max($it,0)/$divisor,0)")
        "$shown${scene}clip(${hlgSignal(loaded(1))},0,1)"
      }
    }
  }

private fun luminance(rgb: List<String>): String =
  "($BT2020_LUMA_R*(${rgb[0]})+$BT2020_LUMA_G*(${rgb[1]})+$BT2020_LUMA_B*(${rgb[2]}))"

private fun stored(
  slot: Int,
  figure: String,
): String = "st($slot,$figure);"

private fun loaded(slot: Int): String = "ld($slot)"
