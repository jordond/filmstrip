package dev.jordond.filmstrip.compose.overlay

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.FilmstripError.OverlayBakeFailed.Reason
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.DiagnosticEvent
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.OutputFrame
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayBakeException
import dev.jordond.filmstrip.effects.overlay.OverlayPosition
import dev.jordond.filmstrip.effects.overlay.export
import dev.jordond.filmstrip.effects.overlay.plan
import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.ffmpegBackend
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSink
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class OverlayExportTest {
  private val heard = mutableListOf<String>()
  private val real =
    Filmstrip {
      ffmpegBackend()
      addDiagnosticListener { event ->
        if (event.name == DiagnosticEvent.FAILURE) heard += "report ${event.detail[DiagnosticEvent.Detail.ERROR]}"
      }
    }

  @Test
  fun theBakerIsAskedForTheFirstPlansOutputSize() =
    runTest {
      val asked = mutableListOf<Size>()
      val filmstrip = Scripted(real) { _, composition -> real.plan(composition, SPEC) }

      filmstrip.plan(EDIT, SPEC) { output ->
        asked += output
        emptyList()
      }

      asked shouldContainExactly listOf(OUTPUT)
    }

  @Test
  fun theSecondPlanCarriesTheEditsEffectsThenTheBakedOnesInOrder() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }
      val edit = EDIT.withEffects(listOf(OWN))

      filmstrip.plan(edit, SPEC) { listOf(BOTTOM, TOP) }

      filmstrip.planned shouldHaveSize 2
      filmstrip.planned[0].effects shouldContainExactly listOf(OWN)
      filmstrip.planned[1].effects shouldContainExactly listOf(OWN, BOTTOM, TOP)
    }

  @Test
  fun anIncapableFirstPlanIsBakedOnItsFallbacksFrameAndPlannedAgain() =
    runTest {
      val small = real.plan(SMALL_EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val first = Verdict.Incapable(emptyList(), Verdict.Degraded(small.plan, listOf(DROPPED)))
      val second = Verdict.Incapable(emptyList(), null)
      val filmstrip = Scripted(real) { call, _ -> if (call == 0) first else second }
      val asked = mutableListOf<Size>()

      val verdict =
        filmstrip.plan(EDIT, SPEC) { output ->
          asked += output
          listOf(BOTTOM)
        }

      asked shouldContainExactly listOf(SMALL)
      verdict shouldBeSameInstanceAs second
      filmstrip.planned[1].effects shouldContainExactly listOf(BOTTOM)
    }

  @Test
  fun anIncapableFirstPlanWithNoFallbackComesBackWithoutABake() =
    runTest {
      val incapable = Verdict.Incapable(emptyList(), null)
      val filmstrip = Scripted(real) { _, _ -> incapable }
      var bakes = 0

      val verdict =
        filmstrip.plan(EDIT, SPEC) {
          bakes++
          listOf(BOTTOM)
        }

      verdict shouldBeSameInstanceAs incapable
      bakes shouldBe 0
      filmstrip.planned shouldHaveSize 1
    }

  @Test
  fun anEmptyBakeReturnsTheFirstVerdict() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }

      val verdict = filmstrip.plan(EDIT, SPEC) { emptyList() }

      verdict shouldBeSameInstanceAs capable
      filmstrip.planned shouldHaveSize 1
    }

  @Test
  fun aDegradedSecondPlanIsTheOneReturned() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val degraded = Verdict.Degraded(capable.plan, listOf(DROPPED))
      val filmstrip = Scripted(real) { call, _ -> if (call == 0) capable else degraded }

      val verdict = filmstrip.plan(EDIT, SPEC) { listOf(BOTTOM) }

      verdict shouldBeSameInstanceAs degraded
    }

  @Test
  fun aBakeThatCannotRunIsARefusalCarryingItsMessage() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }

      val verdict = filmstrip.plan(EDIT, SPEC) { error(NO_STAGE) }.shouldBeInstanceOf<Verdict.Incapable>()

      verdict.reasons shouldContainExactly listOf(FilmstripError.OverlayBakeFailed(Reason.Unknown, NO_STAGE))
      verdict.withoutUnsupported.shouldBeNull()
      filmstrip.planned shouldHaveSize 1
      heard.shouldBeEmpty()
    }

  @Test
  fun aBakerThatSaysWhyItFailedPutsTheReasonOnTheRefusal() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }
      val left = OverlayBakeException(Reason.LeftComposition, NO_STAGE)
      val refused = listOf(FilmstripError.OverlayBakeFailed(Reason.LeftComposition, NO_STAGE))

      val verdict = filmstrip.plan(EDIT, SPEC, overlays = { throw left }).shouldBeInstanceOf<Verdict.Incapable>()
      val statuses = filmstrip.export(EDIT, SPEC, SINK, overlays = { throw left }).toList()

      verdict.reasons shouldContainExactly refused
      statuses.single().shouldBeInstanceOf<ExportStatus.Failure>().reasons shouldContainExactly refused
    }

  @Test
  fun aBakeThatFailsWithNoMessageIsARefusalWithOne() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }

      val verdict =
        filmstrip.plan(EDIT, SPEC) { throw IllegalStateException() }.shouldBeInstanceOf<Verdict.Incapable>()

      verdict.reasons.single().message shouldBe "The overlays could not be baked."
    }

  @Test
  fun aFailedBakeOnAFallbacksFrameKeepsTheFirstReasonsAhead() =
    runTest {
      val small = real.plan(SMALL_EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val first = Verdict.Incapable(listOf(NO_HEVC), Verdict.Degraded(small.plan, listOf(DROPPED)))
      val filmstrip = Scripted(real) { _, _ -> first }

      val verdict = filmstrip.plan(EDIT, SPEC) { error(NO_STAGE) }.shouldBeInstanceOf<Verdict.Incapable>()

      verdict.reasons shouldContainExactly listOf(NO_HEVC, FilmstripError.OverlayBakeFailed(Reason.Unknown, NO_STAGE))
      verdict.withoutUnsupported.shouldBeNull()
    }

  @Test
  fun aBakerThatThrowsAnythingButACancellationIsARefusal() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }
      val refused = listOf(FilmstripError.OverlayBakeFailed(Reason.Unknown, NO_STAGE))

      val verdict =
        filmstrip
          .plan(EDIT, SPEC, overlays = { throw IllegalArgumentException(NO_STAGE) })
          .shouldBeInstanceOf<Verdict.Incapable>()
      val statuses = filmstrip.export(EDIT, SPEC, SINK, overlays = { throw IOException(NO_STAGE) }).toList()

      verdict.reasons shouldContainExactly refused
      statuses.single().shouldBeInstanceOf<ExportStatus.Failure>().reasons shouldContainExactly refused
      filmstrip.exported.shouldBeEmpty()
    }

  @Test
  fun cancellingDuringTheBakeGivesNoVerdict() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }
      val baking = CompletableDeferred<Unit>()
      var verdict: Verdict? = null

      val job =
        launch {
          verdict =
            filmstrip.plan(EDIT, SPEC) {
              baking.complete(Unit)
              awaitCancellation()
            }
        }
      baking.await()
      job.cancelAndJoin()

      verdict.shouldBeNull()
      filmstrip.planned shouldHaveSize 1
    }

  @Test
  fun cancellingAnExportDuringTheBakeGivesNoFailure() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }
      val baking = CompletableDeferred<Unit>()
      val statuses = mutableListOf<ExportStatus>()

      val job =
        launch {
          filmstrip
            .export(EDIT, SPEC, SINK) {
              baking.complete(Unit)
              awaitCancellation()
            }.collect { statuses += it }
        }
      baking.await()
      job.cancelAndJoin()

      statuses.shouldBeEmpty()
      filmstrip.exported.shouldBeEmpty()
      heard.shouldBeEmpty()
    }

  @Test
  fun anExportPlansAndBakesNothingUntilItIsCollected() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }
      var bakes = 0

      filmstrip.export(EDIT, SPEC, SINK) {
        bakes++
        listOf(BOTTOM)
      }

      bakes shouldBe 0
      filmstrip.planned.shouldBeEmpty()
      filmstrip.exported.shouldBeEmpty()
    }

  @Test
  fun anExportTheDeviceCannotRunNeverAsksTheBaker() =
    runTest {
      val small = real.plan(SMALL_EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val incapable = Verdict.Incapable(listOf(NO_HEVC), Verdict.Degraded(small.plan, listOf(DROPPED)))
      val refused = ExportStatus.Failure(NO_HEVC)
      val filmstrip = Scripted(real, flowOf(refused)) { _, _ -> incapable }
      var bakes = 0

      val statuses =
        filmstrip
          .export(EDIT, SPEC, SINK) {
            bakes++
            listOf(BOTTOM)
          }.toList()

      bakes shouldBe 0
      filmstrip.exported.single() shouldBeSameInstanceAs EDIT
      statuses shouldContainExactly listOf(refused)
    }

  @Test
  fun aDegradedExportCarriesTheEditsEffectsThenTheBakedOnesInOrder() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val degraded = Verdict.Degraded(capable.plan, listOf(DROPPED))
      val run = listOf(ExportStatus.Adjusted(listOf(DROPPED)), ExportStatus.Started, ExportStatus.Failure(NO_HEVC))
      val filmstrip = Scripted(real, flowOf(*run.toTypedArray())) { _, _ -> degraded }
      val edit = EDIT.withEffects(listOf(OWN))
      val asked = mutableListOf<Size>()

      val statuses =
        filmstrip
          .export(edit, SPEC, SINK) { output ->
            asked += output
            listOf(BOTTOM, TOP)
          }.toList()

      asked shouldContainExactly listOf(OUTPUT)
      filmstrip.exported.single().effects shouldContainExactly listOf(OWN, BOTTOM, TOP)
      statuses shouldContainExactly run
      heard.shouldBeEmpty()
    }

  @Test
  fun anExportWithAnEmptyBakeRunsTheEditUnchanged() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real, flowOf(ExportStatus.Started)) { _, _ -> capable }

      val statuses = filmstrip.export(EDIT, SPEC, SINK) { emptyList() }.toList()

      filmstrip.exported.single() shouldBeSameInstanceAs EDIT
      statuses shouldContainExactly listOf(ExportStatus.Started)
    }

  @Test
  fun anExportWhoseBakeCannotRunFailsAfterTellingTheListener() =
    runTest {
      val capable = real.plan(EDIT, SPEC).shouldBeInstanceOf<Verdict.Capable>()
      val filmstrip = Scripted(real) { _, _ -> capable }

      filmstrip.export(EDIT, SPEC, SINK) { error(NO_STAGE) }.collect { status ->
        heard += "status ${status.shouldBeInstanceOf<ExportStatus.Failure>().reasons}"
      }

      heard shouldContainExactly
        listOf(
          "report OverlayBakeFailed",
          "status ${listOf(FilmstripError.OverlayBakeFailed(Reason.Unknown, NO_STAGE))}",
        )
      filmstrip.exported.shouldBeEmpty()
    }

  @Test
  fun anExportWithNoBackendNamesExportAndNeverAsksTheBaker() =
    runTest {
      val filmstrip = Filmstrip { autoRegister(false) }
      var bakes = 0

      val statuses =
        filmstrip
          .export(EDIT, SPEC, SINK) {
            bakes++
            listOf(BOTTOM)
          }.toList()

      val error = statuses.single().shouldBeInstanceOf<ExportStatus.Failure>().error
      error.shouldBeInstanceOf<FilmstripError.BackendMissing>()
      error.message shouldContain "`export`"
      error.message shouldNotContain "`plan`"
      bakes shouldBe 0
    }

  // Answers each plan from [answer], given how many plans came before it, and each one-shot export with [run]. It
  // keeps what it was asked to plan and to export, and never reaches an engine's export.
  private class Scripted(
    real: Filmstrip,
    private val run: Flow<ExportStatus> = emptyFlow(),
    private val answer: suspend (Int, Composition) -> Verdict,
  ) : Filmstrip by real {
    val planned = mutableListOf<Composition>()
    val exported = mutableListOf<Composition>()

    override suspend fun plan(
      composition: Composition,
      spec: ExportSpec,
    ): Verdict {
      planned += composition
      return answer(planned.size - 1, composition)
    }

    override fun export(
      composition: Composition,
      spec: ExportSpec,
      to: MediaSink,
    ): Flow<ExportStatus> {
      exported += composition
      return run
    }
  }

  private companion object {
    val OUTPUT = Size(640, 360)
    val SPEC = ExportSpec()
    val EDIT =
      compositionOf {
        solid(GREY, 1.seconds)
        frame(OutputFrame.Fixed(OUTPUT))
      }
    val SMALL = Size(320, 180)
    val SMALL_EDIT =
      compositionOf {
        solid(GREY, 1.seconds)
        frame(OutputFrame.Fixed(SMALL))
      }
    val OWN = picture(0.2f)
    val BOTTOM = picture(0.4f)
    val TOP = picture(0.6f)
    val DROPPED = Adjustment(AdjustmentKind.EffectDropped, "a blur", "nothing", "The blur was left out.")
    val NO_HEVC = FilmstripError.NoEncoder(VideoCodec.Hevc, "No HEVC encoder.")
    val SINK: MediaSink = MediaSink.of("/tmp/filmstrip-overlay-export-never-written.mp4")
    const val GREY = 0xFF808080.toInt()

    fun picture(at: Float): ImageOverlay =
      ImageOverlay(ImageSource.ofBytes(byteArrayOf(1)), OverlayPosition.At(Anchor(at, at)))
  }
}
