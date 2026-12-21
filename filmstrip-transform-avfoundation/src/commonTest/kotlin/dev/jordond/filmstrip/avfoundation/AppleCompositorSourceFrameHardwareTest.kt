package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.chain.videoTrack
import dev.jordond.filmstrip.avfoundation.internal.composition.AvCompositorInstruction
import dev.jordond.filmstrip.avfoundation.internal.composition.compositorClass
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.transform.internal.ResolveResult
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMutableComposition
import platform.AVFoundation.AVMutableVideoComposition
import platform.AVFoundation.AVVideoColorPrimaries_ITU_R_709_2
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_709_2
import platform.AVFoundation.addMutableTrackWithMediaType
import platform.AVFoundation.tracksWithMediaType
import platform.CoreMedia.CMTimeRangeMake
import platform.CoreMedia.kCMPersistentTrackID_Invalid
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.NSFileManager
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleCompositorSourceFrameHardwareTest {
  @Test
  fun `a video the compositor is handed no frame of fails the chain`() =
    runTest(timeout = 5.minutes) {
      val plain = flatClip(Triple(30, 180, 90), "plain")
      val other = flatClip(Triple(200, 60, 150), "other")
      val edit =
        compositionOf {
          clip(plain) { trim(Duration.ZERO, 1.seconds) }
          clip(other) {
            trim(Duration.ZERO, 1.seconds)
            transitionIn(TransitionKind.Dissolve, 400.milliseconds)
          }
        }
      val resolved =
        withContext(Dispatchers.Default) {
          val components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build()
          when (val result = avFoundationExportEngine(components).resolve(edit, SPEC)) {
            is ResolveResult.Refused -> error(result.error.message)
            is ResolveResult.Resolved -> result.composition
          }
        }
      val window =
        checkNotNull(
          resolved.videoTrack
            ?.clips
            .orEmpty()[1]
            .transitionIn,
        )
      val lowered = resolved.toAvComposition()
      lowered.drawnByCompositor shouldBe true
      val chain = lowered.chain.shouldNotBeNull()
      val drawn = lowered.videoComposition.shouldNotBeNull()
      val composition = lowered.composition.mutableCopy() as AVMutableComposition
      val laid = composition.tracksWithMediaType(AVMediaTypeVideo).map { (it as AVAssetTrack).trackID }
      val empty =
        composition.addMutableTrackWithMediaType(AVMediaTypeVideo, kCMPersistentTrackID_Invalid).shouldNotBeNull()
      val starved =
        AVMutableVideoComposition.videoComposition().apply {
          setCustomVideoCompositorClass(compositorClass())
          setInstructions(
            listOf(
              AvCompositorInstruction(
                CMTimeRangeMake(kCMTimeZero.readValue(), composition.duration),
                mapOf((0 to 0) to laid.first(), (0 to 1) to empty.trackID),
                chain,
              ),
            ),
          )
          setRenderSize(drawn.renderSize)
          setFrameDuration(drawn.frameDuration)
        }

      chain.failure.shouldBeNull()
      val middle = window.slots.first + window.slots.count() / 2
      frameOf(composition, starved, outputSlotTime(middle, SPEC_RATE))

      val failure = chain.failure.shouldBeInstanceOf<FilmstripError.Underlying>()
      failure.message shouldContain "no frame of a clip"
    }

  private suspend fun flatClip(
    colour: Triple<Int, Int, Int>,
    name: String,
  ): MediaSource {
    val path = TestScratch.directory + "filmstrip-apple-source-frame-$name.mp4"
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
      withContext(Dispatchers.Default) {
        writeTaggedBars(
          path,
          FLAT_FRAMES,
          AVVideoColorPrimaries_ITU_R_709_2.orEmpty(),
          AVVideoYCbCrMatrix_ITU_R_709_2.orEmpty(),
          listOf(colour),
        )
      }
    }
    return MediaSource.ofPath(path)
  }

  private companion object {
    const val FLAT_FRAMES = 36
    val SPEC_RATE = FrameRate.of(30)
    val SPEC =
      ExportSpec(
        heightPx = 180,
        videoRate = VideoRate.Fixed(COLOR_READ_BITRATE),
      ).withFrameRate(SPEC_RATE)
  }
}
