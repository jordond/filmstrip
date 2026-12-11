package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.avfoundation.avFoundationExportEngine
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.time.toCMTime
import dev.jordond.filmstrip.avfoundation.internal.time.toDuration
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.markStep
import dev.jordond.filmstrip.style.TextStyle
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderVideoCompositionOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoComposition
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferGetPresentationTimeStamp
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.create
import platform.posix.memcpy
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal fun appleFixtureClip(): String = appleFixture(CLIP_NAME)

internal fun appleFixture(name: String): String {
  val directory =
    NSProcessInfo.processInfo.environment[FIXTURES] as? String
      ?: fail("$FIXTURES was not set. The Apple test tasks are what provide it.")
  val path = "$directory/$name"
  if (!NSFileManager.defaultManager.fileExistsAtPath(path)) fail("The fixture $path was not downloaded.")
  return path
}

internal fun appleFixtureComposition(effects: List<EffectSpec> = emptyList()): Composition =
  Composition(
    tracks =
      listOf(
        Track(listOf(Clip(MediaSource.ofPath(appleFixtureClip()), TimeRange.of(Duration.ZERO, CLIP_LENGTH)))),
      ),
    effects = effects,
  )

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun appleFixtureBytesComposition(): Composition {
  val path = appleFixtureClip()
  val data = NSData.create(contentsOfFile = path) ?: fail("Nothing to read at $path.")
  val source = data.bytes ?: fail("$path is empty.")
  val bytes = ByteArray(data.length.toInt())
  bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), source, data.length) }
  return Composition(
    tracks = listOf(Track(listOf(Clip(MediaSource.ofBytes(bytes), TimeRange.of(Duration.ZERO, CLIP_LENGTH))))),
  )
}

@OptIn(ExperimentalForeignApi::class)
internal suspend fun appleExportFrame(
  composition: Composition,
  position: Duration,
  components: ComponentRegistry = CONTRACT_COMPONENTS,
): TestFrame {
  val resolved = appleExportLowering(composition, components = components)
  val av = resolved.toAvComposition()
  return av.composition.readFrame(av.videoComposition, resolved.duration, position)
}

internal suspend fun appleExportLowering(
  composition: Composition,
  spec: ExportSpec = ExportSpec(),
  components: ComponentRegistry = CONTRACT_COMPONENTS,
): ResolvedComposition {
  val engine = avFoundationExportEngine(components)
  markStep("the export to resolve the fixture")
  return when (val result = engine.resolve(composition, spec)) {
    is ResolveResult.Refused -> fail("the export refused the fixture: ${result.error.message}")
    is ResolveResult.Resolved -> result.composition
  }
}

