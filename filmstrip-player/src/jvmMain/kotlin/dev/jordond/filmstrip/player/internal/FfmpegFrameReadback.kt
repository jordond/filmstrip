package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStream
import dev.jordond.filmstrip.ffmpeg.internal.preview.PreviewStreamResult
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.ReadbackCallback
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.time.Duration

internal class PreviewFrame(
  val position: Duration,
  val pixels: ByteArray,
)

internal suspend fun PreviewStream.frameAt(
  at: Duration,
  frameRate: FrameRate,
): PreviewFrame? {
  val target = outputSlotOf(at, frameRate)
  var slot = outputSlotOf(startPosition, frameRate)
  while (true) {
    val pixels = next() ?: return null
    if (slot >= target) return PreviewFrame(outputSlotTime(slot, frameRate), pixels)
    slot++
  }
}

internal suspend fun PreviewStream.failedExit(): FilmstripError? =
  exitStatus()
    ?.takeIf {
      it != 0
    }?.let { exitError(it) }

internal sealed interface SlotRender {
  class Shown(
    val frame: PreviewFrame,
  ) : SlotRender

  class Failed(
    val error: PlaybackError,
  ) : SlotRender
}

@OptIn(FilmstripImplementation::class)
internal class FfmpegFrameReadback(
  private val scope: CoroutineScope,
  private val planner: FfmpegPreviewPlanner,
  private val plan: () -> PreviewPlan?,
  private val composition: () -> Composition?,
  private val presented: () -> PreviewFrame?,
  private val snap: (Duration) -> Duration,
) : PreviewFrameReadback,
  HdrPreviewReadback {
  override fun requestFrame(
    position: Duration,
    callback: ReadbackCallback,
  ): Cancellable {
    val job = scope.launch { callback.onReadback(render(position)) }
    return Cancellable { job.cancel() }
  }

  private suspend fun render(position: Duration): ReadbackResult {
    val current = plan() ?: return ReadbackResult.Failure(PlaybackError.SourceUnreadable(NOTHING_LOADED))
    val edit = composition() ?: return ReadbackResult.Failure(PlaybackError.SourceUnreadable(NOTHING_LOADED))
    val at = snap(position)

    presented()?.takeIf { it.answers(position, at, current.frameRate) }?.let { standing ->
      return ReadbackResult.Success(standing.toReadbackFrame(current))
    }

    return when (val shown = renderSlot(current, edit, at)) {
      is SlotRender.Shown -> ReadbackResult.Success(shown.frame.toReadbackFrame(current))
      is SlotRender.Failed -> ReadbackResult.Failure(shown.error)
    }
  }

  suspend fun renderSlot(at: Duration): SlotRender {
    val current = plan() ?: return SlotRender.Failed(PlaybackError.SourceUnreadable(NOTHING_LOADED))
    val edit = composition() ?: return SlotRender.Failed(PlaybackError.SourceUnreadable(NOTHING_LOADED))
    return renderSlot(current, edit, snap(at))
  }

  private suspend fun renderSlot(
    current: PreviewPlan,
    edit: Composition,
    at: Duration,
  ): SlotRender {
    val stream =
      when (val opened = planner.open(current, edit, at)) {
        is PreviewStreamResult.Refused -> return SlotRender.Failed(opened.error.toPlaybackError())
        is PreviewStreamResult.Opened -> opened.stream
      }

    try {
      val frame =
        stream.frameAt(at, current.frameRate)
          ?: return SlotRender.Failed(
            stream.failedExit()?.toPlaybackError() ?: PlaybackError.Underlying(NO_CODE, noFrame(at)),
          )
      return SlotRender.Shown(frame)
    } finally {
      stream.close()
    }
  }

  override suspend fun hdrFrameAt(position: Duration): HdrPreviewResult = scope.async { renderCodes(position) }.await()

  private suspend fun renderCodes(position: Duration): HdrPreviewResult {
    val current = plan() ?: return HdrPreviewResult.Failure(PlaybackError.SourceUnreadable(NOTHING_LOADED))
    val edit = composition() ?: return HdrPreviewResult.Failure(PlaybackError.SourceUnreadable(NOTHING_LOADED))
    val transfer =
      current.resolved.hdrTransfer ?: return HdrPreviewResult.Failure(PlaybackError.SourceUnreadable(NO_HDR_GRADE))
    val at = snap(position)

    val stream =
      when (val opened = planner.openCodes(current, edit, at)) {
        is PreviewStreamResult.Refused -> return HdrPreviewResult.Failure(opened.error.toPlaybackError())
        is PreviewStreamResult.Opened -> opened.stream
      }

    try {
      val frame =
        stream.frameAt(at, current.frameRate)
          ?: return HdrPreviewResult.Failure(
            stream.failedExit()?.toPlaybackError() ?: PlaybackError.Underlying(NO_CODE, noFrame(at)),
          )
      val size = current.resolved.output.size
      return HdrPreviewResult.Success(HdrPreviewFrame(interleaved(frame.pixels, size), size, frame.position, transfer))
    } finally {
      stream.close()
    }
  }

  private fun interleaved(
    planes: ByteArray,
    size: Size,
  ): ShortArray {
    val plane = size.width * size.height
    return ShortArray(plane * CODES) { index ->
      val at = ((index % CODES) * plane + index / CODES) * 2
      ((planes[at].toInt() and BYTE) or ((planes[at + 1].toInt() and BYTE) shl Byte.SIZE_BITS)).toShort()
    }
  }

  private fun PreviewFrame.answers(
    requested: Duration,
    landing: Duration,
    frameRate: FrameRate,
  ): Boolean {
    if (landing == position) return true
    val before = outputSlotTime(outputSlotOf(position, frameRate) - 1, frameRate)
    return requested > before && requested < position
  }

  private fun PreviewFrame.toReadbackFrame(plan: PreviewPlan): ReadbackFrame =
    ReadbackFrame(
      pixels = pixels,
      size = plan.resolved.output.size,
      presentationTime = position,
      colorSpace = if (plan.resolved.hdrTransfer != null) ColorSpace.Bt2020 else ColorSpace.Bt709,
      renderScale = plan.info.renderScale,
    )

  private companion object {
    const val NOTHING_LOADED = "No composition is loaded, so there is no frame to render."
    const val NO_HDR_GRADE = "The composition is on an SDR grade, so there are no HDR codes to read."
    const val CODES = 3
    const val BYTE = 0xFF
    val NO_CODE = null

    fun noFrame(at: Duration): String = "The preview ran out of frames before $at."
  }
}
