package dev.jordond.filmstrip.ffmpeg.internal.preview

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.ffmpeg.internal.lowering.PreviewFrames
import dev.jordond.filmstrip.ffmpeg.internal.process.FrameStream
import dev.jordond.filmstrip.ffmpeg.internal.process.LIVE_FEED_FAILED
import dev.jordond.filmstrip.ffmpeg.internal.process.LiveFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.ResolvedInput
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.classifyExit
import dev.jordond.filmstrip.ffmpeg.internal.process.liveFeedFailure
import dev.jordond.filmstrip.ffmpeg.internal.process.missingSource
import dev.jordond.filmstrip.ffmpeg.internal.process.motionFailure
import dev.jordond.filmstrip.geometry.Size
import kotlin.time.Duration

internal class FfmpegPreviewStream(
  private val frames: FrameStream,
  private val scratch: Scratch,
  override val size: Size,
  override val startPosition: Duration,
  private val inputs: List<ResolvedInput>,
  private val sink: String,
  private val frameBytes: Int,
  private val split: PreviewFrames = PreviewFrames(rendered = null, held = 0),
  private val feeds: LiveFeeds? = null,
  override val audio: PreviewAudioFeed? = null,
  private val motion: MotionFeeds? = null,
  private val period: Duration = Duration.ZERO,
) : PreviewStream {
  private var rendered = 0L
  private var held = 0L
  private var last: ByteArray? = null

  val processId: Long? get() = frames.processId

  override suspend fun next(): ByteArray? {
    if (rendered == split.rendered && held < split.held) {
      held++
      return checkNotNull(last) { NOTHING_TO_HOLD }.copyOf()
    }

    val frame = ByteArray(frameBytes)
    if (!frames.read(frame)) return null
    rendered++
    motion?.reached(startPosition + period * rendered.toDouble())
    if (rendered == split.rendered && split.held > 0) last = frame.copyOf()
    return frame
  }

  override suspend fun exitStatus(): Int? {
    val status = frames.exitStatus()
    return if (feedFailure() != null) LIVE_FEED_FAILED else status
  }

  override fun errors(): String = feedFailure() ?: frames.errors()

  override fun exitError(status: Int): FilmstripError =
    classifyExit(
      exitCode = status,
      stderr = errors(),
      sink = sink,
      inputs = inputs,
      missingSource = inputs.missingSource(),
    )

  override fun close() {
    frames.close()
    audio?.close()
    feeds?.close()
    motion?.close()
    scratch.delete()
  }

  private fun feedFailure(): String? =
    feeds?.failure()?.let(::liveFeedFailure) ?: motion?.failure()?.let(::motionFailure)
}

private const val NOTHING_TO_HOLD = "The preview holds a frame over the tail but the graph rendered none."
