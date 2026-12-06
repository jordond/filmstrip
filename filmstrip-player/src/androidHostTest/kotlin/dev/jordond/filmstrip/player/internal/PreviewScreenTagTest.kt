package dev.jordond.filmstrip.player.internal

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.media3RouteOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.test.AfterTest
import kotlin.test.Test

@ExperimentalApi
class PreviewScreenTagTest {
  @AfterTest
  fun unforce() {
    ForcedPreviewRoute.route = null
  }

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
  fun `a forced two input route puts a surface view on the route`() {
    ForcedPreviewRoute.route = Media3Route.TwoInput

    previewRouteOf(RouteGrade.Sdr, PreviewTargetKind.SurfaceView, ROUTE_SDK) shouldBe Media3Route.TwoInput
  }

  @Test
  fun `a forced two input route leaves a texture view on the single input graph`() {
    ForcedPreviewRoute.route = Media3Route.TwoInput

    previewRouteOf(RouteGrade.Sdr, PreviewTargetKind.TextureView, ROUTE_SDK) shouldBe
      media3RouteOf(ROUTE_SDK, RouteGrade.Sdr, PreviewTargetKind.TextureView, surfacelessGl = { true })
  }

  @Test
  fun `a forced two input route leaves kept PQ on the single input graph`() {
    ForcedPreviewRoute.route = Media3Route.TwoInput

    previewRouteOf(RouteGrade.KeptPq, PreviewTargetKind.SurfaceView, ROUTE_SDK) shouldBe
      media3RouteOf(ROUTE_SDK, RouteGrade.KeptPq, PreviewTargetKind.SurfaceView, surfacelessGl = { true })
  }

  @Test
  fun `a forced single input route keeps a surface view off the route`() {
    ForcedPreviewRoute.route = Media3Route.Single

    previewRouteOf(RouteGrade.Sdr, PreviewTargetKind.SurfaceView, ROUTE_SDK) shouldBe Media3Route.Single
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
