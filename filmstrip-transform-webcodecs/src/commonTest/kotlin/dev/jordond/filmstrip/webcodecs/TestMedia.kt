@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.transform
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.PacketStream
import dev.jordond.filmstrip.webcodecs.internal.SourceReader
import dev.jordond.filmstrip.webcodecs.internal.interop.ArrayBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioSample
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioSampleSource
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferTarget
import dev.jordond.filmstrip.webcodecs.internal.interop.EncodedPacketSink
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.Mp4OutputFormat
import dev.jordond.filmstrip.webcodecs.internal.interop.Output
import dev.jordond.filmstrip.webcodecs.internal.interop.Quality
import dev.jordond.filmstrip.webcodecs.internal.interop.Uint8Array
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSource
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun Rgb.graded(spec: EffectSpec): Rgb {
  val matrix = checkNotNull(colorMatrixOf(spec))
  val graded = matrix.transform(red / MAX_CHANNEL, green / MAX_CHANNEL, blue / MAX_CHANNEL)
  return Rgb(
    (graded[0] * MAX_CHANNEL).roundToInt(),
    (graded[1] * MAX_CHANNEL).roundToInt(),
    (graded[2] * MAX_CHANNEL).roundToInt(),
  )
}

internal class OutputFrame(
  val timestampUs: Double,
  val durationUs: Double,
  val width: Int,
  val height: Int,
  private val rgba: Uint8Array,
) {
  fun at(
    x: Double,
    y: Double,
  ): Rgb {
    val column = (x * width).toInt().coerceIn(0, width - 1)
    val row = (y * height).toInt().coerceIn(0, height - 1)
    val offset = (row * width + column) * RGBA_CHANNELS
    return Rgb(rgba.at(offset), rgba.at(offset + 1), rgba.at(offset + 2))
  }
}

internal suspend fun makeClip(
  width: Int = 64,
  height: Int = 64,
  frames: Int = 12,
  frameRate: FrameRate = FrameRate.of(30),
  keyFrameSeconds: Double = DEFAULT_KEY_FRAME_SECONDS,
  row: (frameIndex: Int, y: Int) -> Rgb,
): ByteArray = makePixelClip(width, height, frames, frameRate, keyFrameSeconds) { index, _, y -> row(index, y) }

internal suspend fun makePixelClip(
  width: Int = 64,
  height: Int = 64,
  frames: Int = 12,
  frameRate: FrameRate = FrameRate.of(30),
  keyFrameSeconds: Double = DEFAULT_KEY_FRAME_SECONDS,
  rotation: Int = 0,
  pixel: (frameIndex: Int, x: Int, y: Int) -> Rgb,
): ByteArray {
  val target = BufferTarget()
  val output =
    Output(
      JsOptions()
        .put("format", Mp4OutputFormat())
        .put("target", target)
        .build(),
    )
  val source =
    VideoSampleSource(
      JsOptions()
        .put("codec", "avc")
        .put("fullCodecString", "avc1.420028")
        .put("quality", Quality(JsOptions().put("bitrate", FIXTURE_BITRATE).build()))
        .put("keyFrameInterval", keyFrameSeconds)
        .build(),
    )
  output.addVideoTrack(source, JsOptions().put("frameRate", frameRate.toDouble()).put("rotation", rotation).build())
  output.start().await()

  val pixels = ByteArray(width * height * RGBA_CHANNELS)
  for (index in 0 until frames) {
    for (y in 0 until height) {
      for (x in 0 until width) {
        val color = pixel(index, x, y)
        val offset = (y * width + x) * RGBA_CHANNELS
        pixels[offset] = color.red.toByte()
        pixels[offset + 1] = color.green.toByte()
        pixels[offset + 2] = color.blue.toByte()
        pixels[offset + 3] = OPAQUE
      }
    }
    val sample =
      VideoSample(
        pixels.toUint8Array(),
        JsOptions()
          .put("format", "RGBA")
          .put("codedWidth", width)
          .put("codedHeight", height)
          .put("timestamp", index.toDouble() / frameRate.toDouble())
          .put("duration", 1.0 / frameRate.toDouble())
          .build(),
      )
    try {
      source.add(sample).await()
    } finally {
      sample.close()
    }
  }

  output.finalize().await()
  return (target.buffer ?: error("the fixture muxer produced no buffer")).toByteArray()
}

internal suspend fun makeClip(
  width: Int = 64,
  height: Int = 64,
  frames: Int = 12,
  frameRate: FrameRate = FrameRate.of(30),
  color: Rgb = Rgb.Grey,
): ByteArray = makeClip(width, height, frames, frameRate) { _, _ -> color }

