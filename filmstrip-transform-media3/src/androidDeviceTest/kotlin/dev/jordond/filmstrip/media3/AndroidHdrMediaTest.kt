package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.toSourceOrNull
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.HDR_CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.assumeDecodesTenBitHevc
import dev.jordond.filmstrip.test.assumeEncodesHdr
import dev.jordond.filmstrip.test.encodesHdr
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class AndroidHdrMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun readsTheFixtureBackAsHdr() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)

      val video = withClue("the fixture has no video track") { probe.infoOf(source).video.shouldNotBeNull() }

      withClue("the fixture is not PQ") { video.hdrTransfer shouldBe HdrTransfer.Pq }
    }

  @Test
  fun keepingHdrEitherKeepsItOrSaysItDidNot() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      if (!probe.filmstrip.encodesHdr()) {
        probe.filmstrip.plan(composition(source), spec(HdrMode.KeepHdr)).shouldBeInstanceOf<Verdict.Incapable>()
        return@runTest
      }

      val run = export(source, HdrMode.KeepHdr)
      val written = withClue("the written file has no video track") { run.info.video.shouldNotBeNull() }

      if (written.hdrTransfer == null) {
        withClue("HDR was dropped without an adjustment reporting it, so the caller was told nothing") {
          run.toneMapped shouldBe true
        }
      } else {
        withClue("PQ went in and something else came out") { written.hdrTransfer shouldBe HdrTransfer.Pq }
        withClue("HDR survived but an adjustment said it was tone mapped") { !run.toneMapped shouldBe true }
      }
    }

  @Test
  fun toneMappingWritesSdr() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      assumeDecodesTenBitHevc()

      val run = export(source, HdrMode.ToneMapToSdr)
      val written = withClue("the written file has no video track") { run.info.video.shouldNotBeNull() }

      withClue("tone mapping to SDR left an HDR transfer function behind") { written.hdrTransfer.shouldBeNull() }
      withClue("an adjustment was reported for the tone mapping that was asked for") { !run.toneMapped shouldBe true }
    }

  @Test
  fun reportsWhetherTheDeviceEncodesHdr() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(HDR_CLIP)
      probe.filmstrip.assumeEncodesHdr()
      val kept = export(source, HdrMode.KeepHdr).info.video?.hdrTransfer != null

      val capabilities = probe.filmstrip.capabilities()
      val advertised = capabilities.shouldBeInstanceOf<CapabilitiesResult.Success>().capabilities
      withClue("the device wrote HDR while advertising none") {
        (!kept || advertised.supportsHdrEncoding) shouldBe true
      }
    }

  private class Run(
    val info: MediaInfo,
    val toneMapped: Boolean,
  )

  private fun composition(source: MediaSource) = Composition(listOf(Track(listOf(Clip(source)))))

  private fun spec(hdr: HdrMode) = ExportSpec(heightPx = 360, hdr = hdr)

  private suspend fun export(
    source: MediaSource,
    hdr: HdrMode,
  ): Run {
    val success = probe.finish(probe.plan(composition(source), spec(hdr)))
    val toneMapped = success.adjustments.any { it.kind == AdjustmentKind.HdrToneMapped }
    return Run(probe.infoOf(success.output.asSource()), toneMapped)
  }

  private fun MediaOutput.asSource(): MediaSource =
    toSourceOrNull() ?: throw AssertionError("a finished export on Android is a file or a uri, and gave $this")
}
