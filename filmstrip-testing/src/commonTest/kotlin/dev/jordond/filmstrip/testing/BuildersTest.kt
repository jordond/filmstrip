package dev.jordond.filmstrip.testing

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.AudioEncoderCapability
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.capability.FidelityNote
import dev.jordond.filmstrip.capability.OutputProperty
import dev.jordond.filmstrip.capability.ParityNote
import dev.jordond.filmstrip.capability.PreviewFidelity
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.ExportEstimate
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.InertNotice
import dev.jordond.filmstrip.export.InertReason
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.still.StillBytes
import dev.jordond.filmstrip.still.StillFormat
import dev.jordond.filmstrip.still.StillResult
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class BuildersTest {
  @Test
  fun `the default media is an exportable 1080p file with one default audio track`() {
    val info = testMediaInfo()

    info.duration shouldBe 10.seconds
    info.isExportable.shouldBeTrue()
    val video = info.video.shouldNotBeNull()
    video.displaySize shouldBe Size(1920, 1080)
    video.codedSize shouldBe Size(1920, 1080)
    video.codec.kind shouldBe CodecKind.H264
    video.hdrTransfer.shouldBeNull()
    info.audioTracks shouldHaveSize 1
    info.audio shouldBe info.audioTracks.single()
    info.audio
      .shouldNotBeNull()
      .codec.kind shouldBe CodecKind.Aac
  }

  @Test
  fun `a source above 1080p keeps every other default`() {
    val info = testMediaInfo(video = testVideoTrack(displaySize = Size(3840, 2160)))

    val video = info.video.shouldNotBeNull()
    video.displaySize shouldBe Size(3840, 2160)
    video.codedSize shouldBe Size(3840, 2160)
    video.frameRate shouldBe FrameRate.of(30)
    info.audioTracks shouldHaveSize 1
  }

  @Test
  fun `a source with no audio track has no default track either`() {
    val info = testMediaInfo(audioTracks = emptyList())

    info.audioTracks.shouldBeEmpty()
    info.audio.shouldBeNull()
    info.video.shouldNotBeNull()
  }

  @Test
  fun `a rotated track is stored on its side`() {
    val track = testVideoTrack(displaySize = Size(1080, 1920), rotationDegrees = 90)

    track.displaySize shouldBe Size(1080, 1920)
    track.codedSize shouldBe Size(1920, 1080)
    testVideoTrack(displaySize = Size(1080, 1920), rotationDegrees = 180).codedSize shouldBe Size(1080, 1920)
  }

  @Test
  fun `a plan carries the composition and spec it was made for`() {
    val composition = Composition(emptyList())
    val plan = testExportPlan(composition = composition, spec = ExportSpec.Share)

    plan.composition shouldBeSameInstanceAs composition
    plan.spec shouldBe ExportSpec.Share
    plan.path shouldBe ExportPath.Transcode
    plan.estimate.isCopy.shouldBeFalse()
    plan.output.videoCodec shouldBe VideoCodec.H264
    testExportPlan(path = ExportPath.Copy).estimate.isCopy.shouldBeTrue()
  }

  @Test
  fun `each verdict helper makes its own kind of verdict`() {
    val plan = testExportPlan()

    testCapableVerdict(plan).plan shouldBeSameInstanceAs plan
    val degraded = testDegradedVerdict(plan)
    degraded.plan shouldBeSameInstanceAs plan
    degraded.adjustments.single().kind shouldBe AdjustmentKind.ResolutionClamped
    val incapable = testIncapableVerdict(withoutUnsupported = degraded)
    incapable.reasons.single().shouldBeInstanceOf<FilmstripError.UnsupportedResolution>()
    incapable.withoutUnsupported shouldBeSameInstanceAs degraded
    testIncapableVerdict().withoutUnsupported.shouldBeNull()
  }

  @Test
  fun `sources and sinks are equal by name`() {
    testMediaSource("a") shouldBe testMediaSource("a")
    testMediaSource("a") shouldNotBe testMediaSource("b")
    testMediaSink("a") shouldBe testMediaSink("a")
    testMediaSink("a") shouldNotBe testMediaSink("b")
    testMediaOutput("a") shouldBe MediaOutput.File("/filmstrip-testing/a.mp4")
    testUriOutput("content://a") shouldBe MediaOutput.Uri("content://a")
    testObjectUrlOutput("blob:a") shouldBe MediaOutput.ObjectUrl("blob:a")
    testDownloadOutput("a.mp4") shouldBe MediaOutput.Download("a.mp4")
  }

  @Test
  fun `the default device encodes 1080p and 4K H264 and nothing else`() {
    val capabilities = testDeviceCapabilities()

    val encoder = capabilities.encoderFor(VideoCodec.H264).shouldNotBeNull()
    encoder.accepts(Size(1920, 1080)).shouldBeTrue()
    encoder.accepts(Size(3840, 2160)).shouldBeTrue()
    encoder.accepts(Size(7680, 4320)).shouldBeFalse()
    capabilities.encoderFor(VideoCodec.Hevc).shouldBeNull()
    capabilities.supportsHdrEncoding.shouldBeFalse()
  }

  @Test
  fun `each export record builder hands back its arguments`() {
    val output = testMediaOutput("out")
    val info = testMediaInfo(duration = 3.seconds)
    val adjustment = testAdjustment()
    val note = testParityNote(specId = EffectId("a"), parity = EffectParity.Approximate, message = "m")

    testExportProgress(0.25f, 2.seconds, 6.seconds).let {
      it.fraction shouldBe 0.25f
      it.position shouldBe 2.seconds
      it.estimatedRemaining shouldBe 6.seconds
    }
    testExportSuccess(output, info, listOf(adjustment)).let {
      it.output shouldBe output
      it.info shouldBe info
      it.adjustments shouldBe listOf(adjustment)
    }
    testExportEstimate(1, 2, 3.seconds, isCopy = true) shouldBe ExportEstimate(1, 2, 3.seconds, isCopy = true)
    testPlannedEffect(Spec, EffectStage.Geometry, EffectParity.Approximate, note).let {
      it.spec shouldBe Spec
      it.stage shouldBe EffectStage.Geometry
      it.parity shouldBe EffectParity.Approximate
      it.note shouldBe note
    }
    testInertNotice("fill", InertReason.NeverVisible, "m") shouldBe InertNotice("fill", InertReason.NeverVisible, "m")
    testAudioFormat(44_100, 1) shouldBe AudioFormat(44_100, 1)
    testFidelityNote(OutputProperty.Timing, PreviewFidelity.Exact, "m") shouldBe
      FidelityNote(OutputProperty.Timing, PreviewFidelity.Exact, "m")
    note shouldBe ParityNote(EffectId("a"), EffectParity.Approximate, "m")
    testAudioEncoder(AudioCodec.Opus, listOf(48_000), 6) shouldBe
      AudioEncoderCapability(AudioCodec.Opus, listOf(48_000), 6)
  }

  @Test
  fun `each still diagnostic and preview builder hands back its arguments`() {
    val output = testMediaOutput("still")
    val bytes = byteArrayOf(1, 2)

    testStill(output, Size(2, 2), StillFormat.Jpeg) shouldBe StillResult.Success(output, Size(2, 2), StillFormat.Jpeg)
    testStillBytes(bytes, Size(2, 2), StillFormat.Jpeg) shouldBe StillBytes.Success(bytes, Size(2, 2), StillFormat.Jpeg)
    testDiagnosticEvent("a", "b", mapOf("c" to "d")) shouldBe DiagnosticEvent("a", "b", mapOf("c" to "d"))
    testBackendInfo("a", "b") shouldBe BackendInfo("a", "b")
    testPreviewInfo(
      Size(4, 2),
      0.5f,
      EffectParity.Approximate,
      emptyList(),
      emptyList(),
      listOf(testInertNotice()),
    ) shouldBe
      PreviewInfo(Size(4, 2), 0.5f, EffectParity.Approximate, emptyList(), emptyList(), listOf(testInertNotice()))
  }

  private object Spec : EffectSpec {
    override val id: EffectId = EffectId("spec")
  }
}
