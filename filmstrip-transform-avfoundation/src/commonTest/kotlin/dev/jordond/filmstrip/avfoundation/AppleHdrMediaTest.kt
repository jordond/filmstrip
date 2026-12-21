package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalForeignApi::class)
class AppleHdrMediaTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }

  @Test
  fun `keeping hdr either keeps it or says it did not`() =
    runTest(timeout = TIMEOUT) {
      val source = hdrFixture(HdrTransfer.Pq)
      val run = export(source, HdrMode.KeepHdr)
      val written = run.info.video.shouldNotBeNull()

      if (written.hdrTransfer == null) {
        withClue("HDR was dropped without an adjustment reporting it, so the caller was told nothing") {
          run.toneMapped.shouldBeTrue()
        }
      } else {
        written.hdrTransfer shouldBe HdrTransfer.Pq
        withClue("HDR survived but an adjustment said it was tone mapped") { run.toneMapped.shouldBeFalse() }
      }
    }

  @Test
  fun `tone mapping writes sdr`() =
    runTest(timeout = TIMEOUT) {
      val source = hdrFixture(HdrTransfer.Pq)

      val run = export(source, HdrMode.ToneMapToSdr)
      val written = run.info.video.shouldNotBeNull()

      withClue("tone mapping to SDR left an HDR transfer function behind") { written.hdrTransfer.shouldBeNull() }
      withClue("an adjustment was reported for the tone mapping that was asked for") {
        run.toneMapped.shouldBeFalse()
      }
      withClue("the tone map runs the shared curve, so nothing about it is an approximation") {
        run.approximated.shouldBeFalse()
      }
    }

  @Test
  fun `a strict tone map runs the shared curve and is not refused`() =
    runTest(timeout = TIMEOUT) {
      val spec = ExportSpec(heightPx = 720, hdr = HdrMode.ToneMapToSdr, strict = true)

      filmstrip.plan(composition(hdrFixture(HdrTransfer.Pq)), spec).shouldBeInstanceOf<Verdict.Capable>()
    }

  @Test
  fun `auto keeps the grade the device encodes`() =
    runTest(timeout = TIMEOUT) {
      val source = hdrFixture(HdrTransfer.Pq)

      val run = export(source, HdrMode.Auto)
      val written = run.info.video.shouldNotBeNull()

      withClue("the device encodes HDR but Auto did not keep it") { written.hdrTransfer shouldBe HdrTransfer.Pq }
      withClue("HDR survived but an adjustment said it was tone mapped") { run.toneMapped.shouldBeFalse() }
    }

  private class Run(
    val info: MediaInfo,
    val toneMapped: Boolean,
    val approximated: Boolean,
  )

  private fun composition(source: String) = compositionOf { clip(MediaSource.ofPath(source)) }

  private fun spec(hdr: HdrMode) = ExportSpec(heightPx = 720, hdr = hdr)

  private suspend fun export(
    source: String,
    hdr: HdrMode,
  ): Run {
    val composition = composition(source)
    val spec = spec(hdr)
    val plan =
      when (val verdict = filmstrip.plan(composition, spec)) {
        is Verdict.Capable -> verdict.plan
        is Verdict.Degraded -> verdict.plan
        is Verdict.Incapable -> error("refused: ${verdict.reasons.joinToString { it.message }}")
      }

    val statuses = withContext(Dispatchers.Default) { filmstrip.export(plan, MediaSink.Temporary).toList() }
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) error("export failed: ${finished.error.message}")

    val success = finished.shouldBeInstanceOf<ExportStatus.Success>()
    val toneMapped = success.adjustments.any { it.kind == AdjustmentKind.HdrToneMapped }
    val approximated = success.adjustments.any { it.kind == AdjustmentKind.EffectApproximated }
    val path = success.output.shouldBeInstanceOf<MediaOutput.File>().path

    try {
      return Run(probe(path), toneMapped, approximated)
    } finally {
      NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }
  }

  private suspend fun probe(path: String): MediaInfo =
    filmstrip.probe(MediaSource.ofPath(path)).shouldBeInstanceOf<ProbeResult.Success>().info

  private companion object {
    val TIMEOUT = 5.minutes
  }
}
