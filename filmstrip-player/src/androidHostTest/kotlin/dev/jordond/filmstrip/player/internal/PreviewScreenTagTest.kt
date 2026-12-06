package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.media3RouteLimit
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.test.Test

@ExperimentalApi
class PreviewScreenTagTest {
  @Test
  fun `an SDR picture goes to the screen tagged sRGB full range`() {
    val shown = screenFormatOf(formatOf(ColorInfo.SDR_BT709_LIMITED))

    shown.colorInfo shouldBe ColorInfo.SRGB_BT709_FULL
  }

  @Test
  fun `a picture with no colour goes to the screen tagged sRGB full range`() {
    val shown = screenFormatOf(formatOf(null))

    shown.colorInfo shouldBe ColorInfo.SRGB_BT709_FULL
  }

  @Test
  fun `the rest of the format reaches the screen unchanged`() {
    val shown = screenFormatOf(formatOf(ColorInfo.SDR_BT709_LIMITED))

    shown.width shouldBe WIDTH
    shown.height shouldBe HEIGHT
    shown.sampleMimeType shouldBe MIME
  }

  @Test
  fun `a kept HLG picture keeps its own tag`() {
    val hlg =
      formatOf(
        ColorInfo
          .Builder()
          .setColorSpace(C.COLOR_SPACE_BT2020)
          .setColorRange(C.COLOR_RANGE_LIMITED)
          .setColorTransfer(C.COLOR_TRANSFER_HLG)
          .build(),
      )

    screenFormatOf(hlg) shouldBeSameInstanceAs hlg
  }

  @Test
  fun `a fixed two input route puts a surface view on the route`() {
    val forced = Media3RoutePicker.Fixed(Media3Route.TwoInput)

    previewRouteOf(forced, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, ROUTE_SDK) shouldBe Media3Route.TwoInput
    previewRouteRefusal(forced, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, true, ROUTE_SDK).shouldBeNull()
  }

  @Test
  fun `a fixed two input route is refused on a texture view`() {
    assertRefusedOnTheRoute(RouteGrade.Sdr, PreviewTargetKind.TextureView)
  }

  @Test
  fun `a fixed two input route is refused on kept PQ`() {
    assertRefusedOnTheRoute(RouteGrade.KeptPq, PreviewTargetKind.SurfaceView)
  }

  @Test
  fun `a fixed single input route keeps a surface view off the route`() {
    val forced = Media3RoutePicker.Fixed(Media3Route.Single)

    previewRouteOf(forced, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, ROUTE_SDK) shouldBe Media3Route.Single
  }

  private fun assertRefusedOnTheRoute(
    grade: RouteGrade,
    target: PreviewTargetKind,
  ) {
    val forced = Media3RoutePicker.Fixed(Media3Route.TwoInput)
    val limit = media3RouteLimit(ROUTE_SDK, grade, target, surfacelessGl = { true }).shouldNotBeNull()

    previewRouteOf(forced, grade, target, ROUTE_SDK) shouldBe Media3Route.TwoInput
    listOf(true, false).forEach { mixes ->
      previewRouteRefusal(forced, grade, target, mixes, ROUTE_SDK) shouldBe limit
    }
  }

  private fun formatOf(color: ColorInfo?): Format =
    Format
      .Builder()
      .setSampleMimeType(MIME)
      .setWidth(WIDTH)
      .setHeight(HEIGHT)
      .setColorInfo(color)
      .build()

  private companion object {
    const val WIDTH = 640
    const val HEIGHT = 360
    const val MIME = "video/raw"
    const val ROUTE_SDK = 36
  }
}
