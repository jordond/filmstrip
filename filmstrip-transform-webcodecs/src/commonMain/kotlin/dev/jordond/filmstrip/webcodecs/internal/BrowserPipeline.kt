package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class BrowserPipeline(
  private val render: BrowserRender,
  private val sources: SourceCache,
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

    val compositor =
      BrowserCompositor.create(render.width, render.height, render.fill, render.hdrTransfer)
    try {
      val encoder = BrowserEncoder.open(render)
      var finished = false
      try {
        var emitted = encodeLead(compositor, encoder, onProgress)
        for (clip in render.clips) {
          emitted = encodeClip(clip, compositor, encoder, emitted, onProgress)
        }
        render.audioFormat?.let { format ->
          mixAudio(format, encoder)
        }
        val file = encoder.finish()
        finished = true
        return PipelineResult(file, emitted)
      } finally {
        if (!finished) encoder.cancel()
      }
    } finally {
      compositor.release()
    }
  }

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
      )
      encodeFrame(compositor, encoder, outputUs, render.stepUs)
      onProgress(slot + 1, outputUs)
    }
    return render.leadFrames
  }

  private suspend fun encodeClip(
    clip: RenderedClip,
    compositor: BrowserCompositor,
    encoder: BrowserEncoder,
    encodedSoFar: Long,
    onProgress: suspend (Long, Double) -> Unit,
  ): Long {
    if (clip.frames == 0L) return encodedSoFar
    val solid = clip.source as? MediaSource.Solid
    val stream =
      if (solid == null) framesOf(clip) ?: throw BrowserExportFailure(unreadableMessage(clip.source)) else null

    var emitted = encodedSoFar
    var current: VideoSample? = null
    var ahead: VideoSample? = solid?.let(::solidSample)
    try {
      compositor.clip(clip)
      if (stream != null) ahead = stream.next()
      for (slot in 0 until clip.frames + clip.heldFrames) {
        currentCoroutineContext().ensureActive()

        val drawn = minOf(slot, clip.frames - 1)
        val sourceUs = clip.sourceUsOf(drawn, render.frameRate)
        while (ahead != null && ahead.microsecondTimestamp <= sourceUs) {
          current?.close()
          current = ahead
          ahead = stream?.next()
        }

        val chosen = nearerOf(current, ahead, sourceUs) ?: break
        val slotUs = render.slotUs(clip.firstSlot + drawn)
        compositor.draw(
          chosen,
          slotUs,
          render.compositionOverlays,
          render.compositionPasses,
          render.compositionPassesOverOverlays,
        )

        val outputUs = render.slotUs(clip.firstSlot + slot)
        encodeFrame(compositor, encoder, outputUs, render.stepUs)

        emitted++
        onProgress(emitted, outputUs)
      }
    } finally {
      current?.close()
      ahead?.close()
      stream?.close()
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
)
