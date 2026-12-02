package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.fileExtension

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
  @InternalFilmstripApi
  public companion object {
    /**
     * An engine that writes MP4 and nothing else.
     */
    public val Mp4Only: ContainerSupport =
      ContainerSupport(setOf(Container.Mp4), setOf(Container.Mp4), { _, _, _ -> Container.Mp4 })
  }
}

internal fun Container.carries(codec: VideoCodec): Boolean =
  when (this) {
    Container.Mp4 -> codec in MP4_VIDEO
    Container.Mov -> codec == VideoCodec.H264 || codec == VideoCodec.Hevc
    Container.WebM -> codec in WEBM_VIDEO
  }

internal fun Container.carries(codec: AudioCodec): Boolean =
  codec == AudioCodec.None ||
    when (this) {
      Container.Mp4 -> codec in MP4_AUDIO
      Container.Mov -> codec == AudioCodec.Aac || codec == AudioCodec.Alac || codec == AudioCodec.Mp3
      Container.WebM -> codec == AudioCodec.Opus || codec == AudioCodec.Vorbis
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
  copied: Boolean,
  support: ContainerSupport,
): Phase<Container> {
  val asked = spec.container ?: return Phase.Next(if (copied) Container.Mp4 else support.pick(video, audio, hdr))
  val limit = support.limit(asked, video, hdr) ?: return Phase.Next(asked)
  return Phase.Refused(FilmstripError.UnsupportedContainer(asked, limit))
}

internal fun carriesAudio(
  spec: ExportSpec,
  video: VideoCodec?,
  audio: AudioCodec,
  hdr: Boolean,
  support: ContainerSupport,
): Boolean = (spec.container ?: support.pick(video, audio, hdr)).carries(audio)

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
