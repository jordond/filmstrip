package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.color.EBU_PRIMARIES
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.exactCrop
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import dev.jordond.filmstrip.transform.internal.resolve.showsFill

internal const val SD_COLOR_FILTER: String = "colorspace"

internal data class SdColor(
  val primaries: Int,
  val matrix: String,
) {
  private val toBt709: FilterNode
    get() =
      FilterNode(
        SD_COLOR_FILTER,
        "ispace" to matrix,
        "iprimaries" to if (primaries == SMPTE_C_PRIMARIES) SMPTE_C_TAG else EBU_TAG,
        "itrc" to BT709_TAG,
        "all" to BT709_TAG,
        "range" to "tv",
        "format" to "yuv420p",
      )

  fun toBt709Nodes(frame: Size): List<FilterNode> =
    if (frame.width % 2 == 0 && frame.height % 2 == 0) {
      listOf(toBt709)
    } else {
      listOf(
        FilterNode("pad", "w" to "ceil(iw/2)*2", "h" to "ceil(ih/2)*2"),
        toBt709,
        exactCrop(frame.width, frame.height),
      )
    }
}

internal class LaidColor(
  private val negotiated: ResolvedComposition,
  private val sdColors: Map<MediaSource, SdColor>,
  private val keepsSdColor: Boolean,
) {
  private val laid: List<SdColor?> by lazy {
    negotiated.tracks
      .firstOrNull()
      ?.clips
      .orEmpty()
      .filterNot { outputSlotsOf(it.span, negotiated.output.frameRate).isEmpty() }
      .map { sdColors[it.source] }
      .distinct()
  }

  val kept: SdColor? by lazy {
    laid.singleOrNull().takeIf { keepsSdColor && negotiated.hdr != ResolvedHdr.ToneMap }
  }

  val tagsUntagged: Boolean by lazy {
    val clips =
      negotiated.tracks
        .firstOrNull()
        ?.clips
        .orEmpty()
    clips.size > 1 && clips.any { clip -> clip.effects.any { it.effect.fragment.writesBt709Matrix() } }
  }

  val convertsLaid: Boolean by lazy { kept == null && laid.any { it != null } }

  val writesBt709: Boolean by lazy {
    negotiated.hdr == ResolvedHdr.ToneMap || convertsLaid || tagsUntagged
  }
}

internal fun FilterFragment.writesBt709Matrix(): Boolean =
  (
    chain + post +
      branches.flatMap {
        it.nodes
      } + live?.branches.orEmpty().flatMap { it.nodes }
  ).any { it.writesBt709() }

private fun FilterNode.writesBt709(): Boolean =
  (name == "scale" && arguments.any { it.key == "out_color_matrix" && it.value == BT709_TAG }) ||
    fork.any { it.writesBt709() }

internal val ResolvedComposition.drawsAuthoredFill: Boolean
  get() = showsFill && (fill as? Fill.Solid)?.color?.argb?.isChromatic == true

private val Int.isChromatic: Boolean
  get() {
    val red = this shr RED_SHIFT and CHANNEL_MASK
    return red != (this shr GREEN_SHIFT and CHANNEL_MASK) || red != (this and CHANNEL_MASK)
  }

internal fun SdColor.filterNames(): Set<String> =
  FilterFragment(chain = toBt709Nodes(Size(1, 1)) + bt709Tags()).filterNames()

internal val ResolvedClip.decodedFrame: Size
  get() {
    val coded = info.video?.codedSize ?: Size(0, 0)
    return if (info.video?.rotationDegrees?.rem(QUARTER_TURNS_HALF) == 0) coded else Size(coded.height, coded.width)
  }

internal fun sdColorOf(
  primaries: String?,
  matrix: String?,
  transfer: String?,
): SdColor? {
  val codePoint =
    when (primaries) {
      SMPTE_C_TAG -> SMPTE_C_PRIMARIES
      EBU_TAG -> EBU_PRIMARIES
      else -> return null
    }
  if (transfer in HDR_TRANSFER_TAGS) return null
  return when (matrix) {
    null, "unknown" -> SdColor(codePoint, SMPTE_C_TAG)
    in READABLE_MATRICES -> SdColor(codePoint, matrix)
    else -> null
  }
}

private const val QUARTER_TURNS_HALF = 180
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val CHANNEL_MASK = 0xFF
private const val BT709_TAG = "bt709"
private const val SMPTE_C_TAG = "smpte170m"
private const val EBU_TAG = "bt470bg"

private val READABLE_MATRICES = setOf(BT709_TAG, SMPTE_C_TAG, EBU_TAG)
private val HDR_TRANSFER_TAGS = setOf("smpte2084", "arib-std-b67")
