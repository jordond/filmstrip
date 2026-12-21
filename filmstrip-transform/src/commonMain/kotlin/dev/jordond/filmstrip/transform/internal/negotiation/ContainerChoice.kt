package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.audioCodecOf
import dev.jordond.filmstrip.media.videoCodecOf

/**
 * What one engine writes files in.
 *
 * [writes] holds every container the engine can write, and [copies] the ones its stream copy can write. [limit] names
 * what stops the engine writing a container it otherwise writes with that video codec, audio codec and HDR, or null
 * when nothing does. It answers for an encode and for a copy alike, and the video codec is null for an export with no
 * video.
 *
 * [copyLimit] is [limit] for a stream copy, which also sees the source it would copy, and names what stops the engine
 * copying that source into a container.
 *
 * A codec sits in a container the way [carries] says for every engine, the container an export with none asked writes
 * is [pickCarrying], and an engine's own gap goes in [limit].
 */
@InternalFilmstripApi
public class ContainerSupport(
  public val writes: Set<Container>,
  public val copies: Set<Container>,
  public val copyLimit: (Container, MediaInfo) -> String? = { _, _ -> null },
  public val limit: (Container, VideoCodec?, AudioCodec, Boolean) -> String? = { _, _, _, _ -> null },
) {
  @InternalFilmstripApi
  public companion object {
    /**
     * An engine that writes MP4 and nothing else.
     */
    public val Mp4Only: ContainerSupport = ContainerSupport(setOf(Container.Mp4), setOf(Container.Mp4))
  }
}

/**
 * The containers an export with none asked is written in, most preferred first.
 *
 * MOV is last, it carries a subset of what MP4 does.
 */
@InternalFilmstripApi
public val CONTAINER_ORDER: List<Container> = listOf(Container.Mp4, Container.WebM, Container.Mov)

/**
 * Whether a file of this container can hold [codec] video.
 */
@InternalFilmstripApi
public fun Container.carries(codec: VideoCodec): Boolean =
  when (this) {
    Container.Mp4 -> codec in MP4_VIDEO
    Container.Mov -> codec == VideoCodec.H264 || codec == VideoCodec.Hevc
    Container.WebM -> codec in WEBM_VIDEO
  }

/**
 * Whether a file of this container can hold [codec] audio.
 *
 * Every container holds [AudioCodec.None], since it names no stream.
 */
@InternalFilmstripApi
public fun Container.carries(codec: AudioCodec): Boolean =
  codec == AudioCodec.None ||
    when (this) {
      Container.Mp4 -> codec in MP4_AUDIO
      Container.Mov -> codec == AudioCodec.Aac || codec == AudioCodec.Alac || codec == AudioCodec.Mp3
      Container.WebM -> codec == AudioCodec.Opus || codec == AudioCodec.Vorbis
    }

/**
 * Whether a file of this container can say its video is turned, so a player draws it upright.
 *
 * WebM stores no rotation, so a turned source copied into one would play sideways.
 */
@InternalFilmstripApi
public val Container.storesRotation: Boolean
  get() =
    when (this) {
      Container.Mp4, Container.Mov -> true
      Container.WebM -> false
    }

/**
 * The container an export with none asked writes [video] and [audio] in.
 *
 * It walks [CONTAINER_ORDER] over the containers [ContainerSupport.writes] holds and [ContainerSupport.limit] lets
 * through, and returns the first that carries both. When none does the first that carries [video] wins, so the video
 * decides and the audio is the part left out. When none carries even that, the first container the engine writes is
 * returned.
 *
 * @param support What the engine writes.
 * @param video The video codec written, or null for an export with no video.
 * @param audio The audio codec written.
 * @param hdr Whether the video keeps HDR.
 */
@InternalFilmstripApi
public fun pickCarrying(
  support: ContainerSupport,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
): Container {
  val allowed = CONTAINER_ORDER.filter { it in support.writes && support.limit(it, video, audio, hdr) == null }
  val carriesVideo = { container: Container -> video == null || container.carries(video) }
  return allowed.firstOrNull { carriesVideo(it) && it.carries(audio) }
    ?: allowed.firstOrNull(carriesVideo)
    ?: CONTAINER_ORDER.first { it in support.writes }
}

