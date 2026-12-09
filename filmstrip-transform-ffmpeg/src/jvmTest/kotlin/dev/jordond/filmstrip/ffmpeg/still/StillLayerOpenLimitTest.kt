package dev.jordond.filmstrip.ffmpeg.still

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.ffmpeg.CATALOGUE_FILTERS
import dev.jordond.filmstrip.ffmpeg.PlannerCase
import dev.jordond.filmstrip.ffmpeg.internal.picture.FFMPEG_ALL_INPUTS_OPEN_LIMIT
import dev.jordond.filmstrip.ffmpeg.internal.picture.allInputsOpenRefusal
import dev.jordond.filmstrip.ffmpeg.internal.picture.heldOpenSizes
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class StillLayerOpenLimitTest : PlannerCase() {
  private val primary = MediaSource.Image(ImageSource.ofBytes(OrientedPictures.png()), 2.seconds)
  private val layer = MediaSource.Image(ImageSource.ofBytes(OrientedPictures.png()), 3.seconds)
  private val tools = toolchain(CATALOGUE_FILTERS + setOf("blend", "loop", "sidedata"))

  private val known =
    infos +
      listOf(
        primary,
        layer,
      ).associateWith { imageMediaInfoOf(Size(640, 480), EXIF_ORIENTATION_NORMAL, "png", 2.seconds) }

  private val crop = listOf<EffectSpec>(Crop(AspectRatio.Square, Fit.Contain))

  private val edit =
    Composition(
      listOf(
        Track(listOf(Clip(primary, effects = crop))),
        Track(listOf(Clip(layer, effects = crop)), placement = LayerPlacement(NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f))),
      ),
    )

  @Test
  fun `a still primary and a still layer are held open together against the one ceiling`() {
    val asks = planner(tools).stillAsksOf(edit, Ask(ExportSpec(), device(), known, undecodable = emptyMap()))
    asks shouldHaveSize 2
    val each = Size(EDGE, EDGE)
    (each.width.toLong() * each.height * TEXEL_BYTES < PICTURE_PEAK_CEILING) shouldBe true

    allInputsOpenRefusal(heldOpenSizes(asks.take(1)) { each }).shouldBeNull()
    allInputsOpenRefusal(heldOpenSizes(asks.drop(1)) { each }).shouldBeNull()
    allInputsOpenRefusal(heldOpenSizes(asks) { each }).shouldNotBeNull().message shouldBe FFMPEG_ALL_INPUTS_OPEN_LIMIT
  }

  private companion object {
    const val EDGE = 12_000
    const val TEXEL_BYTES = 4
  }
}
