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
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How far past a source's length a pass's stride reaches.
 *
 * A file can hold pictures a little past the length it reports, and one that crossed into the next pass's window
 * would be shown there, so every stride leaves this much clear. An entry with an outpoint stops short of it whatever
 * the file holds. One without reads to the file's end, so a file whose picture runs further than this past its
 * reported length, in a pass no outpoint was proven for, shows those pictures in the next pass.
 */
internal val STRIDE_GUARD: Duration = 1.seconds

/**
 * Where on the list's clock one pass sits, and how its frames get back to source time.
 *
 * @property start The list time the pass's window opens at.
 * @property end The list time the pass's window closes at.
 * @property shift What comes off a frame's list time to give its source time.
 * @property pictureEnd The source time the file's picture ends at when it ends short of the pass, or null.
 * @property stream Whether the window is cut from a picture or a sound.
 */
internal class PassWindow(
  val start: Duration,
  val end: Duration,
  val shift: Duration,
  val pictureEnd: Duration? = null,
  val stream: PassStream = PassStream.Picture,
) {
  /**
   * The filters that cut one pass out of the list and stamp its frames with their source time.
   *
   * The shift is rounded onto the pad's time base, so a source whose list clock opens off a whole tick lands every
   * pass on the same ticks.
   *
   * A pass ends on the list when the next entry's first frame arrives, and `setpts` moves that end the way it moves a
   * frame. A picture that stops short of the pass has its end held to [pictureEnd], which is where the file itself
   * ends it and what a filter holding its last frame counts up to. A sound is cut the same way with the audio filters.
   */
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

/**
 * A looping clip's picture or sound laid end to end on one concat list, one entry for every pass that reads it.
 *
 * @property stride How far each entry moves the list's clock on, a whole number of seconds.
 * @property origin The source time of an entry's first list tick.
 * @property entries The list's entries in pass order.
 * @property pictureEnd The source time the file's picture ends at when it ends short of a pass, or null.
 * @property stream Whether the list is read for the clip's picture or its sound.
 */
internal class LoopedRead(
  val stride: Duration,
  val origin: Duration,
  val entries: List<ConcatEntry>,
  val pictureEnd: Duration?,
  private val entryOfPass: List<Int?>,
  val stream: PassStream = PassStream.Picture,
) {
  /**
   * The window pass [pass] of the clip reads, or null for a pass that reads nothing of [stream] and has no entry.
   */
  fun passWindow(pass: Int): PassWindow? =
    entryOfPass.getOrNull(pass)?.let { entry ->
      PassWindow(stride * entry, stride * (entry + 1), stride * entry - origin, pictureEnd, stream)
    }

  fun listText(): String = concatListText(entries)
}

/**
 * The whole seconds of source at or below [opening], which is how far into the source a pass's entry seeks.
 */
internal fun relInOf(opening: Duration): Duration = opening.inWholeSeconds.coerceAtLeast(0).seconds

/**
 * The stride of a list whose entries count from [origin] over a source [sourceLength] long.
 *
 * It covers the last list tick an entry can reach and [STRIDE_GUARD] past it, rounded up to a whole second so the
 * shift of every pass is a whole number of ticks on any time base.
 */
internal fun passStrideOf(
  sourceLength: Duration,
  origin: Duration,
): Duration {
  val reach = sourceLength - origin.coerceAtMost(Duration.ZERO) + STRIDE_GUARD
  val whole = reach.inWholeSeconds.seconds
  return if (whole < reach) whole + 1.seconds else whole
}

/**
 * Lays the passes of a looping clip read from [path] onto one list.
 *
 * Every entry takes the one [read] proven for the clip's full pass. A pass the run cuts short reads the same entry
 * and its own trim drops what it does not show.
 *
 * @param path The file, as [listablePath] names it.
 * @param reads Whether each pass of the clip, in order, reads [stream].
 * @param sourceLength How long the source runs.
 */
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

/**
 * How far into the source a looping clip's sound entry seeks for a pass opening at [opening], or null when it opens at
 * the file's start.
 *
 * A seek lands a sound on the timestamp of the packet it reaches, and a clock that ticks less than once a sample names
 * that packet's first sample only roughly, so such a sound is read from the file's start, where its first sample is
 * exact.
 */
internal fun soundRelInOf(
  audio: AudioStart,
  opening: Duration,
): Duration? = relInOf(opening).takeIf { audio.countsEverySample }

/**
 * What a looping clip asks of its source before its picture can be laid on a list.
 *
 * @property source The source every pass reads.
 * @property sourceIndex The clip's [ResolvedClip.sourceIndex] on the primary track.
 * @property sound What the clip's passes read of its sound, or null when the graph reads none of it.
 * @property laysPicture Whether each pass of the clip, in order, lays a picture.
 * @property sourceLength How long the source runs.
 * @property opening The earliest source time any pass keeps a picture from.
 * @property end The source time no pass keeps a picture at or past.
 */
internal class LoopedAsk(
  val source: MediaSource,
  val sourceIndex: Int,
  val sound: SoundAsk?,
  val laysPicture: List<Boolean>,
  val sourceLength: Duration,
  val opening: Duration,
  val end: Duration,
) {
  /**
   * The audio stream the clip's sound is read from, or null when the graph reads none of it.
   */
  val audioOrdinal: Int? get() = sound?.ordinal
}

/**
 * What a looping clip's passes read of its sound.
 *
 * @property ordinal The audio stream the sound is read from, counted from zero.
 * @property readsSound Whether each pass of the clip, in order, reads sound from the file.
 * @property opening The earliest source time any pass keeps a sample from.
 * @property end The source time no pass keeps a sample at or past.
 */
internal class SoundAsk(
  val ordinal: Int,
  val readsSound: List<Boolean>,
  val opening: Duration,
  val end: Duration,
)

/**
 * A looping clip's picture and sound as the graph reads them.
 *
 * @property read The list its passes' pictures are laid on.
 * @property sound The list its passes' sound is laid on, or null when the graph reads none of it.
 */
internal class LoopedSource(
  val read: LoopedRead,
  val sound: LoopedRead? = null,
)

/**
 * The clips of this plan whose picture is read off a list, one ask for each.
 *
 * Only the primary track lays a picture, and only a file clip with more than one pass laying one is read this way.
 * A clip laid once, a solid, and a plan that copies or writes no picture ask nothing. The window an ask names covers
 * the [readWindow] of every pass that lays a picture.
 */
internal fun ResolvedComposition.loopedAsks(): List<LoopedAsk> {
  val primary = tracks.firstOrNull() ?: return emptyList()
  if (path == ExportPath.Copy || audio == AudioSpec.AudioOnly) return emptyList()
  val frameRate = output.frameRate
  val readsAudio = output.audioFormat != null && primary.content != TrackContent.Video
  return primary.clips.groupBy { it.sourceIndex }.mapNotNull { (sourceIndex, passes) ->
    val clip = passes.first()
    val windows = passes.filter { it.pictureSlots(frameRate) > 0 }.map { it.readWindow(frameRate) }
    if (clip.source is MediaSource.Solid || windows.size < 2) return@mapNotNull null
    val sounding = passes.filter { it.hasAudio }
    LoopedAsk(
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
}

/**
 * How many output slots this clip's span covers at [frameRate], which is how many frames its picture is cut to.
 */
internal fun ResolvedClip.pictureSlots(frameRate: FrameRate): Long =
  outputSlotsOf(span, frameRate).let { if (it.isEmpty()) 0 else it.last - it.first + 1 }
