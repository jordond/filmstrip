@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.diagnostics.CodecRole
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.media.URL
import dev.jordond.filmstrip.media.downloadBlob
import dev.jordond.filmstrip.webcodecs.internal.failure.CodecSite
import dev.jordond.filmstrip.webcodecs.internal.failure.running
import dev.jordond.filmstrip.webcodecs.internal.interop.ArrayBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBuffer
import dev.jordond.filmstrip.webcodecs.internal.interop.AudioBufferSource
import dev.jordond.filmstrip.webcodecs.internal.interop.Blob
import dev.jordond.filmstrip.webcodecs.internal.interop.BufferTarget
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.MovOutputFormat
import dev.jordond.filmstrip.webcodecs.internal.interop.Mp4OutputFormat
import dev.jordond.filmstrip.webcodecs.internal.interop.Output
import dev.jordond.filmstrip.webcodecs.internal.interop.Quality
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSampleSource
import dev.jordond.filmstrip.webcodecs.internal.interop.WebMOutputFormat
import dev.jordond.filmstrip.webcodecs.internal.interop.await
import dev.jordond.filmstrip.webcodecs.internal.interop.jsArrayOf
import dev.jordond.filmstrip.webcodecs.internal.interop.muxAudioCodecKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal class BrowserEncoder private constructor(
  private val output: Output,
  private val videoSource: VideoSampleSource?,
  private val audioSource: AudioBufferSource?,
  private val target: BufferTarget,
  private val mimeType: String,
  private val keyFrameSpacing: Int,
  private val videoSite: CodecSite?,
  private val audioSite: CodecSite?,
) {
  private var added = 0L

  suspend fun add(frame: VideoSample) {
    val source = checkNotNull(videoSource) { NO_VIDEO_TRACK }
    val keyFrame = added % keyFrameSpacing == 0L
    added++
    videoSite.running { source.add(frame, JsOptions().put("keyFrame", keyFrame).build()).await() }
  }

  suspend fun addAudio(buffer: AudioBuffer) {
    audioSite.running { audioSource?.add(buffer)?.await() }
  }

  suspend fun finish(): EncodedFile {
    val flushing = listOfNotNull(videoSite, audioSite).singleOrNull() ?: CodecSite(CodecRole.Encoder, null)
    flushing.running { output.finalize().await() }
    val buffer = target.buffer ?: throw BrowserExportFailure(NO_BUFFER)
    return EncodedFile(buffer, mimeType)
  }

  fun cancel() {
    runCatching { output.cancel() }
  }

  companion object {
    suspend fun open(render: BrowserRender): BrowserEncoder {
      val video = render.videoEncoding
      val container = render.container

      val target = BufferTarget()
      val format: JsAny =
        when (container) {
          Container.Mp4 -> Mp4OutputFormat()
          Container.WebM -> WebMOutputFormat()
          Container.Mov -> MovOutputFormat()
        }
      val output =
        Output(
          JsOptions()
            .put("format", format)
            .put("target", target)
            .build(),
        )

      val videoSource =
        if (video != null) {
          val source =
            VideoSampleSource(
              JsOptions()
                .put("codec", video.muxCodec)
                .put("fullCodecString", video.encoderCodec)
                .put("quality", Quality(JsOptions().put("bitrate", render.bitrate).build()))
                .put("hardwareAcceleration", "no-preference")
                .build(),
            )
          output.addVideoTrack(source, JsOptions().put("frameRate", render.frameRate.toDouble()).build())
          source
        } else {
          null
        }

      val audioSource =
        render.audioFormat?.let {
          val bitrate =
            checkNotNull(render.audioBitrate) { "The planner settles a bitrate on every encoded audio track." }
          val source =
            AudioBufferSource(
              JsOptions()
                .put("codec", muxAudioCodecKey(render.audioCodec))
                .put("quality", Quality(JsOptions().put("bitrate", bitrate).build()))
                .build(),
            )
          output.addAudioTrack(source, JsOptions().build())
          source
        }

      output.start().await()
      val mimeType = if (video != null) "video/$container" else "audio/$container"
      return BrowserEncoder(
        output = output,
        videoSource = videoSource,
        audioSource = audioSource,
        target = target,
        mimeType = mimeType,
        keyFrameSpacing = render.keyFrameSpacing,
        videoSite = video?.let { CodecSite(CodecRole.Encoder, it.encoderCodec) },
        audioSite = audioSource?.let { CodecSite(CodecRole.Encoder, muxAudioCodecKey(render.audioCodec)) },
      )
    }

    private const val NO_BUFFER = "The muxer finalized without producing a buffer."
    private const val NO_VIDEO_TRACK = "This output writes no video track, so it takes no frames."
  }
}

internal class VideoEncoding(
  val encoderCodec: String,
  val muxCodec: String,
)

internal class EncodedFile(
  private val buffer: ArrayBuffer,
  private val mimeType: String,
) {
  val byteLength: Int get() = buffer.byteLength

  fun reader(): SourceReader = SourceReader.ofBuffer(buffer)

  fun objectUrl(): String = URL.createObjectURL(blob())

  fun download(filename: String): Unit = downloadBlob(blob(), filename)

  private fun blob(): Blob = Blob(jsArrayOf(buffer), JsOptions().put("type", mimeType).build())
}