internal suspend fun makeClipInCodec(
  codec: String,
  width: Int = 64,
  height: Int = 64,
  frames: Int = 12,
  frameRate: FrameRate = FrameRate.of(30),
  color: Rgb = Rgb.Grey,
): ByteArray {
  val target = BufferTarget()
  val output =
    Output(
      JsOptions()
        .put("format", Mp4OutputFormat())
        .put("target", target)
        .build(),
    )
  val source =
    VideoSampleSource(
      JsOptions()
        .put("codec", codec)
        .put("quality", Quality(JsOptions().put("bitrate", FIXTURE_BITRATE).build()))
        .put("keyFrameInterval", 1.0)
        .build(),
    )
  output.addVideoTrack(source, JsOptions().put("frameRate", frameRate.toDouble()).build())
  output.start().await()

  val pixels = ByteArray(width * height * RGBA_CHANNELS)
  for (y in 0 until height) {
    for (x in 0 until width) {
      val offset = (y * width + x) * RGBA_CHANNELS
      pixels[offset] = color.red.toByte()
      pixels[offset + 1] = color.green.toByte()
      pixels[offset + 2] = color.blue.toByte()
      pixels[offset + 3] = OPAQUE
    }
  }
  for (index in 0 until frames) {
    val sample =
      VideoSample(
        pixels.toUint8Array(),
        JsOptions()
          .put("format", "RGBA")
          .put("codedWidth", width)
          .put("codedHeight", height)
          .put("timestamp", index.toDouble() / frameRate.toDouble())
          .put("duration", 1.0 / frameRate.toDouble())
          .build(),
      )
    try {
      source.add(sample).await()
    } finally {
      sample.close()
    }
  }

  output.finalize().await()
  return (target.buffer ?: error("the fixture muxer produced no buffer")).toByteArray()
}

internal suspend fun makeClipWithAudio(
  width: Int = 64,
  height: Int = 64,
  frames: Int = 12,
  frameRate: FrameRate = FrameRate.of(30),
  color: Rgb = Rgb.Grey,
  sampleRate: Int = 48_000,
  keyFrameSeconds: Double = DEFAULT_KEY_FRAME_SECONDS,
  toneHzAt: (seconds: Double) -> Double = { TONE_HZ },
): ByteArray =
  makeClipWithAudioTracks(
    width = width,
    height = height,
    frames = frames,
    frameRate = frameRate,
    color = color,
    sampleRate = sampleRate,
    keyFrameSeconds = keyFrameSeconds,
    tracks = listOf(ToneTrack(toneHzAt)),
  )

internal val CLIP_AUDIO_TRACK: AudioTrackId = AudioTrackId(2)

internal class ToneTrack(
  val toneHzAt: (seconds: Double) -> Double,
  val language: String? = null,
  val isDefault: Boolean? = null,
)

