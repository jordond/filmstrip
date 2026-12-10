package dev.jordond.filmstrip.media3

import android.util.Half
import dev.jordond.filmstrip.color.hlgSignalFromScene
import dev.jordond.filmstrip.color.sceneFromHlgSignal
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.route.GPU_FP16_TARGET_FLOOR
import dev.jordond.filmstrip.transform.internal.MIX_DOMAIN_CODES
import dev.jordond.filmstrip.transform.internal.dissolvedHdrCodes
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val MEDIA3_RGB_FRAME_LIGHT_MIX_CODES = 1

internal const val MEDIA3_RGB_FRAME_LIGHT_MIX_SHARE = 0.001

private const val TEN_BIT_STEPS = 1023f

private const val FLUSH_MASKS = 8

private const val BT2020_DECODE_GAIN = 1.8814

private val FLOOR_SIGNAL: Float = hlgSignalFromScene(GPU_FP16_TARGET_FLOOR)

private val FLOOR_AMBIGUITY: Float = ceil(MIX_DOMAIN_CODES * BT2020_DECODE_GAIN).toFloat() / TEN_BIT_STEPS

internal fun halfStored(scene: Float): Float = Half.toFloat(Half.toHalf(scene))

internal fun planeCodesOfStoredLight(light: FloatArray): IntArray =
  tenBitCodesFromSignal(
    FloatArray(light.size) {
      (hlgSignalFromScene(halfStored(light[it]).coerceIn(0f, 1f)) * TEN_BIT_STEPS).roundToInt() / TEN_BIT_STEPS
    },
  )

internal class CodeRange(
  val low: IntArray,
  val high: IntArray,
) {
  fun apartFrom(got: IntArray): Int = (0 until got.size).maxOf { maxOf(low[it] - got[it], got[it] - high[it], 0) }
}

internal fun deviceReadOfMix(
  from: FloatArray,
  to: FloatArray,
  weight: Double,
): CodeRange {
  val shared = dissolvedHdrCodes(planeCodesOfStoredLight(from), planeCodesOfStoredLight(to), weight, HdrTransfer.Hlg)
  val signal = signalFromTenBitCodes(shared[0], shared[1], shared[2])

  fun read(mask: Int): IntArray {
    val stored =
      FloatArray(signal.size) {
        val ambiguous = abs(signal[it] - FLOOR_SIGNAL) <= FLOOR_AMBIGUITY
        val flushes = if (ambiguous) (mask shr it) and 1 == 1 else signal[it] < FLOOR_SIGNAL
        if (flushes) 0f else halfStored(sceneFromHlgSignal(signal[it].toDouble()).toFloat())
      }
    return tenBitCodesFromSignal(
      FloatArray(stored.size) {
        (hlgSignalFromScene(stored[it].coerceIn(0f, 1f)) * TEN_BIT_STEPS).roundToInt() / TEN_BIT_STEPS
      },
    )
  }

  val reads = (0 until FLUSH_MASKS).map(::read)
  return CodeRange(IntArray(3) { c -> reads.minOf { it[c] } }, IntArray(3) { c -> reads.maxOf { it[c] } })
}

internal fun CodeRange.union(other: CodeRange): CodeRange =
  CodeRange(IntArray(3) { minOf(low[it], other.low[it]) }, IntArray(3) { maxOf(high[it], other.high[it]) })
