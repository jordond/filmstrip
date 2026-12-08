package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.KeyAsk
import dev.jordond.filmstrip.transform.internal.layerWeightOf
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.PREVIEW_LOOK_AHEAD
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
class BrowserLayerPreviewMediaTest : BrowserPreviewCase() {
  @Test
  fun aLayerDrawsOverThePrimaryOnlyInsideItsSlots() =
    runTest {
      val composition = layered(primary(), panel(LAYER_FRAMES), start = slotTime(LAYER_SLOT))

      withPreview(composition) { preview ->
        preview.centreAt(LAYER_SLOT - 1) shouldBeNear UNDER
        preview.centreAt(LAYER_SLOT + 1) shouldBeNear OVER
        preview.centreAt(LAYER_SLOT + LAYER_FRAMES + 1) shouldBeNear UNDER
      }
    }

  @Test
  fun aLayerOutlastingThePrimaryMovesOnOverItsHeldLastFrame() =
    runTest {
      val composition = layered(primary(), moving(LONG_FRAMES))

      withPreview(composition) { preview ->
        listOf(HELD_SLOT, HELD_SLOT + 2).forEach { slot ->
          val frame = preview.frameAt(slotTime(slot)).shouldNotBeNull()
          withClue("the layer at held slot $slot") { frame.at(CENTRE, CENTRE) shouldBeNear movingColour(slot) }
          withClue("the held primary at slot $slot") { frame.at(CORNER, CORNER) shouldBeNear UNDER }
        }
      }
    }

  @Test
  fun aLayeredPreviewReadsThePrimarysSyncSampleAndTheLayerShowsThatSlot() =
    runTest {
      val primary = primary(keyFrameSeconds = SPARSE_KEYS)
      val composition = layered(primary, moving(PRIMARY_FRAMES))
      val ask = KeyAsk(slotTime(SEEK_SLOT), Duration.ZERO, slotTime(SEEK_SLOT))

      val alone = withPreview(compositionOf(primary)) { it.syncNeighbours(primary, ask) }
      withPreview(composition) { preview ->
        val key =
          preview
            .syncNeighbours(primary, ask)
            .shouldNotBeNull()
            .before
            .shouldNotBeNull()
        key shouldBe alone.shouldNotBeNull().before
        key shouldBe slotTime(KEY_SLOT)
        preview.frameAt(key).shouldNotBeNull().at(CENTRE, CENTRE) shouldBeNear movingColour(KEY_SLOT)
      }
    }

  @Test
  fun theLookAheadHoldsOneBoundedWindowForTheLayer() =
    runTest {
      val primary = primary()
      val alone = withPreview(compositionOf(primary)) { it.filledFrom(Duration.ZERO) }
      val layered = withPreview(layered(primary, moving(PRIMARY_FRAMES))) { it.filledFrom(Duration.ZERO) }

      alone shouldBe PREVIEW_LOOK_AHEAD
      layered shouldBe 2 * PREVIEW_LOOK_AHEAD
    }

  @Test
  fun aLayerStartingInsideTheLookAheadIsDecodedAheadAndOneBeyondItIsNot() =
    runTest {
      val primary = primary()
      val near = layered(primary, panel(LAYER_FRAMES), start = slotTime(LAYER_SLOT))
      val far = layered(primary, panel(LAYER_FRAMES), start = slotTime(PREVIEW_LOOK_AHEAD + 2))

      withPreview(near) { it.filledFrom(Duration.ZERO) } shouldBe PREVIEW_LOOK_AHEAD + LAYER_FRAMES
      withPreview(far) { it.filledFrom(Duration.ZERO) } shouldBe PREVIEW_LOOK_AHEAD
    }

  @Test
  fun everyDecodedLayerFrameIsClosedOnAFlush() =
    runTest {
      withPreview(layered(primary(), moving(PRIMARY_FRAMES))) { preview ->
        preview.fillAhead(Duration.ZERO)
        preview.frameAt(slotTime(SEEK_SLOT)).shouldNotBeNull()
        withClue("the look-ahead decoded nothing") { (preview.openedFrames > PREVIEW_LOOK_AHEAD) shouldBe true }

        preview.flush()

        preview.buffered shouldBe 0
        preview.closedFrames shouldBe preview.openedFrames
      }
    }

