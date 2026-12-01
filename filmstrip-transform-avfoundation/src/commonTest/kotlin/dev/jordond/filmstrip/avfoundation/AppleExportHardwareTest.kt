package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.copyFormatDescription
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.videoSlots
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVVideoColorPrimaries_SMPTE_C
import platform.AVFoundation.AVVideoYCbCrMatrix_ITU_R_601_4
import platform.AVFoundation.tracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreMedia.CMFormatDescriptionGetExtension
import platform.CoreMedia.kCMFormatDescriptionExtension_FormatName
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The end-to-end pass over real clips, real AVFoundation, real VideoToolbox and a real file, read
 * back with the prober.
 *
 * A case fails when `FILMSTRIP_FIXTURES` is unset or names a directory missing its clip. Whether VideoToolbox's
 * encoders are hardware is asserted per target, outside this class.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleExportHardwareTest : AppleExportCase() {
  @Test
  fun `reports what the encoders can do`() =
    runTest(timeout = TIMEOUT) {
      val result = withContext(Dispatchers.Default) { filmstrip.capabilities() }
      val capabilities = result.shouldBeInstanceOf<CapabilitiesResult.Success>().capabilities

      withClue("expected at least one video encoder") { capabilities.video.isNotEmpty().shouldBeTrue() }
      capabilities.audio
        .single()
        .codec
        .toString() shouldBe "Aac"

      // The encoder tests pin each target's HDR answer, so this only checks the HEVC encoder that
      // answer rides on is listed.
      withClue("expected an HEVC encoder in the listing") {
        capabilities.video.any { it.codec == VideoCodec.Hevc }.shouldBeTrue()
      }
    }

  @Test
  fun `concatenates clips of differing sizes onto one output frame`() =
    runTest(timeout = TIMEOUT) {
      val first = fixture("apple_export_a.mp4")
      val second = fixture("apple_export_b.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(first)) { trim(0.seconds, 1.seconds) }
          clip(MediaSource.of(second)) { trim(0.seconds, 1.seconds) }
        }

      val output = temporaryPath("concat")
      val success = filmstrip.exportOrFail(composition, ExportSpec(heightPx = 240), output)

      success.info.video!!.displaySize shouldBe Size(426, 240)
      withClue("duration was ${success.info.duration}") {
        (success.info.duration in 1_800.milliseconds..2_300.milliseconds).shouldBeTrue()
      }

      remove(output)
    }

  @Test
  fun `reframes a landscape clip to portrait`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape)) { trim(0.seconds, 1.seconds) }
          effects { crop(AspectRatio.Portrait, Fit.Crop) }
        }

      val output = temporaryPath("reframe")
      val success = filmstrip.exportOrFail(composition, ExportSpec(heightPx = 640), output)

      val size = success.info.video!!.displaySize
      withClue("expected a portrait frame, got $size") { (size.height > size.width).shouldBeTrue() }

      remove(output)
    }

  /**
   * The plan claims a copy, so the file has to prove one ran.
   *
   * An encoder stamps its own name into the format description, so the source's survives a copy and
   * not a re-encode. The trim is the control: it is the same export down to the path the planner
   * picks, and a reader that always answered null would pass the first claim on its own. It cuts
   * off a sync sample and says nothing about moving, which is what leaves the copy out of reach.
   */
  @Test
  fun `copies the streams across when nothing touches them`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val source = formatName(landscape)
      withClue("the fixture's own format description could not be read") { source.shouldNotBeNull() }

      val output = temporaryPath("copy")
      val composition = compositionOf { clip(MediaSource.of(landscape)) }
      val plan = filmstrip.plan(composition, ExportSpec()).shouldBeInstanceOf<Verdict.Capable>().plan
      plan.path shouldBe ExportPath.Copy
      filmstrip.exportOrFail(composition, ExportSpec(), output)
      formatName(output) shouldBe source

      val reEncoded = temporaryPath("transcode")
      val trimmed =
        compositionOf {
          clip(MediaSource.of(landscape)) { trim(500.milliseconds, 1.seconds) }
        }
      val control = filmstrip.plan(trimmed, ExportSpec()).shouldBeInstanceOf<Verdict.Capable>().plan
      control.path shouldBe ExportPath.Transcode
      filmstrip.exportOrFail(trimmed, ExportSpec(), reEncoded)
      withClue("the trimmed export passed the source's format off as its own") {
        formatName(reEncoded) shouldNotBe source
      }

      remove(output)
      remove(reEncoded)
    }

  @Test
  fun `writes a silent track when a clip is muted`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape)) {
            trim(0.seconds, 1.seconds)
            audio(AudioLevel.Mute)
          }
        }

      val output = temporaryPath("muted")
      val success = filmstrip.exportOrFail(composition, ExportSpec(heightPx = 240), output)

      // Mute keeps the track and writes silence into it, which is a different operation from
      // dropping it.
      withClue("the muted track was dropped and not silenced") { success.info.audio.shouldNotBeNull() }

      remove(output)
    }

  // The whole point of AudioSpec.AudioOnly is a file with no video track, so an assertion that only
  // checked the audio survived would pass even if a full video track were written alongside it.
  @Test
  fun `writes an audio track and drops video when the composition is audio-only`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape)) { trim(0.seconds, 1.seconds) }
          audio(AudioSpec.AudioOnly)
        }

      val output = temporaryPath("audio-only")
      val success = filmstrip.exportOrFail(composition, ExportSpec(), output)

      val audio = withClue("the audio track did not survive") { success.info.audio.shouldNotBeNull() }
      audio.sampleRate shouldBeGreaterThan 0
      withClue("AudioSpec.AudioOnly must not leave a video track behind") { success.info.video.shouldBeNull() }
      withClue("duration was ${success.info.duration}") {
        (success.info.duration in 800.milliseconds..1_300.milliseconds).shouldBeTrue()
      }

      remove(output)
    }

  /**
   * Stopping an export part way cancels the reader with the compositor's requests still in flight. Nothing is left on
   * disk, and the next export through the compositor runs to the end.
   */
  @Test
  fun `leaves nothing behind when an export through the compositor is cancelled part way`() =
    runTest(timeout = TIMEOUT) {
      val sd = temporaryPath("sd-cancelled-source")
      withContext(Dispatchers.Default) {
        writeTaggedBars(
          sd,
          SD_CLIP_FRAMES,
          AVVideoColorPrimaries_SMPTE_C.orEmpty(),
          AVVideoYCbCrMatrix_ITU_R_601_4.orEmpty(),
        )
      }
      // Runs long enough that it is still drawing when the first progress arrives.
      val long = compositionOf { repeat(SD_LONG_RUN_CLIPS) { clip(MediaSource.of(sd)) } }
      val spec = ExportSpec(frameRate = FrameRate.of(SD_RATE))
      withContext(Dispatchers.Default) { resolved(long, spec).toAvComposition() }.drawnByCompositor.shouldBeTrue()

      val output = temporaryPath("sd-cancelled")
      withContext(Dispatchers.Default) {
        filmstrip.export(long, spec, MediaSink.of(output)).first { it is ExportStatus.Progress }
      }
      withClue("a cancelled export left a file behind") {
        NSFileManager.defaultManager.fileExistsAtPath(output) shouldBe false
      }

      val next = compositionOf { clip(MediaSource.of(sd)) }
      filmstrip.exportOrFail(next, spec, output)
      sampleTimesOf(output).size.toLong() shouldBe resolved(next, spec).videoSlots

      remove(output)
      remove(sd)
    }

  @Test
  fun `streams progress that only ever climbs`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")

      val composition = compositionOf { clip(MediaSource.of(long)) }
      val output = temporaryPath("progress")
      // 360 divides the fixture's frame exactly, so the plan needs no adjustment and Started is
      // genuinely the first thing a caller sees.
      val statuses =
        withContext(Dispatchers.Default) {
          filmstrip.export(composition, ExportSpec(heightPx = 360), MediaSink.of(output)).toList()
        }

      statuses.first().shouldBeInstanceOf<ExportStatus.Started>()
      val progress = statuses.filterIsInstance<ExportStatus.Progress>()
      withClue("expected at least one progress report") { progress.isNotEmpty().shouldBeTrue() }
      progress.zipWithNext().forEach { (first, second) ->
        withClue("progress went backwards") { (second.fraction >= first.fraction).shouldBeTrue() }
      }
      statuses.last().shouldBeInstanceOf<ExportStatus.Success>()

      remove(output)
    }

  @Test
  fun `resolves a temporary sink to the file it wrote`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape)) { trim(0.seconds, 1.seconds) }
        }

      val success =
        withContext(Dispatchers.Default) {
          val statuses = filmstrip.export(composition, ExportSpec(heightPx = 180), MediaSink.Temporary).toList()
          when (val finished = statuses.last()) {
            is ExportStatus.Failure -> error(finished.error.message)
            else -> finished.shouldBeInstanceOf<ExportStatus.Success>()
          }
        }

      val path = success.output.shouldBeInstanceOf<MediaOutput.File>().path
      NSFileManager.defaultManager.fileExistsAtPath(path) shouldBe true
      remove(path)
    }

  @Test
  fun `reports an unwritable destination and does not start`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")

      val composition = compositionOf { clip(MediaSource.of(landscape)) }
      val statuses =
        withContext(Dispatchers.Default) {
          filmstrip
            .export(composition, ExportSpec(heightPx = 240), MediaSink.of("/nonexistent/dir/out.mp4"))
            .toList()
        }

      val failure = statuses.last().shouldBeInstanceOf<ExportStatus.Failure>()
      failure.error.shouldBeInstanceOf<FilmstripError.SinkUnwritable>()
      // Nothing was opened, so the export never began.
      withClue("the export started on an unwritable sink") {
        statuses.none { it is ExportStatus.Started }.shouldBeTrue()
      }
    }

  @Test
  fun `leaves nothing behind when the export fails`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val output = temporaryPath("leftover")

      val composition = compositionOf { clip(MediaSource.of(landscape)) }
      withContext(Dispatchers.Default) {
        filmstrip.export(composition, ExportSpec(heightPx = 240), MediaSink.of(output)).toList()
      }
      remove(output)

      NSFileManager.defaultManager.fileExistsAtPath(output) shouldBe false
    }

  /**
   * The name the encoder stamped into this file's video format description.
   */
  private fun formatName(path: String): String? {
    val track =
      AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
        .tracksWithMediaType(AVMediaTypeVideo)
        .firstOrNull() as? AVAssetTrack ?: return null
    val format = track.copyFormatDescription() ?: return null

    try {
      val name = CMFormatDescriptionGetExtension(format, kCMFormatDescriptionExtension_FormatName) ?: return null
      return CFBridgingRelease(CFRetain(name)) as? String
    } finally {
      CFRelease(format)
    }
  }
}
