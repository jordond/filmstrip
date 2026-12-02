package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What a chain's snapshot hands composition-level effects to measure against, and the transfer it says reaches the
 * encoder.
 */
class ChainSnapshotTest {
  @Test
  fun `the transfer only reaches the encoder when the grade is kept`() {
    snapshot(encodesHdr = true).encodedTransfer shouldBe HdrTransfer.Pq
    snapshot(encodesHdr = false).encodedTransfer shouldBe null
    snapshot(encodesHdr = false).transfer shouldBe HdrTransfer.Pq
  }

  @Test
  fun `the composition span runs from zero to the composition's end`() {
    snapshot(encodesHdr = false).compositionSpan shouldBe TimeRange.of(Duration.ZERO, DURATION)
  }

  @Test
  fun `a composition effect measures the output frame on both sides`() {
    val attributes = snapshot(encodesHdr = false).compositionAttributes

    attributes.inputSize shouldBe OUTPUT
    attributes.outputSize shouldBe OUTPUT
    attributes.layoutSize shouldBe LAYOUT
    attributes.span shouldBe TimeRange.of(Duration.ZERO, DURATION)
  }

  @Test
  fun `the attributes follow the grade reaching the encoder`() {
    val kept = snapshot(encodesHdr = true)
    val mapped = snapshot(encodesHdr = false)

    kept.compositionAttributes.colorSpace shouldBe ColorSpace.Bt2020
    kept.compositionAttributes.hdrTransfer shouldBe HdrTransfer.Pq
    mapped.compositionAttributes.colorSpace shouldBe ColorSpace.Bt709
    mapped.compositionAttributes.hdrTransfer shouldBe null
  }

  @Test
  fun `the frame rate is the output's own`() {
    snapshot(encodesHdr = false, frameRate = FrameRate.of(24)).compositionAttributes.frameRate shouldBe FrameRate.of(24)
  }

  private fun snapshot(
    encodesHdr: Boolean,
    frameRate: FrameRate = FrameRate.of(30),
  ): ChainSnapshot = ChainSnapshot(resolved(frameRate), spans = emptyList(), encodesHdr = encodesHdr)

  private fun resolved(frameRate: FrameRate): ResolvedComposition =
    ResolvedComposition(
      tracks = emptyList(),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = OUTPUT,
          videoCodec = VideoCodec.Hevc,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = frameRate,
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = LAYOUT,
      fill = Fill.Black,
      duration = DURATION,
      hdr = ResolvedHdr.Keep,
      hdrTransfer = HdrTransfer.Pq,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
      path = ExportPath.Transcode,
    )

  private companion object {
    val INPUT = Size(800, 600)
    val OUTPUT = Size(640, 360)
    val LAYOUT = Size(1280, 720)
    val DURATION = 3.seconds
  }
}
