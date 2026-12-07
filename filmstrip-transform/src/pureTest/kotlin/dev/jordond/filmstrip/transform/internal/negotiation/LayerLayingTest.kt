package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.transform.internal.PlannerFixture
import dev.jordond.filmstrip.transform.internal.geometry.layerPlacementOf
import dev.jordond.filmstrip.transform.internal.geometry.layerRectOf
import dev.jordond.filmstrip.transform.internal.heldTail
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.layerSlotsOf
import dev.jordond.filmstrip.transform.internal.resolve.laysLike
import dev.jordond.filmstrip.transform.internal.resolve.showsFill
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LayerLayingTest {
  private val fixture = PlannerFixture()
  private val natural = Size(1920, 1080)
  private val rect = NormalizedRect(0.3f, 0.2f, 0.7f, 0.65f)

  @Test
  fun aLayerClipIsPlacedInsideItsRect() {
    val placement = LayerPlacement(rect, opacity = 0.4f)
    val resolved = layered(Track(listOf(fixture.clip(size = Size(1280, 720))), placement = placement))

    val layer = resolved.tracks[1]
    val laid = layer.layer.shouldNotBeNull()
    laid.rect shouldBe layerRectOf(placement, natural)
    laid.opacity shouldBe 0.4f
    val expected = layerPlacementOf(Size(1280, 720), listOf(emptyList()), laid.rect, natural)
    layer.clips
      .single()
      .placement.drawnRect shouldBe expected.drawnRect
    expected.drawnRect shouldNotBe NormalizedRect.Full
    resolved.tracks
      .first()
      .layer
      .shouldBeNull()
  }

  @Test
  fun compositionGeometryReachesThePrimaryAndNotTheLayer() {
    val edit =
      Composition(
        listOf(Track(listOf(fixture.clip())), Track(listOf(fixture.clip()), placement = LayerPlacement(rect))),
        effects = listOf(Crop(AspectRatio(4, 3)), Rotate(90)),
      )

    val resolved = fixture.resolve(edit)

    val primaryIds =
      resolved.tracks[0]
        .clips
        .single()
        .effects
        .map { it.specId }
    val layerIds =
      resolved.tracks[1]
        .clips
        .single()
        .effects
        .map { it.specId }
    primaryIds shouldContain EffectIds.CROP
    primaryIds shouldContain EffectIds.ROTATE
    layerIds shouldNotContain EffectIds.CROP
    layerIds shouldNotContain EffectIds.ROTATE
  }

  @Test
  fun aSolidOnAFourByThreeRectFillsIt() {
    val square = NormalizedRect(0.25f, 0.25f, 0.5f, 0.25f + 360f / 1080f)
    val resolved = layered(Track(listOf(fixture.solidClip()), placement = LayerPlacement(square)))

    val layer = resolved.tracks[1]
    val solid = layer.clips.single()
    solid.info.video
      .shouldNotBeNull()
      .displaySize shouldBe Size(480, 360)
    solid.placement.leavesBars shouldBe false
    solid.placement.drawnRect shouldBe layer.layer.shouldNotBeNull().rect
  }

  @Test
  fun aLayerNeverShowsTheFillOverACoveringPrimary() {
    listOf(
      Track(listOf(fixture.clip()), start = 1.seconds),
      Track(listOf(fixture.clip(size = Size(1080, 1080))), placement = LayerPlacement(rect)),
      Track(listOf(fixture.clip(hasAlpha = true))),
      Track(listOf(fixture.audioOnlyClip()), start = 1.seconds),
    ).forEach { second ->
      val edit = Composition(listOf(Track(listOf(fixture.clip())), second), fill = Fill.Blurred())

      val resolved = fixture.resolve(edit)

      resolved.showsFill shouldBe false
      resolved.fill shouldBe Fill.Black
    }
  }

  @Test
  fun layerSlotsSkipAClipWithNoPictureAndOpenAtTheTrackStart() {
    val start = 1_500.milliseconds
    val resolved =
      layered(Track(listOf(fixture.audioOnlyClip(2.seconds), fixture.clip(duration = 2.seconds)), start = start))
    val rate = resolved.output.frameRate
    val layer = resolved.tracks[1]

    layer.layerSlotsOf(rate) shouldBe listOf(outputSlotsOf(layer.clips[1].span, rate))

    val late = layered(Track(listOf(fixture.clip(duration = 2.seconds)), start = start)).tracks[1]
    late.layerSlotsOf(rate).single().first shouldBe outputSlotOf(start, rate)
  }

  @Test
  fun aLayerOutlastingThePrimaryHoldsThePrimary() {
    val edit =
      Composition(
        listOf(Track(listOf(fixture.clip(duration = 2.seconds))), Track(listOf(fixture.clip(duration = 4.seconds)))),
      )

    val resolved = fixture.resolve(edit)

    resolved.duration shouldBe 4.seconds
    resolved.heldTail.first shouldBe outputSlotOf(2.seconds, resolved.output.frameRate)
    resolved.heldTail.isEmpty() shouldBe false
  }

  @Test
  fun laysLikeComparesLayerPresenceAndNotOpacity() {
    val primary = fixture.clip()
    val second = fixture.clip()

    fun plan(track: Track) = fixture.resolve(Composition(listOf(Track(listOf(primary)), track)))

    val bed = plan(Track(listOf(second), content = TrackContent.Audio))
    val layer = plan(Track(listOf(second), placement = LayerPlacement(rect, opacity = 0.5f)))
    val hidden = plan(Track(listOf(second), placement = LayerPlacement(rect, opacity = 0f)))

    bed.laysLike(layer) shouldBe false
    layer.laysLike(hidden) shouldBe true
  }

  private fun layered(layer: Track): ResolvedComposition =
    fixture.resolve(Composition(listOf(Track(listOf(fixture.clip())), layer)))
}