/**
 * The container a stream copy of [info] writes, or null when no container the engine copies into can take it.
 *
 * The asked container is the only candidate when [spec] names one, and with none asked [CONTAINER_ORDER] is walked.
 * A candidate has to be in [ContainerSupport.copies], carry the copied video and audio codecs, store rotation when the
 * video is turned, and pass [ContainerSupport.limit]. A stream with no codec [videoCodecOf] or [audioCodecOf] names,
 * and a source with no video track, never copy.
 *
 * @param spec What the export is asked for.
 * @param info The source as the copy would write it, carrying only the audio track the copy keeps.
 * @param support What the engine writes.
 * @param hdr Whether the copied video carries an HDR grade.
 */
@InternalFilmstripApi
public fun copyContainer(
  spec: ExportSpec,
  info: MediaInfo,
  support: ContainerSupport,
  hdr: Boolean,
): Container? {
  val video = info.video ?: return null
  val videoCodec = videoCodecOf(video.codec.kind) ?: return null
  val audioCodec =
    info.audio?.let { audioCodecOf(it.codec.kind) ?: return null } ?: AudioCodec.None
  val turned = video.rotationDegrees != 0
  return (spec.container?.let(::listOf) ?: CONTAINER_ORDER).firstOrNull {
    it in support.copies &&
      it.carries(videoCodec) &&
      it.carries(audioCodec) &&
      (!turned || it.storesRotation) &&
      support.limit(it, videoCodec, audioCodec, hdr) == null &&
      support.copyLimit(it, info) == null
  }
}

internal fun containerRefusal(
  spec: ExportSpec,
  support: ContainerSupport,
): FilmstripError? {
  val asked = spec.container ?: return null
  val reason =
    when {
      asked !in support.writes -> "This backend does not write $asked files."
      spec.videoCodec.isNamed && !asked.carries(spec.videoCodec) -> "$asked does not carry ${spec.videoCodec} video."
      spec.audioCodec.isNamed && !asked.carries(spec.audioCodec) -> "$asked does not carry ${spec.audioCodec} audio."
      else -> return null
    }
  return FilmstripError.UnsupportedContainer(asked, reason)
}

internal fun resolveContainer(
  spec: ExportSpec,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
  copyContainer: Container?,
  support: ContainerSupport,
): Phase<Container> {
  if (copyContainer != null) return Phase.Next(copyContainer)
  val asked = spec.container ?: return Phase.Next(pickCarrying(support, video, audio, hdr))
  val limit = support.limit(asked, video, audio, hdr) ?: return Phase.Next(asked)
  return Phase.Refused(FilmstripError.UnsupportedContainer(asked, limit))
}

internal fun carriesAudio(
  spec: ExportSpec,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
  support: ContainerSupport,
): Boolean = (spec.container ?: pickCarrying(support, video, audio, hdr)).carries(audio)

internal fun containerLabel(
  spec: ExportSpec,
  video: VideoCodec?,
  hdr: Boolean,
  support: ContainerSupport,
): String {
  val container = spec.container ?: pickCarrying(support, video, AudioCodec.None, hdr)
  val export = if (video == null) "this audio-only export" else "this ${if (hdr) "HDR " else ""}$video export"
  return "The ${container.fileExtension()} file $export writes"
}

private val VideoCodec.isNamed: Boolean
  get() = this != VideoCodec.Auto && this != VideoCodec.MatchSource

private val AudioCodec.isNamed: Boolean
  get() = this != AudioCodec.Auto

private val MP4_VIDEO = setOf(VideoCodec.H264, VideoCodec.Hevc, VideoCodec.Vp9, VideoCodec.Av1)
private val WEBM_VIDEO = setOf(VideoCodec.Vp8, VideoCodec.Vp9, VideoCodec.Av1)
private val MP4_AUDIO = setOf(AudioCodec.Aac, AudioCodec.Alac, AudioCodec.Opus, AudioCodec.Mp3, AudioCodec.Flac)
