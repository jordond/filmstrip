package dev.jordond.filmstrip.media3.internal

import android.content.Context
import androidx.media3.common.Effect
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.effect.Media3Handle
import dev.jordond.filmstrip.effects.overlay.MAX_OVERLAYS_PER_EFFECT
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.alpha.joinsAlphaPlane
import dev.jordond.filmstrip.media3.internal.fill.FillCoverBlur
import dev.jordond.filmstrip.media3.internal.fill.FillFlatten
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.geometry.showsBlurredFill
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedEffect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.drawnRect
import kotlin.time.Duration

internal fun ResolvedClip.clipVideoEffects(
  fill: Fill,
  outputSize: Size,
  wrapper: EffectWrapper = UnwrappedEffects,
  sdPrimaries: Int? = null,
  transfer: HdrTransfer? = null,
  paint: Effect? = null,
): List<Effect> {
  val cuts = listOf(-1) + canvasEffectIndices
  val chain =
    cuts.indices.flatMap { segment ->
      val until = canvasEffectIndices.getOrNull(segment)?.plus(1) ?: effects.size
      effects.subList(cuts[segment] + 1, until).toMedia3Effects() +
        listOfNotNull(placement.canvases.getOrNull(segment)?.let(PlacedFrame::canvasOf))
    }
  val blackBars =
    if (fill is Fill.Blurred && placement.canvases.isNotEmpty()) listOf(FillFlatten(BLACK_BARS)) else emptyList()
  val placed =
    if (fill is Fill.Blurred && (placement.showsBlurredFill(outputSize) || info.video?.hasAlpha == true)) {
      FillCoverBlur(fill, outputSize, drawnRect, transfer)
    } else {
      PlacedFrame(drawnRect, outputSize)
    }
  val straight = StraightAlphaHead.takeIf { info.video?.hasAlpha == true && !joinsAlphaPlane }
  return listOfNotNull(straight, sdPrimaries?.let(::SdPrimariesHead), paint) +
    (chain + blackBars + placed).map(wrapper::wrap)
}

internal fun ResolvedClip.clipAudioProcessors(
  mixes: Boolean,
  liveGain: Boolean,
  copies: Boolean = false,
): List<AudioProcessor> =
  listOfNotNull(stereoFold().takeUnless { copies }) + kernelProcessors(audioEffects, span.start) +
    audioProcessors(gain, mixes, liveGain)

internal fun stereoFold(): AudioProcessor =
  ChannelMixingAudioProcessor().apply {
    putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(1, 1))
    putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(CHANNEL_COUNT, CHANNEL_COUNT))
    STEREO_FOLDS.forEach { (inputs, fold) ->
      putChannelMixingMatrix(ChannelMixingMatrix(inputs, CHANNEL_COUNT, fold.flatten().toFloatArray()))
    }
  }

internal fun audioProcessors(
  gain: ResolvedGain,
  mixes: Boolean,
  liveGain: Boolean = false,
): List<AudioProcessor> {
  val unity = gain.constant == 1f
  val format = if (mixes || (!liveGain && !unity)) outputFormatProcessors() else emptyList()
  return format + listOfNotNull(ClipGainProcessor(gain).takeIf { liveGain || !unity })
}

private fun outputFormatProcessors(): List<AudioProcessor> {
  val mixer = ChannelMixingAudioProcessor()
  INPUT_CHANNEL_COUNTS.forEach { inputs ->
    mixer.putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(inputs, CHANNEL_COUNT))
  }
  return listOf(ToInt16PcmAudioProcessor(), mixer)
}

internal fun clipAudioSpeed(
  lead: Duration,
  speed: SpeedSteps,
  length: Duration,
  then: List<AudioProcessor> = emptyList(),
): List<AudioProcessor> =
  listOfNotNull(AudioStartDrop(lead), stretchOf(speed, length)) +
    AudioLengthPin(length, reportsLength = true, pads = true) +
    then

private fun stretchOf(
  speed: SpeedSteps,
  length: Duration,
): AudioProcessor? =
  when (val factor = speed.constantFactor) {
    1.0 -> {
      null
    }
    null -> {
      val decoded = speed.steps.last().sourceTo
      StepStretch(StepPace(speed, decoded.inWholeMicroseconds, length.inWholeMicroseconds))
    }
    else -> {
      SonicAudioProcessor().apply { setSpeed(factor.toFloat()) }
    }
  }

internal fun List<ResolvedEffect>.toMedia3Effects(): List<Effect> {
  val effects = mutableListOf<Effect>()
  val overlays = mutableListOf<() -> TextureOverlay>()

  fun flush() {
    if (overlays.isEmpty()) return
    effects += OverlayPass(overlays.toList())
    overlays.clear()
  }

  forEach { resolved ->
    when (val handle = resolved.effect.handle) {
      is Media3Handle.Overlay -> {
        overlays += handle.newOverlay
        if (overlays.size == MAX_OVERLAYS_PER_EFFECT) flush()
      }
      is Media3Handle.Video -> {
        flush()
        effects += handle.effect
      }
    }
  }

  flush()
  return effects
}

private class OverlayPass(
  private val overlays: List<() -> TextureOverlay>,
) : GlEffect {
  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram = OverlayEffect(overlays.map { it() }).toGlShaderProgram(context, useHdr)
}

private const val CHANNEL_COUNT = 2
private val INPUT_CHANNEL_COUNTS = listOf(1, 2)

private const val HALF_POWER = 0.7071f
private const val HALF = 0.5f
private val FRONT_LEFT = listOf(1f, 0f)
private val FRONT_RIGHT = listOf(0f, 1f)
private val CENTRE = listOf(HALF_POWER, HALF_POWER)
private val LOW_FREQUENCY = listOf(HALF, HALF)
private val LEFT_SURROUND = listOf(HALF_POWER, 0f)
private val RIGHT_SURROUND = listOf(0f, HALF_POWER)

private val STEREO_FOLDS: Map<Int, List<List<Float>>> =
  mapOf(
    3 to listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE),
    4 to listOf(FRONT_LEFT, FRONT_RIGHT, LEFT_SURROUND, RIGHT_SURROUND),
    5 to listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE, LEFT_SURROUND, RIGHT_SURROUND),
    6 to listOf(FRONT_LEFT, FRONT_RIGHT, CENTRE, LOW_FREQUENCY, LEFT_SURROUND, RIGHT_SURROUND),
    8 to
      listOf(
        FRONT_LEFT,
        FRONT_RIGHT,
        CENTRE,
        LOW_FREQUENCY,
        LEFT_SURROUND,
        RIGHT_SURROUND,
        LEFT_SURROUND,
        RIGHT_SURROUND,
      ),
  )

private val BLACK_BARS = ArgbColor(0xFF000000)
