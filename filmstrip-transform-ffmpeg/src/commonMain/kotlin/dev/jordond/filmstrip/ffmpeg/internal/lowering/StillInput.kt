package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effects.overlay.orientationNodes
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.transform.internal.geometry.showsBlurredFill
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.drawnRect
import dev.jordond.filmstrip.transform.internal.stillLimitAdjustments
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

@Poko
internal class StillAsk(
  val source: MediaSource.Image,
  val fit: Size?,
)

internal class ReadStill(
  val image: ImageSource,
  val size: Size,
  val orientation: PictureOrientation,
  val limits: List<Degradation> = emptyList(),
)

internal fun Collection<ReadStill>.limitAdjustments(): List<Adjustment> = flatMap { it.limits }.stillLimitAdjustments()

internal sealed interface StillReads {
  class Read(
    val byAsk: Map<StillAsk, ReadStill>,
  ) : StillReads

  class Refused(
    val error: FilmstripError,
  ) : StillReads
}

internal class RememberedStillReads(
  private val read: suspend (List<StillAsk>) -> StillReads,
) {
  private var asked: List<StillAsk>? = null
  private var kept: StillReads.Read? = null

  suspend fun readFor(asks: List<StillAsk>): StillReads {
    kept?.let { if (asks == asked) return it }
    val result = read(asks)
    if (result is StillReads.Read) {
      asked = asks
      kept = result
    }
    return result
  }
}

internal fun ResolvedComposition.stillAsks(): List<StillAsk> =
  tracks
    .filter { it.content != TrackContent.Audio }
    .flatMap { it.clips }
    .mapNotNull { it.stillAsk(this) }
    .distinct()

internal fun ResolvedClip.stillAsk(negotiated: ResolvedComposition): StillAsk? {
  val image = source as? MediaSource.Image ?: return null
  val frame = negotiated.output.size
  val rect = drawnIn(frame)
  val fill = negotiated.fill
  val blurred = fill is Fill.Blurred && (placement.showsBlurredFill(frame) || info.video?.hasAlpha == true)
  val plain = effects.isEmpty() && canvasEffectIndices.isEmpty() && !blurred
  return StillAsk(image, if (plain) Size(rect.width, rect.height) else null)
}

internal fun stillPrelude(
  read: ReadStill,
  frameRate: FrameRate,
  pixelFormat: String,
  length: Duration,
): List<FilterNode> =
  listOf(DROP_DISPLAY_MATRIX) +
    orientationNodes(read.orientation) +
    listOf(
      FilterNode("scale", "out_color_matrix" to "bt709", "out_range" to "tv"),
      FilterNode("format", "pix_fmts" to pixelFormat),
      FilterNode("loop", "loop" to "-1", "size" to "1", "start" to "0"),
      FilterNode("setpts", "expr" to "N*(${frameRate.periodText})/TB"),
      FilterNode("trim", "end" to formatSeconds(length.toDouble(DurationUnit.SECONDS))),
    )

internal val DROP_DISPLAY_MATRIX: FilterNode = FilterNode("sidedata", "mode" to "delete", "type" to "DISPLAYMATRIX")

internal val STILL_FILTERS: List<String> = listOf("loop", "sidedata")

internal fun ResolvedClip.stillLength(frameRate: FrameRate): Duration =
  end + 1.seconds * frameRate.denominator / frameRate.numerator
