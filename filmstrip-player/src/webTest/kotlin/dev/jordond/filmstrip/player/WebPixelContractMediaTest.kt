package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.player.contract.PixelFixture
import dev.jordond.filmstrip.player.contract.PlayerPixelContractTest
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class WebPixelContractMediaTest : PlayerPixelContractTest() {
  override fun createEngine(scope: CoroutineScope): PlayerEngine =
    BrowserPlayerEngine(
      parent = scope,
      planner = BrowserPreviewPlanner(CONTRACT_COMPONENTS),
      config = PlayerConfig(),
      keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
    )

  override val fixture: PixelFixture =
    PixelFixture(
      composition = webFixtureComposition(listOf(Brightness(DIM))),
      parameterChanged = webFixtureComposition(listOf(Brightness(BRIGHT))),
      positions = PROBE_POSITIONS,
    )

  override suspend fun exportFrame(
    composition: Composition,
    position: Duration,
  ): TestFrame = webExportFrame(composition, position)

  override val minSsim: Double get() = encodedMinSsim()

  @Test
  fun aCaptionAndAFadingBadgePreviewTheWayTheyExport() =
    contractTest { scope ->
      val caption = TextOverlay(CAPTION)
      val badge = ImageOverlay(BADGE, Corner.TopEnd, animation = fade(inDuration = RAMP))
      val composition = webFixtureComposition(listOf(caption, badge))
      val span = TimeRange(Duration.ZERO, CLIP_LENGTH)
      val positions =
        listOf(RAMP / 4, RAMP * 3 / 4).map {
          outputSlotTime(outputSlotOf(it, FrameRate.of(FIXTURE_FRAME_RATE)), FrameRate.of(FIXTURE_FRAME_RATE))
        }

      val drawn = readbacks(scope, composition, positions)
      val bare = readbacks(scope, webFixtureComposition(listOf(caption)), positions)

      for ((preview, under) in drawn.zip(bare)) {
        under.presentationTime shouldBe preview.presentationTime
        val at = preview.presentationTime
        val rect = badge.placedOn(preview.size, BADGE_SIZE).rectOn(preview.size)
        val opacity = withClue("the badge is hidden at $at") { badge.frameAt(at, span).shouldNotBeNull() }.opacity
        withClue("$at is outside the ramp, at $opacity") { (opacity > 0f && opacity < 1f).shouldBeTrue() }

        val previewed = preview.asTestFrame()
        val expected = under.asTestFrame().around(rect).towards(Rgb.of(BADGE_COLOR.argb), opacity)
        assertReads(expected, previewed.around(rect), "the preview's badge at $at, $opacity opaque")

        val exported = exportFrame(composition, at)
        assertReads(
          previewed.around(rect),
          exported.around(rect),
          "the export's badge at $at",
          OverlayPixels.ENCODED_TOLERANCE,
        )
        assertFramesSimilar(
          expected = exported,
          actual = previewed,
          minPsnrDb = minPsnrDb,
          minSsim = minSsim,
          message = "the preview and the export disagree under the overlays at $at",
        )
      }
    }

  private suspend fun readbacks(
    scope: CoroutineScope,
    composition: Composition,
    positions: List<Duration>,
  ): List<ReadbackFrame> {
    val engine = createEngine(scope)
    var frames = emptyList<ReadbackFrame>()
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }
      frames = positions.map { engine.readback.awaitFrame(it) }
    }
    return frames
  }

  private companion object {
    const val DIM = 0.4f
    const val BRIGHT = 1.6f

    const val CAPTION = "Filmstrip"

    val RAMP = 1200.milliseconds
  }
}
