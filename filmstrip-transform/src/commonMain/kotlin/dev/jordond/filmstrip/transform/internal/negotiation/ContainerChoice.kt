package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.fileExtension
import dev.jordond.filmstrip.internal.unlisted

/**
 * What one engine writes files in.
 *
 * [writes] holds every container the engine can write, and [copies] the ones its stream copy can write. [pick]
 * answers for an export that asks for none, from the video codec it writes or null when it writes no video, the audio
 * codec, and whether the video keeps HDR. [limit] names what stops the engine writing a container it otherwise writes
 * with that video codec and HDR, or null when nothing does.
 *
 * Every engine carries a codec in a container the way [carries] says, and an engine's own gap goes in [limit].
 */
@InternalFilmstripApi
public class ContainerSupport(
  public val writes: Set<Container>,
  public val copies: Set<Container>,
  public val pick: (VideoCodec?, AudioCodec, Boolean) -> Container,
  public val limit: (Container, VideoCodec?, Boolean) -> String? = { _, _, _ -> null },
) {
  public companion object {
    /**
     * An engine that writes MP4 and nothing else.
     */
    public val Mp4Only: ContainerSupport =
      ContainerSupport(setOf(Container.Mp4), setOf(Container.Mp4), { _, _, _ -> Container.Mp4 })
  }
}

/**
 * Whether a file in this container can hold a video track in [codec].
 *
 * MP4 holds H.264, HEVC, VP9 and AV1. MOV holds H.264 and HEVC. WebM holds VP8, VP9 and AV1.
 */
internal fun Container.carries(codec: VideoCodec): Boolean =
  when (this) {
    Container.Mp4 -> codec in MP4_VIDEO
    Container.Mov -> codec == VideoCodec.H264 || codec == VideoCodec.Hevc
    Container.WebM -> codec in WEBM_VIDEO
    is Container.Unlisted -> unlisted()
  }

/**
 * Whether a file in this container can hold an audio track in [codec]. No track at all fits in any of them.
 *
 * MP4 holds AAC, ALAC, Opus, MP3 and FLAC. MOV holds AAC, ALAC and MP3. WebM holds Opus and Vorbis.
 */
internal fun Container.carries(codec: AudioCodec): Boolean =
  codec == AudioCodec.None ||
    when (this) {
      Container.Mp4 -> codec in MP4_AUDIO
      Container.Mov -> codec == AudioCodec.Aac || codec == AudioCodec.Alac || codec == AudioCodec.Mp3
      Container.WebM -> codec == AudioCodec.Opus || codec == AudioCodec.Vorbis
      is Container.Unlisted -> unlisted()
    }

/**
 * Why [spec] is refused before any codec is chosen, or null when its container leaves the export open.
 *
 * A container the engine does not write is refused, as is one that cannot hold a codec the spec names outright.
 * [VideoCodec.MatchSource] names none, since the source's codec is only a first choice.
 */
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

/**
 * The container an export writes, or its refusal.
 *
 * A container the spec asks for is kept unless the engine's own [ContainerSupport.limit] stops it with this video. One
 * left to the engine is its [ContainerSupport.pick], except on a copy, which writes MP4 on every engine.
 *
 * @param video The video codec the export writes, or null when it writes no video.
 * @param audio The audio codec the export writes.
 * @param hdr Whether the video keeps HDR.
 * @param copied Whether the plan copies the source's streams across.
 */
internal fun resolveContainer(
  spec: ExportSpec,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
  copied: Boolean,
  support: ContainerSupport,
): Phase<Container> {
  val asked = spec.container ?: return Phase.Next(if (copied) Container.Mp4 else support.pick(video, audio, hdr))
  val limit = support.limit(asked, video, hdr) ?: return Phase.Next(asked)
  return Phase.Refused(FilmstripError.UnsupportedContainer(asked, limit))
}

/**
 * Whether the file an export writes holds [audio], with the container the spec asks for or else the one the engine
 * picks for that audio.
 */
internal fun carriesAudio(
  spec: ExportSpec,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
  support: ContainerSupport,
): Boolean = (spec.container ?: support.pick(video, audio, hdr)).carries(audio)

/**
 * How the audio messages name the file an encode writes, with the video codec that chose its container.
 */
internal fun containerLabel(
  spec: ExportSpec,
  video: VideoCodec?,
  hdr: Boolean,
  support: ContainerSupport,
): String {
  val container = spec.container ?: support.pick(video, AudioCodec.None, hdr)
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
