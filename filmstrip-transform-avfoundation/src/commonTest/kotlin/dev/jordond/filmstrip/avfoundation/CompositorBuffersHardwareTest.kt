package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.internal.composition.AvComposition
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.avfoundation.internal.interop.PIXEL_FORMAT_KEY
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderVideoCompositionOutput
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreVideo.CVPixelBufferGetIOSurface
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.NSFileManager
import platform.IOSurface.IOSurfaceGetID
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalForeignApi::class, ExperimentalFilmstripApi::class)
class CompositorBuffersHardwareTest {
  private val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()

  @Test
  fun `an export draws every frame into a few buffers`() =
    runTest(timeout = 2.minutes) {
      val path = TestScratch.directory + "filmstrip-compositor-buffers.mp4"
      withContext(Dispatchers.Default) {
        writeMovingClip(path, CLIP_FRAMES, WIDTH, HEIGHT) { frame, x, y -> Triple(frame, x % 256, y) }
        val surfaces = surfacesOf(graphOf(MediaSource.ofPath(path)))

        surfaces.size shouldBeGreaterThan CLIP_FRAMES
        withClue("${surfaces.size} frames") { surfaces.distinct().size shouldBeLessThan MOST_BUFFERS }
      }
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

  private suspend fun graphOf(source: MediaSource): AvComposition {
    val edit =
      compositionOf {
        clip(source)
        clip(source) { transitionIn(TransitionKind.Dissolve, 200.milliseconds) }
      }
    return when (val result = avFoundationExportEngine(components).resolve(edit, ExportSpec(heightPx = null))) {
      is ResolveResult.Refused -> error(result.error.message)
      is ResolveResult.Resolved -> result.composition.toAvComposition()
    }
  }

  private fun surfacesOf(graph: AvComposition): List<UInt> {
    val output =
      AVAssetReaderVideoCompositionOutput.assetReaderVideoCompositionOutputWithVideoTracks(
        graph.composition.tracksWithMediaType(AVMediaTypeVideo),
        videoSettings = mapOf(PIXEL_FORMAT_KEY to kCVPixelFormatType_32BGRA.toInt()),
      )
    output.videoComposition = graph.videoComposition
    output.alwaysCopiesSampleData = false
    val reader = AVAssetReader.assetReaderWithAsset(graph.composition, error = null).shouldNotBeNull()
    reader.addOutput(output)
    reader.startReading().shouldBeTrue()
    return buildList {
      while (true) {
        val sample = output.copyNextSampleBuffer() ?: break
        val buffer = CMSampleBufferGetImageBuffer(sample).shouldNotBeNull()
        add(IOSurfaceGetID(CVPixelBufferGetIOSurface(buffer).shouldNotBeNull()))
        CFRelease(sample)
      }
    }
  }

  private companion object {
    const val CLIP_FRAMES = 60
    const val WIDTH = 320
    const val HEIGHT = 180
    const val MOST_BUFFERS = 24
  }
}
