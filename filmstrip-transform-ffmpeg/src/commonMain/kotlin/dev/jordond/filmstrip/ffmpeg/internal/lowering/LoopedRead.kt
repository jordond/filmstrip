package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.ffmpeg.internal.probe.AudioStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal val STRIDE_GUARD: Duration = 1.seconds

internal class PassWindow(
  val start: Duration,
  val end: Duration,
  val shift: Duration,
  val pictureEnd: Duration? = null,
  val stream: PassStream = PassStream.Picture,
) {
  fun nodes(): List<FilterNode> {
    val sourceTime = "PTS-(${listSeconds(shift)})/TB"
    val held = pictureEnd?.let { "min($sourceTime,${listSeconds(it)}/TB)" } ?: sourceTime
    val sound = stream is PassStream.Sound
    return listOf(
      FilterNode(if (sound) "atrim" else "trim", "start" to listSeconds(start), "end" to listSeconds(end)),
      FilterNode(if (sound) "asetpts" else "setpts", "expr" to "round($held)"),
    )
  }
}

internal class LoopedRead(
  val stride: Duration,
  val origin: Duration,
  val entries: List<ConcatEntry>,
  val pictureEnd: Duration?,
  private val entryOfPass: List<Int?>,
  val stream: PassStream = PassStream.Picture,
) {
  fun passWindow(pass: Int): PassWindow? =
    entryOfPass.getOrNull(pass)?.let { entry ->
      PassWindow(stride * entry, stride * (entry + 1), stride * entry - origin, pictureEnd, stream)
    }

  fun listText(): String = concatListText(entries)
}

internal fun relInOf(opening: Duration): Duration = opening.inWholeSeconds.coerceAtLeast(0).seconds

internal fun passStrideOf(
  sourceLength: Duration,
  origin: Duration,
): Duration {
  val reach = sourceLength - origin.coerceAtMost(Duration.ZERO) + STRIDE_GUARD
  val whole = reach.inWholeSeconds.seconds
  return if (whole < reach) whole + 1.seconds else whole
}

internal fun loopedReadOf(
  path: String,
  reads: List<Boolean>,
  sourceLength: Duration,
  read: PassRead,
  stream: PassStream = PassStream.Picture,
): LoopedRead {
  val stride = passStrideOf(sourceLength, read.origin)
  var entries = 0
  val entryOfPass = reads.map { lays -> if (lays) entries++ else null }
  return LoopedRead(
    stride = stride,
    origin = read.origin,
    entries = List(entries) { ConcatEntry(path, read.inpoint, read.outpoint, stride) },
    pictureEnd = read.pictureEnd,
    entryOfPass = entryOfPass,
    stream = stream,
  )
}

internal fun soundRelInOf(
  audio: AudioStart,
  opening: Duration,
): Duration? = relInOf(opening).takeIf { audio.countsEverySample }

internal data class LoopedKey(
  val trackIndex: Int,
  val sourceIndex: Int,
)

internal class LoopedAsk(
  val trackIndex: Int,
  val source: MediaSource,
  val sourceIndex: Int,
  val sound: SoundAsk?,
  val laysPicture: List<Boolean>,
  val sourceLength: Duration,
  val opening: Duration,
  val end: Duration,
) {
  val audioOrdinal: Int? get() = sound?.ordinal
  val key: LoopedKey get() = LoopedKey(trackIndex, sourceIndex)
}

internal class SoundAsk(
  val ordinal: Int,
  val readsSound: List<Boolean>,
  val opening: Duration,
  val end: Duration,
)

internal class LoopedSource(
  val read: LoopedRead,
  val sound: LoopedRead? = null,
)

internal fun ResolvedComposition.loopedAsks(): List<LoopedAsk> {
  if (path == ExportPath.Copy || audio == AudioSpec.AudioOnly) return emptyList()
  val frameRate = output.frameRate
  return tracks.flatMapIndexed { trackIndex, track ->
    if (trackIndex != 0 && track.layer == null) return@flatMapIndexed emptyList()
    val readsAudio = trackIndex == 0 && output.audioFormat != null && track.content != TrackContent.Video
    loopedAsksOf(trackIndex, track.clips, readsAudio, frameRate)
  }
}

private fun loopedAsksOf(
  trackIndex: Int,
  clips: List<ResolvedClip>,
  readsAudio: Boolean,
  frameRate: FrameRate,
): List<LoopedAsk> =
  clips.groupBy { it.sourceIndex }.mapNotNull { (sourceIndex, passes) ->
    val clip = passes.first()
    val windows = passes.filter { it.pictureSlots(frameRate) > 0 }.map { it.readWindow(frameRate) }
    if (clip.source.heldFor != null || windows.size < 2) return@mapNotNull null
    val sounding = passes.filter { it.hasAudio }
    LoopedAsk(
      trackIndex = trackIndex,
      source = clip.source,
      sourceIndex = sourceIndex,
      sound =
        clip.audioTrack?.ordinal?.takeIf { readsAudio && sounding.isNotEmpty() }?.let { ordinal ->
          SoundAsk(ordinal, passes.map { it.hasAudio }, sounding.minOf { it.start }, sounding.maxOf { it.end })
        },
      laysPicture = passes.map { it.pictureSlots(frameRate) > 0 },
      sourceLength = clip.info.duration,
      opening = windows.minOf { it.opens },
      end = windows.maxOf { it.end },
    )
  }

internal fun ResolvedClip.pictureSlots(frameRate: FrameRate): Long =
  outputSlotsOf(span, frameRate).let { if (it.isEmpty()) 0 else it.last - it.first + 1 }
