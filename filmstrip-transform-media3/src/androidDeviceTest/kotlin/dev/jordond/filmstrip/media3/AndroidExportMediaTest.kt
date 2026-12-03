package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.FormatHint
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP_B
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidExportMediaTest : AndroidExportCase() {
  @Test
  fun reportsWhatTheEncodersCanDo() =
    runTest(timeout = TIMEOUT) {
      val result = probe.filmstrip.capabilities()

      result.shouldBeInstanceOf<CapabilitiesResult.Success>()
      withClue("expected at least one video encoder") { result.capabilities.video.isNotEmpty() shouldBe true }
    }

  @Test
  fun downscalesAClipAndWritesWhatThePlanPromised() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)

      val written = export(probe.plan(composition(source), ExportSpec(heightPx = 240)))

      written.video?.displaySize?.height shouldBeCloseTo 240
      written.duration shouldBeCloseTo 2_000.milliseconds
    }

  @Test
  fun honoursAScaleEffectTheSameWayAsATargetHeight() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val scaled = composition(Clip(source, effects = listOf(Scale(heightPx = 240))))

      val written = export(probe.plan(scaled, ExportSpec()))

      written.video?.displaySize?.height shouldBeCloseTo 240
    }

  @Test
  fun trimsToTheRequestedWindow() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val trimmed = composition(Clip(source, trim = TimeRange.of(500.milliseconds, 1_500.milliseconds)))

      val written = export(probe.plan(trimmed, ExportSpec(heightPx = 240)))

      written.duration shouldBeCloseTo 1_000.milliseconds
    }

  @Test
  fun concatenatesTwoClipsOfDifferingSizes() =
    runTest(timeout = TIMEOUT) {
      val first = probe.fixture(CLIP)
      val second = probe.fixture(CLIP_B)
      val joined = Composition(listOf(Track(listOf(Clip(first), Clip(second)))))

      val written = export(probe.plan(joined, ExportSpec(heightPx = 240)))

      written.duration shouldBeCloseTo 4_000.milliseconds
      written.video?.displaySize?.height shouldBeCloseTo 240
    }

  @Test
  fun exportsAtFourKOrReportsTheClamp() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP_LONG)
      assumeTrue("this device has no hardware video encoder", hasHardwareEncoder())

      val verdict = probe.filmstrip.plan(composition(source), ExportSpec(heightPx = 2_160))

      val plan =
        when (verdict) {
          is Verdict.Capable -> {
            verdict.plan
          }
          is Verdict.Degraded -> {
            withClue(
              "4K was refused for a reason other than the resolution: ${verdict.adjustments.map { it.message }}",
            ) {
              verdict.adjustments.any { it.kind == AdjustmentKind.ResolutionClamped } shouldBe true
            }
            verdict.plan
          }
          is Verdict.Incapable -> {
            throw AssertionError("refused: ${verdict.reasons.map { it.message }}")
          }
        }

      val written = export(plan)
      written.video?.displaySize?.height shouldBeCloseTo plan.output.size.height
    }

  @Test
  fun cancellingLeavesNoPartialFile() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP_LONG)
      val output = File(probe.context.filesDir, "cancelled.mp4")
      output.delete()

      val plan = probe.plan(composition(source), ExportSpec(heightPx = 360))
      withContext(Dispatchers.Default) {
        val started = CompletableDeferred<Unit>()
        val job =
          launch {
            probe.filmstrip.export(plan, MediaSink.ofPath(output.path)).collect {
              if (it is ExportStatus.Started) started.complete(Unit)
            }
          }
        started.await()
        withClue("the muxer never opened the file, so there was nothing to leave behind") {
          output.appears() shouldBe true
        }
        job.cancelAndJoin()
      }

      withClue("a cancelled export must not leave a half-written file") { !output.exists() shouldBe true }
    }

  @Test
  fun exportsAClipHandedOverAsBytes() =
    runTest(timeout = TIMEOUT) {
      val file = probe.fixtureFile(CLIP)
      val source = MediaSource.ofBytes(file.readBytes(), FormatHint.Mp4)

      val info = export(probe.plan(composition(source), ExportSpec()))

      info.duration shouldBeCloseTo probe.infoOf(MediaSource.ofPath(file.path)).duration
    }

  @Test
  fun exportsABufferUnderTheNeutralName() =
    runTest(timeout = TIMEOUT) {
      val edit =
        Composition(
          listOf(
            Track(listOf(Clip(probe.fixture(CLIP)))),
            Track(listOf(Clip(MediaSource.ofBytes(silentAmr()))), content = TrackContent.Audio),
          ),
        )

      val info = export(probe.plan(edit, ExportSpec()))

      info.audio.shouldNotBeNull()
    }

  private suspend fun File.appears(): Boolean =
    withTimeoutOrNull(MUXER_OPENS) {
      while (!exists()) delay(POLL)
      true
    } ?: false

  private suspend fun hasHardwareEncoder(): Boolean =
    (probe.filmstrip.capabilities() as? CapabilitiesResult.Success)
      ?.capabilities
      ?.video
      ?.any { it.isHardwareAccelerated == true } == true

  private companion object {
    val MUXER_OPENS = 10.seconds
    val POLL = 10.milliseconds
  }
}
