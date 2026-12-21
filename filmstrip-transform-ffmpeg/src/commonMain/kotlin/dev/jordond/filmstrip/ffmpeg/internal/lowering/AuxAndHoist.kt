package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.EffectStage
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import kotlin.time.Duration

internal val RESTART_PTS: FilterNode = FilterNode("setpts", "expr" to "PTS-STARTPTS")

internal fun FilterGraphBuilder.auxPads(
  inputs: MutableList<InputSpec>,
  auxInputs: List<AuxInput>,
  label: String,
  rebasedFrom: Duration? = Duration.ZERO,
): List<String> =
  auxInputs.mapIndexed { index, aux ->
    val input = inputs.size
    inputs +=
      InputSpec(
        source = InputSource.OfImage(aux.image),
        durationSeconds =
          aux.timeline?.let {
            it.duration.seconds() +
              it.frameRate.denominator.toDouble() / it.frameRate.numerator
          },
        loopFrameRate = aux.timeline?.frameRate,
        repeat = aux.repeat,
        rebased = rebasedFrom != null,
        rebasedFrom = rebasedFrom ?: Duration.ZERO,
      )
    "${label}a$index".also { chain(listOf("$input:v"), aux.chain + RESTART_PTS, it) }
  }

internal fun hoistableLook(
  track: ResolvedTrack?,
  output: Size,
  tailFormatSources: Set<MediaSource>,
  plainTail: Boolean,
  slotsOf: (ResolvedClip) -> Long,
): FilterFragment? {
  val clips = track?.clips.orEmpty().filter { slotsOf(it) > 0 }
  val first = clips.firstOrNull()?.effects?.singleOrNull() ?: return null
  if (first.stage == EffectStage.Spatial) return null
  val look = first.effect.fragment
  val whole = PixelRect(0, 0, output.width, output.height)
  val hoists =
    plainTail &&
      clips.size > 1 &&
      look.branches.isNotEmpty() &&
      !look.readsCompositionClock &&
      look.live == null &&
      look.crop == null &&
      track?.start == Duration.ZERO &&
      clips.zipWithNext().all { (first, next) -> first.span.endExclusive == next.span.start } &&
      clips.all { clip ->
        clip.effects
          .singleOrNull()
          ?.effect
          ?.fragment == look &&
          clip.decodedFrame == output &&
          clip.placement.canvases.isEmpty() &&
          clip.drawnIn(output) == whole &&
          clip.source in tailFormatSources
      }
  return look.takeIf { hoists }
}
