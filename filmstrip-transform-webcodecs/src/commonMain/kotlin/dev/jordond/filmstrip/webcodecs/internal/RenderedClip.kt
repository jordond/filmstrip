package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.SpeedSteps
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedAudioTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.DurationUnit

internal class RenderedClip(
  val source: MediaSource,
  val trimStart: Duration,
  val trimEndUs: Double,
  val firstSlot: Long,
  val quadHalfW: Float,
  val quadHalfH: Float,
  val coverHalfW: Float,
  val coverHalfH: Float,
  val hasBars: Boolean,
  val matrix: TextureMatrix,
  val canvases: List<ClipCanvas>,
  val overlayMatrix: TextureMatrix,
  val colorMatrix: FloatArray,
  val compositionColorMatrix: FloatArray,
  val frames: Long,
  val heldFrames: Long,
  val overlays: List<WebGlOverlay>,
  val toneMapFrom: HdrTransfer?,
  val passStage: ClipPassStage? = null,
  val passesUnderFill: List<WebGlPass> = emptyList(),
  val speed: SpeedSteps,
  val frameRate: FrameRate,
  val transitionIn: ResolvedTransition?,
  val transitionOut: ResolvedTransition?,
  val spanStart: Duration,
  val audioTrack: ResolvedAudioTrack?,
  val runStart: Duration = trimStart,
  val readStartUs: Double = trimStart.microseconds(),
  val quadOffsetX: Float = 0f,
  val quadOffsetY: Float = 0f,
) {
  val trimStartUs: Double get() = trimStart.microseconds()

  fun sourceUsOf(
    slot: Long,
    frameRate: FrameRate,
  ): Double = sourceTimeOfSlot(trimStart, spanStart, speed, firstSlot + slot, frameRate, runStart).microseconds()

  fun outputUsOf(sourceUs: Double): Double =
    if (speed.constantFactor ==
      1.0
    ) {
      sourceUs
    } else {
      speed.outputOffsetAt(sourceUs.microseconds).toDouble(DurationUnit.MICROSECONDS)
    }
}
