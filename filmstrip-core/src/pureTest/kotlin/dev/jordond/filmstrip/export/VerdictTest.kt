package dev.jordond.filmstrip.export

import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.collections.shouldContainExactly
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class VerdictTest {
  @Test
  fun `a when over runnable and incapable reads the plan from both runnable arms`() {
    val degraded =
      Verdict.Degraded(PLAN, listOf(Adjustment(AdjustmentKind.CodecFallback, "HEVC", "H264", "Fell back.")))
    val verdicts =
      listOf(
        Verdict.Capable(PLAN),
        degraded,
        Verdict.Incapable(
          listOf(FilmstripError.InvalidComposition(CompositionProblem.NoTracks, "no", null, null)),
          null,
        ),
      )

    val plans =
      verdicts.map { verdict ->
        when (verdict) {
          is Verdict.Runnable -> verdict.plan
          is Verdict.Incapable -> null
        }
      }

    plans shouldContainExactly listOf(PLAN, PLAN, null)
  }

  private companion object {
    val PLAN =
      ExportPlan(
        path = ExportPath.Transcode,
        output =
          OutputFormat(
            Size(1280, 720),
            VideoCodec.H264,
            AudioCodec.Aac,
            null,
            FrameRate.of(30),
            null,
            null,
            null,
            Container.Mp4,
          ),
        effectOrder = emptyList(),
        inertNotices = emptyList(),
        estimate = ExportEstimate(null, null, null, isCopy = false),
        parity = EffectParity.Exact,
        duration = 4.seconds,
        copyBlockedBy = emptyList(),
        composition = Composition(emptyList()),
        spec = ExportSpec(),
        droppedEffects = emptyList(),
      )
  }
}
