package dev.jordond.filmstrip.webcodecs.internal.preview

import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import dev.jordond.filmstrip.webcodecs.internal.ClipKey
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.RenderedLayer
import kotlin.time.Duration

internal class PreviewSlot(
  private val render: BrowserRender,
  val key: ClipKey,
  val clip: RenderedClip,
  private val slot: Long,
  private val writtenSlot: Long = clip.firstSlot + slot,
  val partner: PreviewSlot? = null,
) {
  val sourceUs: Double get() = clip.sourceUsOf(slot, render.frameRate)

  val outputUs: Double get() = render.slotUs(clip.firstSlot + slot)

  val writtenUs: Double get() = render.slotUs(writtenSlot)
}

internal fun primaryKey(clip: Int): ClipKey = ClipKey(0, clip)

internal fun BrowserRender.layerSlotsAt(written: Long): List<Pair<RenderedLayer, PreviewSlot>> =
  layers.withIndex().mapNotNull { (index, layer) ->
    if (!layer.draws) return@mapNotNull null
    val clip = layer.clipAt(written) ?: return@mapNotNull null
    val edge = clip.transitionIn?.takeIf { written in it.slots }
    val other = (edge?.partner as? TransitionPartner.Clip)?.let { layer.clipOfTrackIndex(it.index) }
    val outgoing =
      other?.let { PreviewSlot(this, ClipKey(index + 1, layer.clips.indexOf(it)), it, written - it.firstSlot) }
    layer to
      PreviewSlot(
        this,
        ClipKey(index + 1, layer.clips.indexOf(clip)),
        clip,
        written - clip.firstSlot,
        partner = outgoing,
      )
  }

internal fun BrowserRender.writtenSlotOf(position: Duration): Long =
  outputSlotOf(position, frameRate).coerceAtMost(estimatedFrames - 1).coerceAtLeast(0)

internal fun BrowserRender.leadAt(position: Duration): Double? {
  if (leadFrames == 0L || !writesVideo) return null

  val slot = outputSlotOf(position, frameRate)
  return if (slot < leadFrames) slotUs(slot) else null
}

internal fun BrowserRender.previewSlotAt(position: Duration): PreviewSlot? {
  if (!writesVideo) return null
  val slot = outputSlotOf(position, frameRate)

  clips.forEachIndexed { index, clip ->
    val edge =
      clip.transitionIn?.takeIf { clip.frames > 0 && it.partner is TransitionPartner.Clip } ?: return@forEachIndexed
    if (slot !in edge.slots) return@forEachIndexed
    val otherIndex = (edge.partner as TransitionPartner.Clip).index
    val other = clips[otherIndex]
    val outgoing = PreviewSlot(this, primaryKey(otherIndex), other, slot - other.firstSlot)
    return PreviewSlot(this, primaryKey(index), clip, (slot - clip.firstSlot).coerceAtLeast(0), partner = outgoing)
  }

  var held: Int? = null
  clips.forEachIndexed { index, clip ->
    if (clip.frames == 0L) return@forEachIndexed
    if (slot < clip.firstSlot + clip.frames) {
      return PreviewSlot(this, primaryKey(index), clip, (slot - clip.firstSlot).coerceAtLeast(0))
    }
    held = index
  }
  val holder = held ?: return null
  val last = clips[holder]
  return PreviewSlot(this, primaryKey(holder), last, last.frames - 1, writtenSlot = writtenSlotOf(position))
}
