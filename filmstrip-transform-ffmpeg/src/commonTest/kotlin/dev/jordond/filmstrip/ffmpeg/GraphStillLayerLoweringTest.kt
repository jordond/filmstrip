package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ReadStill
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.EXIF_ORIENTATION_NORMAL
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.imageMediaInfoOf
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.test.OrientedPictures
import dev.jordond.filmstrip.transform.internal.negotiation.Ask
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class GraphStillLayerLoweringTest : PlannerCase() {
  private val photo = MediaSource.Image(ImageSource.ofBytes(OrientedPictures.png()), 2.seconds)
  private val other = MediaSource.Image(ImageSource.ofBytes(OrientedPictures.png()), 3.seconds)
  private val bed = MediaSource.Image(ImageSource.ofBytes(OrientedPictures.png()), 4.seconds)
  private val tools = toolchain(CATALOGUE_FILTERS + setOf("blend", "loop", "sidedata"))

  private val known: Map<MediaSource, MediaInfo> =
    infos +
      listOf(
        photo,
        other,
        bed,
      ).associateWith { imageMediaInfoOf(Size(640, 480), EXIF_ORIENTATION_NORMAL, "png", 2.seconds) }

  private fun over(vararg stills: Clip): Composition =
    Composition(
      listOf(Track(listOf(Clip(landscape))), Track(stills.toList(), placement = LayerPlacement(RECT, opacity = 0.5f))),
    )

  private fun lowered(composition: Composition): Invocation {
    val ask = Ask(ExportSpec(), device(), known, undecodable = emptyMap())
    val stills =
      planner(tools).stillAsksOf(composition, ask).associateWith {
        ReadStill(ImageSource.ofBytes(OrientedPictures.png()), it.fit ?: Size(640, 480), PictureOrientation.Normal)
      }
    val lowering = planner(tools).lower(composition, ask, stills = stills)
    withClue("refused: ${lowering.verdict}") { (lowering.verdict is Verdict.Incapable) shouldBe false }
    return lowering.graph.shouldNotBeNull()
  }

  private fun pathsOf(invocation: Invocation): List<String> = invocation.inputs.indices.map { "/scratch/input-$it" }

  @Test
  fun `a still layer opens as an image at the output rate with no loop flag`() {
    val invocation = lowered(over(Clip(photo)))

    invocation.inputs.filter { it.source is InputSource.OfImage } shouldHaveSize 1
    val command = invocation.arguments(tools, FfmpegConfig(), pathsOf(invocation), emptyList(), "/out.mp4")
    command shouldContain "-noautorotate"
    command shouldContain "-framerate"
    command shouldNotContain "-loop"
  }

  @Test
  fun `a still layer branch holds the prelude and a preview inside it seeks no still`() {
    val invocation = lowered(over(Clip(photo)))

    invocation.filterGraph shouldContain "loop=loop=-1:size=1:start=0"
    invocation.filterGraph shouldContain "sidedata=mode=delete:type=DISPLAYMATRIX"
    invocation.filterGraph shouldContain "trim=end="
    invocation.seeks.none {
      it.input ==
        invocation.inputs.indexOfFirst { input ->
          input.source is InputSource.OfImage
        }
    } shouldBe
      true
    val preview =
      invocation.previewArguments(tools, FfmpegConfig(), pathsOf(invocation), emptyList(), 1.seconds)
    preview shouldNotContain "-ss"
  }

  @Test
  fun `two clips of one image at different fits are two inputs`() {
    val plain = Clip(photo)
    val cropped = Clip(photo, effects = listOf<EffectSpec>(Crop(AspectRatio.Square, Fit.Contain)))

    val invocation = lowered(over(plain, cropped))

    invocation.inputs.filter { it.source is InputSource.OfImage } shouldHaveSize 2
  }

  @Test
  fun `a still on an audio track beside a still layer opens no input of its own`() {
    val composition =
      Composition(
        listOf(
          Track(listOf(Clip(landscape))),
          Track(listOf(Clip(photo)), placement = LayerPlacement(RECT)),
          Track(listOf(Clip(bed)), content = TrackContent.Audio),
        ),
      )

    lowered(composition).inputs.filter { it.source is InputSource.OfImage } shouldHaveSize 1
  }

  @Test
  fun `a stored size still on a layer is asked whole beside the primary's`() {
    val crop = listOf<EffectSpec>(Crop(AspectRatio.Square, Fit.Contain))
    val composition =
      Composition(
        listOf(
          Track(listOf(Clip(photo, effects = crop))),
          Track(listOf(Clip(other, effects = crop)), placement = LayerPlacement(RECT)),
        ),
      )
    val ask = Ask(ExportSpec(), device(), known, undecodable = emptyMap())

    val asks = planner(tools).stillAsksOf(composition, ask)

    asks.map { it.source } shouldBe listOf(photo, other)
    asks.map { it.fit } shouldBe listOf(null, null)
  }

  private companion object {
    val RECT = NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f)
  }
}
