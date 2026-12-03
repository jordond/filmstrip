package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.applyTo
import dev.jordond.filmstrip.effects.geometry.crop
import dev.jordond.filmstrip.effects.geometry.retainedRect
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.transform.internal.geometry.placementOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class AppleFramePlacementHardwareTest : ApplePlacementCase() {
  @Test
  fun `a clip crop to a frame that is not whole is written at the planned size`() =
    runTest(timeout = TIMEOUT) {
      val crop = Crop(AspectRatio(CUT_WIDE, CUT_HIGH))
      val source = Size(640, 360)
      val cut = crop.retainedRect(source).applyTo(source)
      withClue("the cut has to be a whole pixel short of a fraction for this to tell") {
        cut shouldBe Size(source.width, source.height - 1)
      }

      val (path, plan) =
        exported(
          compositionOf {
            clip(MediaSource.ofPath(fixture(LANDSCAPE))) {
              trim(0.seconds, 1.seconds)
              effects { add(crop) }
            }
          },
          temporaryPath("odd-cut"),
          ExportSpec(videoRate = VideoRate.Fixed(COLOR_READ_BITRATE)),
        )

      val written = frameOf(path)
      withClue("planned ${plan.output.size}, cut $cut, written ${written.width}x${written.height}") {
        Size(written.width, written.height) shouldBe plan.output.size
      }
      remove(path)
    }

  @Test
  fun `a canvas crop and a scale write the frame of the aspect whichever clip comes first`() =
    runTest(timeout = TIMEOUT) {
      for (aspect in listOf(AspectRatio(4, 3), AspectRatio(9, 16))) {
        val plans = mutableListOf<Size>()
        for (order in listOf(listOf(LANDSCAPE, PORTRAIT), listOf(PORTRAIT, LANDSCAPE))) {
          val stages = listOf(Crop(aspect, Fit.Contain), Scale(FRAME_HEIGHT))
          val (path, plan) =
            exported(
              compositionOf {
                order.forEach { name -> clip(MediaSource.ofPath(fixture(name))) { trim(0.seconds, 1.seconds) } }
                effects { stages.forEach { add(it) } }
                fill(Fill.Solid(ArgbColor(SLATE.toArgb())))
              },
              temporaryPath("canvas-frame"),
              ExportSpec(videoRate = VideoRate.Fixed(COLOR_READ_BITRATE)),
            )
          val first = (filmstrip.probe(MediaSource.ofPath(fixture(order.first()))) as ProbeResult.Success).info.video!!
          val content = placementOf(first.displaySize, listOf(emptyList(), stages), plan.output.size).drawnRect

          val written = frameOf(path)
          withClue("$aspect from $order: planned ${plan.output.size}, written ${written.width}x${written.height}") {
            Size(written.width, written.height) shouldBe plan.output.size
          }
          assertEdges("$aspect from $order", written, content)
          plans += plan.output.size
          remove(path)
        }
        withClue("$aspect over both orders planned $plans") { plans.toSet().size shouldBe 1 }
      }
    }

  private fun assertEdges(
    name: String,
    frame: FrameProbe,
    content: NormalizedRect,
  ) {
    val halfX = 0.5f / frame.width
    val halfY = 0.5f / frame.height
    val edges =
      listOf(
        Triple("first row", content.top * frame.height, frame.at(0.5f, halfY)),
        Triple("last row", (1 - content.bottom) * frame.height, frame.at(0.5f, 1 - halfY)),
        Triple("first column", content.left * frame.width, frame.at(halfX, 0.5f)),
        Triple("last column", (1 - content.right) * frame.width, frame.at(1 - halfX, 0.5f)),
      )
    for ((edge, barPixels, read) in edges) {
      withClue("$name, $edge read $read with a bar of $barPixels pixels") {
        when {
          barPixels >= BAR_PIXELS -> isSlate(read).shouldBeTrue()
          barPixels < REACHED_PIXELS -> isSlate(read).shouldBeFalse()
        }
      }
    }
  }

  private companion object {
    const val CUT_WIDE = 641
    const val CUT_HIGH = 360
  }
}
