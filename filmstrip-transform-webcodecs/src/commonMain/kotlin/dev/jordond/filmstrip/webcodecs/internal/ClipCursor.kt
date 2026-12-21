@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.render.LayerSide
import dev.jordond.filmstrip.webcodecs.internal.render.TransitionSide
import kotlin.js.ExperimentalWasmJsInterop

internal class ClipCursor private constructor(
  val clip: RenderedClip,
  val origin: RenderedClip,
  private val run: FrameRun,
  private val release: (() -> Unit)? = null,
) {
  private var closed = false

  suspend fun frameAt(sourceUs: Double): ShownFrame? = run.frameAt(sourceUs)

  fun close() {
    if (closed) return
    closed = true
    run.close()
    release?.invoke()
  }

  companion object {
    suspend fun open(
      clip: RenderedClip,
      framesOf: suspend (RenderedClip) -> FrameStream?,
      stills: StillSamples? = null,
    ): ClipCursor {
      val solid = clip.source as? MediaSource.Solid
      if (solid != null) return ClipCursor(clip, clip, heldRun(solidSample(solid)))
      val still = clip.source as? MediaSource.Image
      if (still != null) {
        val opened = checkNotNull(stills) { "A still clip needs the still samples." }.open(clip, still.image)
        return ClipCursor(clip.orientedAs(opened.orientation), clip, heldRun(opened.sample), opened.release)
      }
      val stream = framesOf(clip) ?: throw BrowserExportFailure(unreadableMessage(clip.source))
      return ClipCursor(clip, clip, FrameRun.open(stream, clip.readStartUs, clip.blursFrom))
    }

    private fun heldRun(sample: VideoSample): FrameRun = FrameRun(null, sample, sample.microsecondTimestamp, null)
  }
}

internal class LayerCursor(
  private val layer: RenderedLayer,
  private val framesOf: suspend (RenderedClip) -> FrameStream?,
  private val stills: StillSamples,
  private val forgetStill: (RenderedClip) -> Unit,
) {
  private var cursor: ClipCursor? = null
  private var partner: ClipCursor? = null

  suspend fun sideAt(
    slot: Long,
    frameRate: FrameRate,
  ): LayerSide? {
    val clip = layer.clipAt(slot)
    if (clip == null) {
      close()
      return null
    }
    val edge = clip.transitionIn?.takeIf { slot in it.slots }
    val outgoing = (edge?.partner as? TransitionPartner.Clip)?.let { layer.clipOfTrackIndex(it.index) }
    if (cursor?.origin !== clip) enter(clip, outgoing)
    val open = checkNotNull(cursor)
    val frame =
      open.frameAt(clip.sourceUsOf(slot - clip.firstSlot, frameRate))
        ?: throw BrowserExportFailure(unreadableMessage(clip.source))
    val held = partner
    if (held == null || outgoing == null) {
      releasePartner()
      return LayerSide(layer, open.clip, frame.sample, reference = frame.reference)
    }
    val other = held.clip
    val behind =
      held.frameAt(other.sourceUsOf(slot - other.firstSlot, frameRate))
        ?: throw BrowserExportFailure(unreadableMessage(other.source))
    val partnerSide = TransitionSide(other, behind.sample, behind.reference)
    return LayerSide(layer, open.clip, frame.sample, partnerSide, frame.reference)
  }

  private suspend fun enter(
    clip: RenderedClip,
    outgoing: RenderedClip?,
  ) {
    val previous = cursor
    cursor = null
    releasePartner()
    if (previous != null && outgoing != null && previous.origin === outgoing) {
      partner = previous
    } else {
      previous?.let(::release)
    }
    cursor = ClipCursor.open(clip, framesOf, stills)
  }

  private fun releasePartner() {
    partner?.let(::release)
    partner = null
  }

  private fun release(held: ClipCursor) {
    held.close()
    if (held.clip.source is MediaSource.Image) forgetStill(held.clip)
  }

  fun close() {
    releasePartner()
    cursor?.let(::release)
    cursor = null
  }
}
