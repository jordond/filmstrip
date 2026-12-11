package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.DeviceCapabilities
import dev.jordond.filmstrip.capability.VideoEncoderCapability
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegPlanner
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SD_COLOR_FILTER
import dev.jordond.filmstrip.ffmpeg.internal.lowering.TONE_MAP_FILTERS
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoders
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.LOOPBACK_PROTOCOLS
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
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
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

abstract class PlannerCase {
  internal val landscape = MediaSource.ofPath("/clips/landscape.mp4")
  internal val portrait = MediaSource.ofPath("/clips/portrait.mp4")
  internal val music = MediaSource.ofPath("/clips/music.m4a")

  internal val graded = MediaSource.ofPath("/clips/graded.mov")

  internal val infos =
    mapOf(
      landscape to info(Size(1920, 1080), 4_000.milliseconds),
      portrait to info(Size(1080, 1920), 3_000.milliseconds),
      graded to info(Size(1920, 1080), 4_000.milliseconds, hdr = HdrTransfer.Pq),
      music to
        MediaInfo(
          10_000.milliseconds,
          null,
          listOf(
            AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 44_100, 2, null, language = null, isDefault = true),
          ),
          true,
        ),
    )

  internal fun planner(toolchain: Toolchain = toolchain()) = FfmpegPlanner(toolchain, listOf(BuiltInEffectResolver()))

  internal fun device(
    codecs: List<VideoCodec> = listOf(VideoCodec.H264),
    supportsHdrEncoding: Boolean = false,
  ) = DeviceCapabilities(
    video =
      codecs.map { codec ->
        VideoEncoderCapability(
          codec = codec,
          encoderName = codec.ffmpegEncoders().first().name,
          maxSize = Size(7680, 4320),
          minSize = Size(2, 2),
          maxFrameRate = null,
          maxBitrate = null,
          isHardwareAccelerated = false,
          sizeAlignment = 2,
        )
      },
    audio = listOf(AudioEncoderCapability(AudioCodec.Aac, listOf(44_100, 48_000), 8)),
    supportsHdrEncoding = supportsHdrEncoding,
    concurrentSessionBudget = null,
  )

  internal fun capablePlan(
    composition: Composition,
    spec: ExportSpec,
  ) = when (val verdict = planner().lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).verdict) {
    is Verdict.Capable -> verdict.plan
    is Verdict.Degraded -> verdict.plan
    is Verdict.Incapable -> error("Expected a plan, got ${verdict.reasons.map { it.message }}")
  }

  internal fun capableGraph(
    composition: Composition,
    spec: ExportSpec,
    toolchain: Toolchain = toolchain(),
  ): String =
    planner(toolchain).lower(composition, Ask(spec, device(), infos, undecodable = emptyMap())).graph!!.filterGraph

  internal fun toolchain(filters: Set<String> = CATALOGUE_FILTERS) =
    Toolchain(
      ffmpeg = "ffmpeg",
      ffprobe = "ffprobe",
      version = FfmpegVersion("ffmpeg version 9.0.1", 9, 0),
      filters = filters,
      encoders = setOf("libx264", "libx265", "aac"),
      inputProtocols = LOOPBACK_PROTOCOLS,
    )

  internal fun info(
    size: Size,
    duration: Duration,
    hdr: HdrTransfer? = null,
    codec: String = "avc1",
  ) = MediaInfo(
    duration = duration,
    video =
      VideoTrackInfo(
        codedSize = size,
        displaySize = size,
        rotationDegrees = 0,
        pixelAspectRatio = 1f,
        frameRate = FrameRate.of(30),
        codec = trackCodecOf(codec),
        bitDepth = if (hdr == null) 8 else 10,
        colorSpace = if (hdr == null) ColorSpace.Bt709 else ColorSpace.Bt2020,
        hdrTransfer = hdr,
        bitrate = null,
        hasAlpha = false,
      ),
    audioTracks =
      listOf(
        AudioTrackInfo(AudioTrackId(1), trackCodecOf("mp4a"), 48_000, 2, null, language = null, isDefault = true),
      ),
    isExportable = true,
  )

  internal companion object {
    val BLUR_FILTERS = setOf("pad", "fillborders", "convolution", "transpose")
    val TONE_MAPPING = CATALOGUE_FILTERS + TONE_MAP_FILTERS
    val SD_FILTERS = setOf("overlay", "concat", "amix", "pad", SD_COLOR_FILTER, "crop", "setparams")
  }
}
