package dev.jordond.filmstrip.avfoundation.internal.chain

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.time.Duration

internal class ChainSnapshot(
  val resolved: ResolvedComposition,
  val spans: List<ClipSpan>,
  val encodesHdr: Boolean,
) {
  val output: OutputFormat = resolved.output

  val compositionSpan: TimeRange = TimeRange.of(Duration.ZERO, resolved.duration)

  val transfer: HdrTransfer? = resolved.hdrTransfer

  val encodedTransfer: HdrTransfer? = transfer.takeIf { encodesHdr }

  val compositionAttributes: Attributes =
    Attributes(
      inputSize = output.size,
      outputSize = output.size,
      layoutSize = resolved.layoutSize,
      colorSpace = if (encodesHdr) ColorSpace.Bt2020 else ColorSpace.Bt709,
      hdrTransfer = encodedTransfer,
      frameRate = output.frameRate,
      span = compositionSpan,
      previewClock = resolved.previewClock,
      opaque = NormalizedRect.Full,
      storedSize = output.size,
    )

  private val primary: List<ClipSpan> = spans.filter { it.layer == null }

  private val layers: List<ClipSpan> = spans.filter { it.layer != null }.sortedBy { it.track }

  fun spansAt(time: Duration): List<ClipSpan> = primary.filter { it.covers(time) }

  fun layersAt(time: Duration): List<ClipSpan> = layers.filter { it.covers(time) && it.layer!!.opacity > 0f }

  fun ownerAt(time: Duration): ClipSpan? =
    spansAt(time).reduceOrNull { earlier, later -> if (earlier.ownsOverlapOver(later)) earlier else later }
}
