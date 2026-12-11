package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.WebGlOverlay
import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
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
  val levels: List<ClipLevel>,
  val cornersTested: Boolean,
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
  val orientation: PictureOrientation = PictureOrientation.Normal,
  val shutter: Duration? = null,
  val hasAlpha: Boolean = false,
) {
  val blursFrom: Duration? get() = trimStart.takeIf { shutter != null }

  val trimStartUs: Double get() = trimStart.microseconds()

  fun orientedAs(orientation: PictureOrientation): RenderedClip =
    if (orientation == this.orientation) this else copy(orientation)

  private fun copy(orientation: PictureOrientation): RenderedClip =
    RenderedClip(
      source = this.source,
      trimStart = this.trimStart,
      trimEndUs = this.trimEndUs,
      firstSlot = this.firstSlot,
      quadHalfW = this.quadHalfW,
      quadHalfH = this.quadHalfH,
      coverHalfW = this.coverHalfW,
      coverHalfH = this.coverHalfH,
      hasBars = this.hasBars,
      matrix = this.matrix,
      levels = this.levels,
      cornersTested = this.cornersTested,
      overlayMatrix = this.overlayMatrix,
      colorMatrix = this.colorMatrix,
      compositionColorMatrix = this.compositionColorMatrix,
      frames = this.frames,
      heldFrames = this.heldFrames,
      overlays = this.overlays,
      toneMapFrom = this.toneMapFrom,
      passStage = this.passStage,
      passesUnderFill = this.passesUnderFill,
      speed = this.speed,
      frameRate = this.frameRate,
      transitionIn = this.transitionIn,
      transitionOut = this.transitionOut,
      spanStart = this.spanStart,
      audioTrack = this.audioTrack,
      runStart = this.runStart,
      readStartUs = this.readStartUs,
      quadOffsetX = this.quadOffsetX,
      quadOffsetY = this.quadOffsetY,
      orientation = orientation,
      shutter = this.shutter,
      hasAlpha = this.hasAlpha,
    )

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