internal suspend fun makeClipWithAudioTracks(
  tracks: List<ToneTrack>,
  width: Int = 64,
  height: Int = 64,
  frames: Int = 12,
  frameRate: FrameRate = FrameRate.of(30),
  color: Rgb = Rgb.Grey,
  sampleRate: Int = 48_000,
  keyFrameSeconds: Double = DEFAULT_KEY_FRAME_SECONDS,
): ByteArray {
  val target = BufferTarget()
  val output =
    Output(
      JsOptions()
        .put("format", Mp4OutputFormat())
        .put("target", target)
        .build(),
    )
  val videoSource =
    VideoSampleSource(
      JsOptions()
        .put("codec", "avc")
        .put("fullCodecString", "avc1.42001F")
        .put("quality", Quality(JsOptions().put("bitrate", FIXTURE_BITRATE).build()))
        .put("keyFrameInterval", keyFrameSeconds)
        .build(),
    )
  output.addVideoTrack(videoSource, JsOptions().put("frameRate", frameRate.toDouble()).build())
  val audioSources =
    tracks.map { track ->
      val source =
        AudioSampleSource(
          JsOptions()
            .put("codec", "opus")
            .put("quality", Quality(JsOptions().put("bitrate", FIXTURE_AUDIO_BITRATE).build()))
            .build(),
        )
      val metadata = JsOptions()
      track.language?.let { metadata.put("languageCode", it) }
      track.isDefault?.let { metadata.put("disposition", JsOptions().put("default", it).build()) }
      output.addAudioTrack(source, metadata.build())
      source
    }
  output.start().await()

  val pixels = ByteArray(width * height * RGBA_CHANNELS)
  for (index in 0 until frames) {
    for (y in 0 until height) {
      for (x in 0 until width) {
        val offset = (y * width + x) * RGBA_CHANNELS
        pixels[offset] = color.red.toByte()
        pixels[offset + 1] = color.green.toByte()
        pixels[offset + 2] = color.blue.toByte()
        pixels[offset + 3] = OPAQUE
      }
    }
    val sample =
      VideoSample(
        pixels.toUint8Array(),
        JsOptions()
          .put("format", "RGBA")
          .put("codedWidth", width)
          .put("codedHeight", height)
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

  val audioFrames = (frames.toDouble() / frameRate.toDouble() * sampleRate).toInt()
  tracks.zip(audioSources).forEach { (track, source) ->
    val audioSample = toneSample(audioFrames, sampleRate, track.toneHzAt)
    try {
      source.add(audioSample).await()
    } finally {
      audioSample.close()
    }
  }

  output.finalize().await()
  return (target.buffer ?: error("the fixture muxer produced no buffer")).toByteArray()
}

internal fun toneSample(
  audioFrames: Int,
  sampleRate: Int,
  toneHzAt: (seconds: Double) -> Double,
): AudioSample {
  val pcm = ByteArray(audioFrames * BYTES_PER_SAMPLE)
  var phase = 0.0
  for (frame in 0 until audioFrames) {
    val value = (sin(phase) * Short.MAX_VALUE * TONE_AMPLITUDE).toInt()
    phase += 2.0 * PI * toneHzAt(frame.toDouble() / sampleRate) / sampleRate
    val offset = frame * BYTES_PER_SAMPLE
    pcm[offset] = (value and BYTE_MASK).toByte()
    pcm[offset + 1] = ((value shr BYTE_BITS) and BYTE_MASK).toByte()
  }
  return AudioSample(
    JsOptions()
      .put("data", pcm.toUint8Array())
      .put("format", "s16")
      .put("numberOfChannels", 1)
      .put("sampleRate", sampleRate)
      .put("timestamp", 0.0)
      .build(),
  )
}

internal suspend fun hasVideoTrack(source: MediaSource): Boolean {
  val reader = SourceReader.of(source) ?: error("the decoder could not open $source")
  try {
    return reader.videoTrack() != null
  } finally {
    reader.close()
  }
}

internal suspend fun readEncodedVideoPackets(source: MediaSource): List<ByteArray> {
  val reader = SourceReader.of(source) ?: error("the decoder could not open $source")
  try {
    val track = reader.videoTrack() ?: error("the source has no video track")
    val stream = PacketStream(EncodedPacketSink(track).packets()) {}
    val packets = mutableListOf<ByteArray>()
    try {
      while (true) {
        val packet = stream.next() ?: break
        packets += ByteArray(packet.data.length) { packet.data.at(it).toByte() }
      }
    } finally {
      stream.close()
    }
    return packets
  } finally {
    reader.close()
  }
}

internal suspend fun decodeFrames(source: MediaSource): List<OutputFrame> {
  val reader = SourceReader.of(source) ?: error("the decoder could not open $source")
  try {
    val stream = reader.frames(0.0, Double.POSITIVE_INFINITY) ?: error("the decoded file has no video track")
    val frames = mutableListOf<OutputFrame>()
    try {
      while (true) {
        val sample = stream.next() ?: break
        try {
          val options = JsOptions().put("format", "RGBA").build()
          val rgba = Uint8Array(sample.allocationSize(options))
          sample.copyTo(rgba, options).await()
          frames +=
            OutputFrame(
              timestampUs = sample.microsecondTimestamp,
              durationUs = sample.microsecondDuration,
              width = sample.codedWidth,
              height = sample.codedHeight,
              rgba = rgba,
            )
        } finally {
          sample.close()
        }
      }
    } finally {
      stream.close()
    }
    return frames
  } finally {
    reader.close()
  }
}

internal fun ArrayBuffer.toByteArray(): ByteArray {
  val view = Uint8Array(this)
  return ByteArray(view.length) { view.at(it).toByte() }
}

private const val RGBA_CHANNELS = 4

private const val DEFAULT_KEY_FRAME_SECONDS = 1.0
private const val OPAQUE = 255.toByte()
private const val FIXTURE_BITRATE = 2_000_000
private const val FIXTURE_AUDIO_BITRATE = 64_000
private const val BYTES_PER_SAMPLE = 2
private const val BYTE_BITS = 8
private const val BYTE_MASK = 0xFF
private const val MAX_CHANNEL = 255f
private const val TONE_HZ = 440.0
private const val TONE_AMPLITUDE = 0.2