@OptIn(ExperimentalForeignApi::class)
internal suspend fun AVAsset.readFrame(
  composition: AVVideoComposition?,
  duration: Duration,
  position: Duration,
): TestFrame {
  markStep("the export reader to reach $position")
  val tracks = tracksWithMediaType(AVMediaTypeVideo).filterIsInstance<AVAssetTrack>()
  val output =
    AVAssetReaderVideoCompositionOutput(
      videoTracks = tracks,
      videoSettings = mapOf(PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt()),
    ).apply { videoComposition = composition }

  val reader = AVAssetReader.assetReaderWithAsset(this, error = null) ?: fail("no reader for the fixture")
  reader.timeRange = CMTimeRangeMake(Duration.ZERO.toCMTime(), duration.toCMTime())
  reader.addOutput(output)
  if (!reader.startReading()) fail("the export reader refused to start: ${reader.error?.localizedDescription}")

  try {
    while (true) {
      val buffer = output.copyNextSampleBuffer() ?: fail("the export ran out of frames before $position")
      try {
        val at = CMSampleBufferGetPresentationTimeStamp(buffer).toDuration()
        val image = CMSampleBufferGetImageBuffer(buffer)
        if (image != null && at >= position - HALF_FRAME) return image.toTestFrame()
      } finally {
        CFRelease(buffer)
      }
    }
  } finally {
    reader.cancelReading()
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun CVPixelBufferRef.toTestFrame(): TestFrame {
  CVPixelBufferLockBaseAddress(this, READ_ONLY)
  try {
    val width = CVPixelBufferGetWidth(this).toInt()
    val height = CVPixelBufferGetHeight(this).toInt()
    val stride = CVPixelBufferGetBytesPerRow(this).toInt()
    val base = CVPixelBufferGetBaseAddress(this)?.reinterpret<ByteVar>() ?: fail("the frame had no pixels")

    val pixels = ByteArray(width * height * CHANNELS)
    for (row in 0 until height) {
      val source = row * stride
      val target = row * width * CHANNELS
      for (column in 0 until width) {
        val from = source + column * CHANNELS
        val to = target + column * CHANNELS
        pixels[to] = base[from + 2]
        pixels[to + 1] = base[from + 1]
        pixels[to + 2] = base[from]
        pixels[to + 3] = base[from + 3]
      }
    }
    return TestFrame(pixels, Size(width, height))
  } finally {
    CVPixelBufferUnlockBaseAddress(this, READ_ONLY)
  }
}

private const val FIXTURES = "FILMSTRIP_FIXTURES"
private const val CLIP_NAME = "apple_export_a.mp4"
private const val CHANNELS = 4
private const val READ_ONLY = 1uL

internal const val PIXEL_FORMAT_KEY = "PixelFormatType"

internal val CLIP_LENGTH: Duration = 1500.milliseconds

internal val FIXTURE_FRAME: Size = Size(640, 360)

internal const val CAP_FRACTION: Float = 0.6f

internal val CAP_HEIGHT: Int = (FIXTURE_FRAME.height * CAP_FRACTION).roundToInt()

internal const val CAPTION: String = "The quick brown fox jumps over the lazy dog while everyone watches"

internal val CAPTION_STYLE: TextStyle =
  TextStyle(fontSize = 0.06f, backgroundColor = ArgbColor(0xFFFF00FF), maxWidth = 0.5f)

internal fun TestFrame.scaledTo(target: Size): TestFrame {
  if (target == size) return this

  val out = ByteArray(target.width * target.height * CHANNELS)
  val xScale = size.width.toDouble() / target.width
  val yScale = size.height.toDouble() / target.height

  for (targetY in 0 until target.height) {
    val top = targetY * yScale
    val bottom = (targetY + 1) * yScale
    for (targetX in 0 until target.width) {
      val left = targetX * xScale
      val right = (targetX + 1) * xScale
      val totals = DoubleArray(CHANNELS)
      var covered = 0.0

      for (sourceY in floor(top).toInt() until minOf(ceil(bottom).toInt(), size.height)) {
        val heightWeight = minOf(bottom, (sourceY + 1).toDouble()) - maxOf(top, sourceY.toDouble())
        for (sourceX in floor(left).toInt() until minOf(ceil(right).toInt(), size.width)) {
          val weight = heightWeight * (minOf(right, (sourceX + 1).toDouble()) - maxOf(left, sourceX.toDouble()))
          val source = (sourceY * size.width + sourceX) * CHANNELS
          for (channel in 0 until CHANNELS) {
            totals[channel] += weight * (pixels[source + channel].toInt() and BYTE_MASK)
          }
          covered += weight
        }
      }

      val base = (targetY * target.width + targetX) * CHANNELS
      for (channel in 0 until CHANNELS) {
        out[base + channel] = (totals[channel] / covered).roundToInt().coerceIn(0, BYTE_MASK).toByte()
      }
    }
  }

  return TestFrame(out, target)
}

private const val BYTE_MASK = 0xFF

internal val PROBE_POSITIONS: List<Duration> = listOf(300.milliseconds, 900.milliseconds)

internal const val FIXTURE_FRAME_RATE: Int = 30

internal val FIXTURE_FRAME_STEP: Duration = 1.seconds / FIXTURE_FRAME_RATE

internal val FIXTURE_SYNC_INTERVAL: Duration = 1.seconds

internal val MID_GOP_POSITION: Duration = 700.milliseconds

private val HALF_FRAME: Duration = 1.seconds / 60

internal val CONTRACT_COMPONENTS: ComponentRegistry =
  ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
