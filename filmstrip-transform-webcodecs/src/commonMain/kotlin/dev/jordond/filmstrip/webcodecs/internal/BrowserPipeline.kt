package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import dev.jordond.filmstrip.webcodecs.internal.render.LayerSide
import dev.jordond.filmstrip.webcodecs.internal.render.TransitionSide
import dev.jordond.filmstrip.webcodecs.internal.render.snapshot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class BrowserPipeline(
  private val render: BrowserRender,
  private val sources: SourceCache,
  private val stills: StillSamples = StillSamples(render.textureSide),
  private val compositorOf: () -> BrowserCompositor = {
    BrowserCompositor.create(render.width, render.height, render.fill, render.hdrTransfer)
  },
  private val framesOf: suspend (RenderedClip) -> FrameStream? = { clip ->
    sources
      .open(
        clip.source,
      )?.frames(clip.readStartUs, clip.trimEndUs, tenBit = render.readsPlanes(clip))
  },
) {
  /**
   * Runs the export and returns the muxed file, still in memory and not yet handed to anyone.
   *
   * The mix runs after every video frame is encoded, not before, so the video loop's own memory is
   * released before [BrowserAudioMix] starts allocating its own.
   *
   * @param onProgress Called after every encoded frame with the running count and the output
   *   timeline position it landed at.
   */
  suspend fun run(onProgress: suspend (Long, Double) -> Unit): PipelineResult {
    if (!render.writesVideo) return runAudioOnly()

    val compositor = compositorOf()
    val layers = render.layers.filter { it.draws }.map { LayerCursor(it, framesOf, stills, compositor::forgetStill) }
    try {
      val encoder = BrowserEncoder.open(render)
      var finished = false
      try {
        var emitted = encodeLead(compositor, encoder, layers, onProgress)
        emitted = encodeClips(compositor, encoder, layers, emitted, onProgress)
        layers.forEach(LayerCursor::close)
        render.audioFormat?.let { format ->
          mixAudio(format, encoder)
        }
        val file = encoder.finish()
        finished = true
        return PipelineResult(file, emitted, stills.limits)
      } finally {
        if (!finished) encoder.cancel()
      }
    } finally {
      layers.forEach(LayerCursor::close)
      compositor.release()
    }
  }

  private suspend fun layersAt(
    layers: List<LayerCursor>,
    slot: Long,
  ): List<LayerSide> = layers.mapNotNull { it.sideAt(slot, render.frameRate) }

  private suspend fun runAudioOnly(): PipelineResult {
    val encoder = BrowserEncoder.open(render)
    var finished = false
    try {
      render.audioFormat?.let { format ->
        mixAudio(format, encoder)
      }
      val file = encoder.finish()
      finished = true
      return PipelineResult(file, 0)
    } finally {
      if (!finished) encoder.cancel()
    }
  }

  private suspend fun mixAudio(
    format: AudioFormat,
    encoder: BrowserEncoder,
  ) {
    BrowserAudioMix.mixInto(
      tracks = render.audioTracks,
      format = format,
      duration = render.duration,
      sources = sources,
      mixEffects = render.mixAudioEffects,
    ) { encoder.addAudio(it) }
  }

  private suspend fun encodeLead(
    compositor: BrowserCompositor,
    encoder: BrowserEncoder,
    layers: List<LayerCursor>,
    onProgress: suspend (Long, Double) -> Unit,
  ): Long {
    for (slot in 0 until render.leadFrames) {
      currentCoroutineContext().ensureActive()

      val outputUs = render.slotUs(slot)
      compositor.drawFill(
        outputUs,
        render.compositionOverlays,
        render.compositionPasses,
        render.compositionPassesOverOverlays,
        layersAt(layers, slot),
      )
      encodeFrame(compositor, encoder, outputUs, render.stepUs)
      onProgress(slot + 1, outputUs)
    }
    return render.leadFrames
  }

  private suspend fun encodeClips(
    compositor: BrowserCompositor,
    encoder: BrowserEncoder,
    layers: List<LayerCursor>,
    encodedSoFar: Long,
    onProgress: suspend (Long, Double) -> Unit,
  ): Long {
    var emitted = encodedSoFar
    val open = mutableListOf<ClipCursor>()
    try {
      for ((index, clip) in render.clips.withIndex()) {
        if (clip.frames == 0L) continue
        val edge = clip.transitionIn?.takeIf { it.partner is TransitionPartner.Clip }
        val partner = if (edge == null) null else open.lastOrNull()
        if (edge != null) {
          val expected = render.clips[(edge.partner as TransitionPartner.Clip).index]
          check(
            partner != null && partner.origin === expected,
          ) { "A transition between two clips needs its outgoing clip open." }
        }
        if (partner == null) {
          open.forEach { it.closeOn(compositor) }
          open.clear()
        }
        val cursor = ClipCursor.open(clip, framesOf, stills)
        open += cursor
        val ownSlots = ownSlotsOf(index)
        emitted = encodeClip(cursor, partner, edge, ownSlots, compositor, encoder, layers, emitted, onProgress)
      }
    } finally {
      open.forEach { it.closeOn(compositor) }
    }
    return emitted
  }

  private fun ownSlotsOf(index: Int): Long {
    val clip = render.clips[index]
    val next = render.clips.drop(index + 1).firstOrNull { it.frames > 0 }
    val all = clip.frames + clip.heldFrames
    return if (next == null) all else minOf(all, next.firstSlot - clip.firstSlot)
  }

  private suspend fun encodeClip(
    cursor: ClipCursor,
    partner: ClipCursor?,
    edge: ResolvedTransition?,
    ownSlots: Long,
    compositor: BrowserCompositor,
    encoder: BrowserEncoder,
    layers: List<LayerCursor>,
    encodedSoFar: Long,
    onProgress: suspend (Long, Double) -> Unit,
  ): Long {
    val clip = cursor.clip
    var emitted = encodedSoFar
    compositor.clip(clip)
    for (slot in 0 until ownSlots) {
      currentCoroutineContext().ensureActive()

      val drawn = minOf(slot, clip.frames - 1)
      val sourceUs = clip.sourceUsOf(drawn, render.frameRate)
      val chosen = cursor.frameAt(sourceUs) ?: break
      val drawnSlot = clip.firstSlot + drawn
      val side =
        if (partner != null && edge != null && drawnSlot in edge.slots) {
          val other = partner.clip
          val otherUs = other.sourceUsOf(drawnSlot - other.firstSlot, render.frameRate)
          val frame =
            partner.frameAt(otherUs) ?: throw BrowserExportFailure(unreadableMessage(other.source))
          TransitionSide(other, frame.sample, frame.reference)
        } else {
          null
        }
      val slotUs = render.slotUs(drawnSlot)
      val outputSlot = clip.firstSlot + slot
      val outputUs = render.slotUs(outputSlot)
      compositor.draw(
        chosen.sample,
        slotUs,
        render.compositionOverlays,
        render.compositionPasses,
        render.compositionPassesOverOverlays,
        side,
        layersAt(layers, outputSlot),
        outputUs,
        chosen.reference,
      )
      if (edge != null && drawnSlot >= edge.slots.last) partner?.closeOn(compositor)

      encodeFrame(compositor, encoder, outputUs, render.stepUs)

      emitted++
      onProgress(emitted, outputUs)
    }
    return emitted
  }

  private suspend fun encodeFrame(
    compositor: BrowserCompositor,
    encoder: BrowserEncoder,
    outputUs: Double,
    stepUs: Double,
  ) {
    val frame = compositor.snapshot(outputUs, stepUs)
    try {
      encoder.add(frame)
    } finally {
      frame.close()
    }
  }
}

internal class PipelineResult(
  val file: EncodedFile,
  val encodedFrames: Long,
  val limits: List<Degradation> = emptyList(),
)

private fun ClipCursor.closeOn(compositor: BrowserCompositor) {
  close()
  val source = clip.source
  if (source is MediaSource.Image) compositor.forgetStill(clip)
}
