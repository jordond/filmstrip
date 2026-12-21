package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderVideoCompositionOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAsynchronousCIImageFilteringRequest
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMutableComposition
import platform.AVFoundation.AVMutableVideoComposition
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.addMutableTrackWithMediaType
import platform.AVFoundation.duration
import platform.AVFoundation.insertTimeRange
import platform.AVFoundation.tracksWithMediaType
import platform.AVFoundation.videoComposition
import platform.AVFoundation.videoCompositionWithAsset
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGSize
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.NSURL
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class)
public class AvFilterProbe {
  public class Observation(
    public val compositionTimeSeconds: Double,
    public val sourceWidth: Double,
    public val sourceHeight: Double,
    public val renderWidth: Double,
    public val renderHeight: Double,
  ) {
    override fun toString(): String =
      "t=${compositionTimeSeconds.format()} source=${sourceWidth.format()}x${sourceHeight.format()} " +
        "render=${renderWidth.format()}x${renderHeight.format()}"
  }

  public class ProbeFailure(
    public val reason: String,
  )

  public class ProbeResult(
    public val observations: List<Observation>,
    public val failure: ProbeFailure?,
  )

  private val observations = mutableListOf<Observation>()

  public fun run(
    first: String,
    second: String,
    frames: Int,
  ): ProbeResult {
    observations.clear()

    val composition = AVMutableComposition()
    val track =
      composition.addMutableTrackWithMediaType(AVMediaTypeVideo, PREFERRED_TRACK_ID)
        ?: return failed("the composition refused a video track")

    var cursor = CMTimeMake(0, TIMESCALE)
    listOf(first, second).forEach { path ->
      val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
      val source =
        (asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack)
          ?: return failed("no video track in $path")
      val inserted =
        track.insertTimeRange(
          timeRange = CMTimeRangeMake(CMTimeMake(0, TIMESCALE), asset.duration),
          ofTrack = source,
          atTime = cursor,
          error = null,
        )
      if (!inserted) return failed("could not insert $path")
      cursor = composition.duration
    }

    val videoComposition =
      AVMutableVideoComposition.videoCompositionWithAsset(composition) { request ->
        val filtering = request ?: return@videoCompositionWithAsset
        val source = filtering.sourceFrame()
        observations +=
          Observation(
            compositionTimeSeconds = CMTimeGetSeconds(filtering.compositionTime),
            sourceWidth = source.extent.width(),
            sourceHeight = source.extent.height(),
            renderWidth = filtering.renderSize.width(),
            renderHeight = filtering.renderSize.height(),
          )
        filtering.finishWithFrame(source)
      }

    val reader = AVAssetReader(asset = composition, error = null)
    val output =
      AVAssetReaderVideoCompositionOutput(
        videoTracks = composition.tracksWithMediaType(AVMediaTypeVideo),
        videoSettings = mapOf<Any?, Any?>(PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt()),
      )
    output.videoComposition = videoComposition
    if (!reader.canAddOutput(output)) return failed("the reader refused the composition output")
    reader.addOutput(output)
    if (!reader.startReading()) return failed("startReading failed: ${reader.error?.localizedDescription}")

    var pulled = 0
    while (pulled < frames) {
      val buffer = output.copyNextSampleBuffer() ?: break
      platform.CoreFoundation.CFRelease(buffer)
      pulled++
    }
    reader.cancelReading()

    return ProbeResult(observations.toList(), null)
  }

  private fun failed(reason: String) = ProbeResult(observations.toList(), ProbeFailure(reason))

  private companion object {
    const val PREFERRED_TRACK_ID = 0
    const val TIMESCALE = 600
    const val PIXEL_FORMAT_KEY = "PixelFormatType"
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CGRect>.width(): Double = useContents { size.width }

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CGRect>.height(): Double = useContents { size.height }

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CGSize>.width(): Double = useContents { width }

@OptIn(ExperimentalForeignApi::class)
private fun CValue<CGSize>.height(): Double = useContents { height }

private fun Double.format(): String = ((this * 10).toLong() / 10.0).toString()
