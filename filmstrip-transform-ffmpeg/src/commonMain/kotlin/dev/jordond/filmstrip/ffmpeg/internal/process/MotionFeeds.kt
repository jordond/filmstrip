package dev.jordond.filmstrip.ffmpeg.internal.process

import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.motionCommand
import dev.jordond.filmstrip.ffmpeg.internal.lowering.motionOpens
import dev.jordond.filmstrip.ffmpeg.internal.lowering.motionResumesAt
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewSeek
import dev.jordond.filmstrip.ffmpeg.internal.lowering.readingGraphFrom
import kotlin.time.Duration

internal interface MotionFeeds {
  val secret: ProcessSecret?

  fun urlOf(input: InputSource.Moving): String

  fun start(
    runs: List<MotionRun>,
    at: Duration,
  )

  fun reached(at: Duration)

  fun failure(): String?

  fun close()
}

internal class MotionRun(
  val source: InputSource.Moving,
  val command: List<String>,
  val firstFrame: List<String>,
  val opens: Duration,
  val resumes: List<String>? = null,
)

internal expect fun openMotionFeeds(
  sources: List<InputSource.Moving>,
  scratch: Scratch,
  bind: (Int) -> MotionChannels?,
): MotionFeeds

internal fun Invocation.motionFeeds(
  scratch: Scratch,
  bind: (Int) -> MotionChannels?,
): MotionFeeds? {
  val sources = inputs.mapNotNull { it.source as? InputSource.Moving }
  return if (sources.isEmpty()) null else openMotionFeeds(sources, scratch, bind)
}

internal fun Invocation.motionRuns(
  toolchain: Toolchain,
  scratch: Scratch,
  resolvedInputs: List<ResolvedInput>,
  previewAt: Duration?,
): List<MotionRun> =
  inputs.mapNotNull { it.source as? InputSource.Moving }.map { source ->
    val feed = source.feed
    val commandOf = { firstFrameOnly: Boolean, resumesAt: Duration? ->
      motionCommand(
        feed = feed,
        ffmpeg = toolchain.ffmpeg,
        path = resolvedInputs[feed.input].path,
        resolvedSidecars = feed.sidecars.map { scratch.write(it) },
        previewAt = previewAt,
        firstFrameOnly = firstFrameOnly,
        resumesAt = resumesAt,
      ).readingGraphFrom(scratch)
    }
    MotionRun(
      source = source,
      command = commandOf(false, null),
      firstFrame = commandOf(true, null),
      opens = previewAt?.let { motionOpens(feed, previewSeek(it)) } ?: Duration.ZERO,
      resumes = motionResumesAt(feed)?.let { commandOf(false, it) },
    )
  }

internal fun motionFailure(reason: String): String = "A moving clip could not be read: $reason"