  @Test
  fun anOpacitySwapRedrawsThroughZeroWithoutOpeningASampler() =
    runTest {
      val primary = primary()
      val panel = panel(PRIMARY_FRAMES)
      val first = layered(primary, panel, opacity = 1f)

      withPreview(first) { preview ->
        preview.centreAt(MIDDLE_SLOT) shouldBeNear OVER
        val samplers = preview.readbackSamplerCount

        listOf(HALF, 0f, HALF).forEach { opacity ->
          val next = layered(primary, panel, opacity = opacity)
          withClue("the swap to $opacity") { preview.updateParameters(resolve(next), next) shouldBe true }
          withClue("opacity $opacity") {
            preview.centreAt(MIDDLE_SLOT) shouldBeNear dissolvedRgb(UNDER, OVER, layerWeightOf(opacity))
          }
        }
        preview.readbackSamplerCount shouldBe samplers
      }
    }

  @Test
  fun aSwapThatAddsOrDropsALayerIsRefused() =
    runTest {
      val primary = primary()
      val one = layered(primary, panel(PRIMARY_FRAMES))
      val two =
        Composition(
          tracks = one.tracks + Track(listOf(Clip(panel(PRIMARY_FRAMES))), placement = LayerPlacement(NARROW)),
          audio = AudioSpec.Remove,
        )

      withPreview(one) { preview ->
        preview.updateParameters(resolve(two), two) shouldBe false
        preview.updateParameters(resolve(compositionOf(primary)), compositionOf(primary)) shouldBe false
      }
    }

  private suspend fun <T> withPreview(
    composition: Composition,
    use: suspend (BrowserPreview) -> T,
  ): T {
    val preview = previewOf(composition)
    try {
      return use(preview)
    } finally {
      preview.release()
    }
  }

  private suspend fun BrowserPreview.filledFrom(position: Duration): Int {
    fillAhead(position)
    return buffered
  }

  private suspend fun BrowserPreview.centreAt(slot: Int): Rgb =
    frameAt(slotTime(slot)).shouldNotBeNull().at(CENTRE, CENTRE)

  private infix fun Rgb.shouldBeNear(expected: Rgb) {
    withClue("read $this where $expected was expected") { isNear(expected, DECODE) shouldBe true }
  }

  private suspend fun primary(keyFrameSeconds: Double = DENSE_KEYS): MediaSource =
    MediaSource.ofBytes(makeClip(SIDE, SIDE, PRIMARY_FRAMES, RATE, keyFrameSeconds) { _, _ -> UNDER })

  private suspend fun panel(frames: Int): MediaSource =
    MediaSource.ofBytes(makeClip(SIDE, SIDE, frames, RATE) { _, _ -> OVER })

  private suspend fun moving(frames: Int): MediaSource =
    MediaSource.ofBytes(makeClip(SIDE, SIDE, frames, RATE) { index, _ -> movingColour(index) })

  private fun layered(
    primary: MediaSource,
    layer: MediaSource,
    start: Duration = Duration.ZERO,
    opacity: Float = 1f,
  ): Composition =
    Composition(
      tracks =
        listOf(
          Track(listOf(Clip(primary))),
          Track(listOf(Clip(layer)), start = start, placement = LayerPlacement(WIDE, opacity)),
        ),
      audio = AudioSpec.Remove,
    )

  private fun slotTime(slot: Int): Duration = (slot * MILLIS_PER_SLOT).milliseconds

  private companion object {
    val RATE = FrameRate.of(25)
    val UNDER = Rgb(60, 100, 160)
    val OVER = Rgb(200, 160, 60)
    val WIDE = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
    val NARROW = NormalizedRect(0.5f, 0.375f, 0.75f, 0.625f)
    const val SIDE = 64
    const val PRIMARY_FRAMES = 40
    const val LAYER_FRAMES = 8
    const val LONG_FRAMES = 50
    const val LAYER_SLOT = 6
    const val MIDDLE_SLOT = 10
    const val HELD_SLOT = 44
    const val SEEK_SLOT = 15
    const val KEY_SLOT = 10
    const val MILLIS_PER_SLOT = 40
    const val CENTRE = 0.5
    const val CORNER = 0.05
    const val HALF = 0.5f
    const val DENSE_KEYS = 1.0
    const val SPARSE_KEYS = 0.4
    const val DECODE = 4

    fun movingColour(index: Int): Rgb = Rgb(220 - 4 * index, 40 + 4 * index, 90)
  }
}
