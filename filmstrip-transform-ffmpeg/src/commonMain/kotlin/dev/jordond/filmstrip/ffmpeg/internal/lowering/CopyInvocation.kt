package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.ffmpeg.internal.process.BytesRoot
import dev.jordond.filmstrip.ffmpeg.internal.process.readablePath
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.videoSlots
import kotlin.time.Duration
import kotlin.time.DurationUnit

internal const val UNREADABLE_SOURCE: String =
  "A source with no file reached the graph. FfmpegPlanner refuses those before it lowers."

internal fun ResolvedComposition.copyInvocation(
  seekBase: Duration?,
  sdColors: Map<MediaSource, SdColor>,
  bytesRoot: BytesRoot,
  copyVideoPackets: Int?,
): Invocation {
  val clip = tracks.first().clips.first()
  val windowsEnd = clip.end < clip.info.duration
  val source =
    InputSource.OfPath(
      checkNotNull(readablePath(clip.source, bytesRoot)) { UNREADABLE_SOURCE },
      clip.source.describe(),
    )
  return Invocation(
    inputs =
      listOf(
        InputSpec(
          source = source,
          durationSeconds =
            clip.sourceDuration.toDouble(DurationUnit.SECONDS).takeIf { windowsEnd },
          startSeconds = clip.start.takeIf { it > Duration.ZERO }?.toDouble(DurationUnit.SECONDS),
        ),
      ),
    filterGraph = "",
    videoLabel = null,
    audioLabel = null,
    output = output,
    videoEncoder = null,
    duration = duration,
    copy = true,
    previewColor = sdColors[clip.source]?.toBt709Nodes(clip.decodedFrame).orEmpty(),
    hdrTransfer = hdrTransfer,
    seeks = listOfNotNull(seekBase?.let { InputSeek(0, it, clip.speed) }),
    videoSlots = videoSlots,
    copyVideoPackets = copyVideoPackets?.takeIf { windowsEnd },
    copyAudioTrack = clip.audioTrack?.ordinal,
  )
}
