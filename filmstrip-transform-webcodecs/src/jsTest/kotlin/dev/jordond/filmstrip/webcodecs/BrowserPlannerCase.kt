package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.transform.internal.LoweredExport
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import dev.jordond.filmstrip.webcodecs.internal.BrowserPlanner
import dev.jordond.filmstrip.webcodecs.internal.BrowserRender
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * What the browser planner suites share: the capabilities they plan against and the compositions they
 * plan.
 */
abstract class BrowserPlannerCase {
  internal val planner = BrowserPlanner(listOf(BuiltInEffectResolver()))

  internal fun lower(
    composition: Composition,
    spec: ExportSpec = videoSpec(),
    infos: Map<MediaSource, MediaInfo> = composition.clips.map { it.source to info() }.toMap(),
    device: DeviceCapabilities = device(VideoCodec.H264, VideoCodec.Vp9),
    opaque: Set<MediaSource> = emptySet(),
    openings: Map<MediaSource, Duration> = emptyMap(),
  ): LoweredExport<BrowserRender> = planner.lower(composition, Ask(spec, device, infos, openings), opaque = opaque)

  internal fun transcodeSpec(audioCodec: AudioCodec): ExportSpec =
    ExportSpec(heightPx = 720, videoCodec = VideoCodec.H264, audioCodec = audioCodec)

  // One clip of a source that carries audio, running well past a single mix window by default.
  internal fun mixExport(
    spec: ExportSpec = transcodeSpec(AudioCodec.Aac),
    duration: Duration = 30.minutes,
    sampleRate: Int = 48_000,
    channelCount: Int = 2,
  ): LoweredExport<BrowserRender> {
    val clip = Clip(source("a"))
    return planner.lower(
      composition = Composition(tracks = listOf(Track(listOf(clip))), audio = AudioSpec.Keep),
      ask =
        Ask(
          spec = spec,
          device = device(VideoCodec.H264, audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(48_000), 2))),
          infos =
            mapOf(
              clip.source to
                info(
                  duration = duration,
                  audio =
                    AudioTrackInfo(
                      AudioTrackId(1),
                      trackCodecOf("mp4a"),
                      sampleRate,
                      channelCount,
                      null,
                      language = null,
                      isDefault = true,
                    ),
                ),
            ),
        ),
    )
  }

  internal fun audioExport(
    spec: ExportSpec,
    encoders: List<AudioEncoderCapability>,
    audio: AudioSpec = AudioSpec.Keep,
    sampleRate: Int = 48_000,
  ): LoweredExport<BrowserRender> {
    val clip = Clip(source("a"))
    return planner.lower(
      Composition(tracks = listOf(Track(listOf(clip))), audio = audio),
      Ask(
        spec,
        device(VideoCodec.H264, VideoCodec.Vp9, audio = encoders),
        mapOf(
          clip.source to
            info(
              audio =
                AudioTrackInfo(
                  AudioTrackId(1),
                  trackCodecOf("mp4a"),
                  sampleRate,
                  2,
                  null,
                  language = null,
                  isDefault = true,
                ),
            ),
        ),
      ),
    )
  }

  // Column-major on both sides, so a row lands at a stride of four, the layout the uniform takes.
  internal fun compositionOf(
    clips: List<Clip>,
    effects: List<EffectSpec> = emptyList(),
  ): Composition =
    Composition(
      tracks = listOf(Track(clips = clips)),
      effects = effects,
      audio = AudioSpec.Remove,
    )

  internal fun source(name: String): MediaSource = MediaSource.Bytes(name.encodeToByteArray())

  internal fun videoSpec(heightPx: Int? = null): ExportSpec =
    ExportSpec(heightPx = heightPx, videoCodec = VideoCodec.H264, audioCodec = AudioCodec.None)

  internal fun info(
    width: Int = 1920,
    height: Int = 1080,
    rotation: Int = 0,
    duration: Duration = 2000.milliseconds,
    hdr: HdrTransfer? = null,
    codec: String = "avc1",
    audio: AudioTrackInfo? = null,
  ): MediaInfo =
    MediaInfo(
      duration = duration,
      video =
        VideoTrackInfo(
          codedSize = Size(width, height),
          displaySize = Size(width, height),
          rotationDegrees = rotation,
          pixelAspectRatio = 1f,
          frameRate = FrameRate.of(30),
          codec = trackCodecOf(codec),
          bitDepth = if (hdr == null) 8 else 10,
          colorSpace = ColorSpace.Bt709,
          hdrTransfer = hdr,
          bitrate = null,
          hasAlpha = false,
        ),
      audioTracks = listOfNotNull(audio),
      isExportable = true,
    )

  internal fun device(
    vararg codecs: VideoCodec,
    audio: List<AudioEncoderCapability> = emptyList(),
    supportsHdrEncoding: Boolean = false,
  ): DeviceCapabilities =
    DeviceCapabilities(
      video = codecs.map { VideoEncoderCapability(it, null, Size(3840, 2160), Size(2, 2), null, null, false, 2) },
      audio = audio,
      supportsHdrEncoding = supportsHdrEncoding,
      concurrentSessionBudget = null,
    )

  internal companion object {
    // Opens a window up to the shared TRIM_END inside the fabricated source's two seconds, clear of
    // both its ends, so a lowering that dropped one bound cannot land on the same answer by accident.
    val TRIM_START = 700.milliseconds

    // The fabricated sources case 3 of the looping suite is probed with, both longer than the trims
    // taken out of them.
    val LOOP_SOURCE = 3_000.milliseconds
    val UNDER_SOURCE = 12_000.milliseconds
    val REACHES = 600.milliseconds
    val FALLS_SHORT = 200.milliseconds
  }
}
