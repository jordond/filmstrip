package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.audio.BrowserAudioMix
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.render.BrowserCompositor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The export itself: every clip demuxed, decoded, drawn through one WebGL pass, encoded and muxed,
 * with the composition's audio mixed and encoded alongside it.
 *
 * The video loop runs in Kotlin, one frame at a time, with backpressure, cancellation between frames
 * and a `try`/`finally` around every frame. Crossing the boundary once per frame costs a handle
 * reference, not a copy.
 *
 * @param framesOf Opens the decoded frames of one clip, or answers null when its source is unreadable.
 */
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

  /**
   * Mixes the composition's audio into a file that carries no video track.
   *
   * No compositor is created and no clip is walked, so the run is the mix and nothing else. There
   * are no frames to report against, which is why nothing here calls back with progress.
   */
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

  /**
   * Encodes the fill once for each of the render's lead slots, from the start of the composition, so the picture opens
   * where the audio mix does.
   *
   * @return How many frames went in, which is where the clips carry the count on from.
   */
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

  /**
   * Walks one clip's output slots, which is where the requested frame rate is honoured: a slot is
   * filled with whichever decoded frame sits closest to it, so a source at another rate is
   * duplicated or dropped into place rather than passed through at its own rate.
   *
   * A clip that covers no slot is passed over without opening its source. After its own slots a clip walks its
   * [RenderedClip.heldFrames] as well, each one the last covered slot drawn again at that slot's time and written at
   * its own, so the finished frame holds still to the end of the composition.
   */
  private suspend fun encodeClip(
    clip: RenderedClip,
    compositor: BrowserCompositor,
    encoder: BrowserEncoder,
    encodedSoFar: Long,
    onProgress: suspend (Long, Double) -> Unit,
  ): Long {
    if (clip.frames == 0L) return encodedSoFar
    // A solid shows one frame of its colour on every slot, so it opens no stream at all.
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

/**
 * What one run produced: the file, and how many frames actually went into it.
 */
internal class PipelineResult(
  val file: EncodedFile,
  val encodedFrames: Long,
)
