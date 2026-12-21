package dev.jordond.filmstrip.media3.internal.bounds

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.heldFor
import dev.jordond.filmstrip.transform.internal.earliestReadTime
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

/**
 * What every clip a composition lays reads off its source: the [FrameBounds] and SD color primaries of the clips on the
 * output frame grid, and the audio access unit each audio clip opens its decode on.
 *
 * Read once per plan by `readClips` and handed to every lowering of that plan, so an export and a preview of it
 * lay the same video items. A clip missing from it, which is every clip in [None], opens on its own start, is not held
 * past the end of what it decodes, and names no SD colour.
 */
@InternalFilmstripApi
public class Media3ClipReads internal constructor(
  private val windows: Map<ClipWindow, FrameBounds>,
  private val sdPrimaries: Map<MediaSource, Int> = emptyMap(),
  private val audioPrerolls: Map<AudioWindow, AudioPreroll> = emptyMap(),
  private val unreadWindows: Int = 0,
) {
  /**
   * Whether every container `readClips` opened for a clip window could be read.
   *
   * False when one could not be opened or read through, such as a recording whose index is not written yet, and
   * its clips are laid from their own start. A container that reads fine but holds no frames to lay a window by
   * still counts as read.
   */
  public val readsEveryWindow: Boolean get() = unreadWindows == 0

  internal operator fun get(clip: ResolvedClip): FrameBounds? = windows[clip.window]

  internal fun audioPrerollOf(clip: ResolvedClip): AudioPreroll? = clip.audioWindow?.let(audioPrerolls::get)

  internal fun sdPrimariesOf(clip: ResolvedClip): Int? =
    sdPrimaries[clip.source].takeIf { clip.info.video?.hdrTransfer == null }

  @InternalFilmstripApi
  public companion object {
    /**
     * Bounds for no clip at all.
     *
     * For a lowering that never reaches a container, which lays each clip from its own start.
     */
    public val None: Media3ClipReads = Media3ClipReads(emptyMap())
  }
}

/**
 * Reads the samples every clip this plan lays on the output frame grid decodes and the SD color primaries it names, off
 * each source's own container.
 *
 * A clip is read once per window, however many passes of a looping track cut the same one, from the earliest any of
 * them reads. A clip whose container cannot be read is left out, and the lowering lays it from its own start. A copy
 * writes the source's own samples, so only the SD color primaries are read for one, which a preview of it draws by. No
 * audio unit is read, since only a lowering that runs each clip's audio speed itself opens on one.
 *
 * @return what every lowering of this plan lays its items by.
 */
@InternalFilmstripApi
public suspend fun ResolvedComposition.readClips(): Media3ClipReads = readClips(ownsAudioSpeed = false)

internal suspend fun ResolvedComposition.readClips(ownsAudioSpeed: Boolean): Media3ClipReads {
  val rate = output.frameRate
  val clips = tracks.flatMap { track -> track.clips.map { track.content to it } }
  if (path == ExportPath.Copy) {
    if (audio == AudioSpec.AudioOnly) return Media3ClipReads.None
    val primaries =
      clips
        .filter { (content, clip) -> content != TrackContent.Audio && clip.info.video != null }
        .map { (_, clip) -> clip.source }
        .sdPrimaries()
    return if (primaries.isEmpty()) Media3ClipReads.None else Media3ClipReads(emptyMap(), primaries)
  }

  val windows =
    if (audio == AudioSpec.AudioOnly) {
      emptyMap()
    } else {
      clips
        .filter { (content, clip) ->
          content != TrackContent.Audio &&
            clip.source.heldFor == null &&
            clip.info.video != null &&
            !outputSlotsOf(clip.span, rate).isEmpty()
        }.map { (_, clip) -> clip }
        .readsFrom(rate)
    }
  val audioWindows =
    if (!ownsAudioSpeed || output.audioCodec == AudioCodec.None) {
      emptyList()
    } else {
      clips
        .filter { (content, _) -> content != TrackContent.Video }
        .mapNotNull { (_, clip) -> clip.audioWindow }
        .distinct()
    }

  if (windows.isEmpty() && audioWindows.isEmpty()) return Media3ClipReads.None
  val reads = windows.map { (window, readFrom) -> window to frameBoundsOf(window.source, readFrom, window.end) }
  return Media3ClipReads(
    reads.mapNotNull { (window, read) -> read?.bounds?.let { window to it } }.toMap(),
    windows.keys.map { it.source }.sdPrimaries(),
    audioWindows
      .mapNotNull { window ->
        audioPrerollStartOf(window.source, window.start, window.audioOrdinal)?.let { window to it }
      }.toMap(),
    reads.count { (_, read) -> read == null },
  )
}

private suspend fun List<MediaSource>.sdPrimaries(): Map<MediaSource, Int> =
  distinct().mapNotNull { source -> sdPrimariesNamedBy(source)?.let { source to it } }.toMap()

internal fun Collection<ResolvedClip>.readsFrom(frameRate: FrameRate): Map<ClipWindow, Duration> =
  groupBy { it.window }.mapValues { (_, clips) -> clips.minOf { it.earliestReadTime(frameRate) } }

private val ResolvedClip.window: ClipWindow get() = ClipWindow(source, start, end)

private val ResolvedClip.audioWindow: AudioWindow? get() = audioTrack?.let { AudioWindow(source, start, it.ordinal) }
