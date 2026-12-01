package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate

/**
 * The 720p H.264 output at 30 fps a preview invocation test lowers for.
 */
internal val PREVIEW_OUTPUT: OutputFormat =
  OutputFormat(
    size = Size(1280, 720),
    videoCodec = VideoCodec.H264,
    audioCodec = AudioCodec.Aac,
    bitrate = resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, Size(1280, 720), FrameRate.of(30)),
    frameRate = FrameRate.of(30),
    audioFormat = AudioFormat(sampleRate = 48_000, channelCount = 2),
    keyFrameSpacing = null,
    audioBitrate = null,
    container = Container.Mp4,
  )

/**
 * A toolchain on ffmpeg 9 with libx264 and no filters probed.
 */
internal val PREVIEW_TOOLCHAIN: Toolchain =
  Toolchain(
    ffmpeg = "ffmpeg",
    ffprobe = "ffprobe",
    version = FfmpegVersion(banner = "ffmpeg version 9.0.1", major = 9, minor = 0),
    filters = emptySet(),
    encoders = setOf("libx264"),
  )
