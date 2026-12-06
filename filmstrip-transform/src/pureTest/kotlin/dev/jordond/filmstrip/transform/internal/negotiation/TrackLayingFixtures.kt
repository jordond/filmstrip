package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.FakeResolver
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.composition
import io.kotest.matchers.nulls.shouldNotBeNull

internal fun PlannerFixture.infoOf(clip: Clip) = infos(composition(clip)).getValue(clip.source)

internal fun PlannerFixture.windows(vararg clips: Clip): List<LaidWindow> =
  clips.map { laidWindowOf(it, infoOf(it)).shouldNotBeNull() }

internal fun PlannerFixture.layer(
  clips: List<Clip>,
  compositionGain: Float = 1f,
  startsAtKeyFrame: Boolean = false,
) = TrackLayer(
  lowering = StageLowering(listOf(FakeResolver()), { "nothing claimed $it" }),
  infos = infos(composition(*clips.toTypedArray())),
  target = loweringTarget(),
  layoutFrame = Size(1920, 1080),
  compositionGeometry = emptyList(),
  naturalSize = Size(1920, 1080),
  solidSize = Size(1920, 1080),
  compositionGain = compositionGain,
  startsAtKeyFrame = startsAtKeyFrame,
  audioLowering = AudioEffectLowering(emptyList()),
  gapColour = ArgbColor.Black,
  isHeard = { _, _ -> true },
  isPlain = { _, _ -> false },
)
