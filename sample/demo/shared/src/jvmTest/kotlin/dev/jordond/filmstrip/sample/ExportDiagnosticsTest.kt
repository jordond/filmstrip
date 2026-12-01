package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportEngine
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.testing.testAdjustment
import dev.jordond.filmstrip.testing.testExportPlan
import dev.jordond.filmstrip.testing.testOutputFormat
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

/**
 * What a run writes to the session log that a bug report is built from.
 */
@OptIn(InternalFilmstripApi::class)
class ExportDiagnosticsTest {
  @Test
  fun `an adjusted export logs what was asked for and what it became`() {
    val adjustment = testAdjustment(AdjustmentKind.CodecFallback, "hevc", "h264", "No HEVC encoder.")
    val state =
      SampleAppState(
        filmstrip = Filmstrip { autoRegister(false).addExportEngineFactory { AdjustingEngine(listOf(adjustment)) } },
        scope = CoroutineScope(Dispatchers.Unconfined),
      )

    state.exports.export(plan())

    state.recorder.events
      .single { it.label == "export.adjusted" }
      .detail shouldBe
      mapOf("CodecFallback" to "hevc -> h264")
  }

  @Test
  fun `two adjustments of one kind both reach the log`() {
    val adjustments =
      listOf(
        testAdjustment(AdjustmentKind.CodecFallback, "hevc", "h264", "No HEVC encoder."),
        testAdjustment(AdjustmentKind.CodecFallback, "opus", "aac", "No Opus encoder."),
      )
    val state =
      SampleAppState(
        filmstrip = Filmstrip { autoRegister(false).addExportEngineFactory { AdjustingEngine(adjustments) } },
        scope = CoroutineScope(Dispatchers.Unconfined),
      )

    state.exports.export(plan())

    state.recorder.events
      .single { it.label == "export.adjusted" }
      .detail shouldBe
      mapOf("CodecFallback" to "hevc -> h264 | opus -> aac")
  }

  private fun plan(): ExportPlan =
    testExportPlan(
      output = testOutputFormat(size = Size(1280, 720), bitrate = null, audioFormat = null),
      duration = 4.seconds,
    )

  private class AdjustingEngine(
    private val adjustments: List<Adjustment>,
  ) : ExportEngine {
    override suspend fun capabilities(): CapabilitiesResult = fail("The test asks for no capabilities.")

    override suspend fun plan(
      composition: Composition,
      spec: ExportSpec,
    ): Verdict = fail("The test hands over its own plan.")

    override fun export(
      plan: ExportPlan,
      to: MediaSink,
    ): Flow<ExportStatus> = flowOf(ExportStatus.Adjusted(adjustments))

    override fun parityOf(specId: EffectId): EffectParity? = null
  }
}
