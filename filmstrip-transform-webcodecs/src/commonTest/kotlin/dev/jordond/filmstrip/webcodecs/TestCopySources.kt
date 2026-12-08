@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.SourceReader
import dev.jordond.filmstrip.webcodecs.internal.interop.ALL_FORMATS
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioSampleSource
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferSource
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferTarget
import dev.jordond.filmstrip.webcodecs.internal.interop.Input
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Output
import dev.jordond.filmstrip.webcodecs.internal.interop.Quality
import dev.jordond.filmstrip.webcodecs.internal.interop.UrlSource
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSource
import dev.jordond.filmstrip.webcodecs.internal.interop.outputFormatOf
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

/**
 * Writes a short clip in [container] with the video in [videoCodec], an optional tone in [audioCodec] and the turn
 * [rotation] stored on the video track, for a test that copies the file untouched.
 */
internal suspend fun makeCopySource(
  container: Container,
  videoCodec: String,
  audioCodec: String? = null,
  rotation: Int = 0,
  fullCodecString: String? = null,
  frames: Int = COPY_SOURCE_FRAMES,
  frameRate: FrameRate = FrameRate.of(30),
): ByteArray {
  val target = BufferTarget()
  val output =
    Output(
      JsOptions()
        .put("format", outputFormatOf(container))
        .put("target", target)
        .build(),
    )
  val videoOptions =
    JsOptions()
      .put("codec", videoCodec)
      .put("quality", Quality(JsOptions().put("bitrate", COPY_SOURCE_BITRATE).build()))
      .put("keyFrameInterval", 1.0)
  fullCodecString?.let { videoOptions.put("fullCodecString", it) }
  val videoSource = VideoSampleSource(videoOptions.build())
  val trackOptions = JsOptions().put("frameRate", frameRate.toDouble())
  if (rotation != 0) trackOptions.put("rotation", rotation)
  output.addVideoTrack(videoSource, trackOptions.build())
  val audioSource =
    audioCodec?.let {
      AudioSampleSource(
        JsOptions()
          .put("codec", it)
          .put("quality", Quality(JsOptions().put("bitrate", COPY_SOURCE_AUDIO_BITRATE).build()))
          .build(),
      ).also { source -> output.addAudioTrack(source, JsOptions().build()) }
    }
  output.start().await()

  val pixels =
    ByteArray(COPY_SOURCE_SIZE * COPY_SOURCE_SIZE * RGBA_CHANNELS) { index ->
      if (index % RGBA_CHANNELS == ALPHA_CHANNEL) OPAQUE else COPY_SOURCE_GREY
    }
  for (index in 0 until frames) {
    val sample =
      VideoSample(
        pixels.toUint8Array(),
        JsOptions()
          .put("format", "RGBA")
          .put("codedWidth", COPY_SOURCE_SIZE)
          .put("codedHeight", COPY_SOURCE_SIZE)
          .put("timestamp", index.toDouble() / frameRate.toDouble())
          .put("duration", 1.0 / frameRate.toDouble())
          .build(),
      )
    try {
      videoSource.add(sample).await()
    } finally {
      sample.close()
    }
  }
  audioSource?.let { source ->
    val audioFrames = (frames.toDouble() / frameRate.toDouble() * COPY_SOURCE_SAMPLE_RATE).toInt()
    val tone = toneSample(audioFrames, COPY_SOURCE_SAMPLE_RATE) { COPY_SOURCE_TONE_HZ }
    try {
      source.add(tone).await()
    } finally {
      tone.close()
    }
  }

  output.finalize().await()
  return (target.buffer ?: error("the fixture muxer produced no buffer")).toByteArray()
}

/**
 * The MIME type mediabunny sniffs [source]'s container as, such as `video/mp4`, `video/quicktime` or `video/webm`.
 */
internal suspend fun containerMimeOf(source: MediaSource): String {
  val backing: JsAny =
    when (source) {
      is MediaSource.Uri -> UrlSource(source.uri)
      is MediaSource.Bytes -> BufferSource(source.unsafeBytes().toUint8Array())
      else -> error("a test sniffs a container from a uri or bytes, not $source")
    }
  val input = Input(JsOptions().put("source", backing).put("formats", ALL_FORMATS).build())
  try {
    return input.getFormat().await().mimeType
  } finally {
    input.dispose()
  }
}

/**
 * The turn in degrees the container of [source] stores on its video track.
 */
internal suspend fun storedRotationOf(source: MediaSource): Int {
  val reader = SourceReader.of(source) ?: error("the decoder could not open $source")
  try {
    return reader.videoInfo()?.rotationDegrees ?: error("the source has no video track")
  } finally {
    reader.close()
  }
}

private const val COPY_SOURCE_FRAMES = 30
private const val COPY_SOURCE_SIZE = 64
private const val COPY_SOURCE_BITRATE = 1_000_000
private const val COPY_SOURCE_AUDIO_BITRATE = 64_000
private const val COPY_SOURCE_SAMPLE_RATE = 48_000
private const val COPY_SOURCE_TONE_HZ = 440.0
private const val COPY_SOURCE_GREY: Byte = 120
private const val RGBA_CHANNELS = 4
private const val ALPHA_CHANNEL = 3
private const val OPAQUE: Byte = -1
