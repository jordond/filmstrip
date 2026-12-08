package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media3.internal.route.MEDIA3_SURFACE_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class PreviewRouteRefusalTest {
  @Test
  fun `a texture view preview of two pictures is refused at every level`() {
    listOf(28, 29, 33, 36).forEach { level ->
      previewRouteRefusal(
        Media3RoutePicker.Device,
        RouteGrade.Sdr,
        PreviewTargetKind.TextureView,
        drawsTwoPictures = true,
        sdkInt = level,
      ) shouldBe
        MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a raw surface preview of two pictures is refused at every level`() {
    listOf(28, 29, 33, 36).forEach { level ->
      previewRouteRefusal(
        Media3RoutePicker.Device,
        RouteGrade.Sdr,
        PreviewTargetKind.Surface,
        drawsTwoPictures = true,
        sdkInt = level,
      ) shouldBe
        MEDIA3_SURFACE_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a surface view preview of two pictures is drawn`() {
    listOf(28, 36).forEach { level ->
      previewRouteRefusal(
        Media3RoutePicker.Device,
        RouteGrade.Sdr,
        PreviewTargetKind.SurfaceView,
        true,
        level,
      ).shouldBeNull()
    }
  }

  @Test
  fun `a plan with one picture at a time is never refused for its target`() {
    PreviewTargetKind.entries.forEach { target ->
      previewRouteRefusal(
        Media3RoutePicker.Device,
        RouteGrade.Sdr,
        target,
        drawsTwoPictures = false,
        sdkInt = 36,
      ).shouldBeNull()
      previewRouteRefusal(
        Media3RoutePicker.Device,
        RouteGrade.KeptPq,
        target,
        drawsTwoPictures = false,
        sdkInt = 26,
      ).shouldBeNull()
    }
  }

  @Test
  fun `a fixed single route refuses two pictures for the one video input`() {
    val single = Media3RoutePicker.Fixed(Media3Route.Single)
    previewRouteRefusal(single, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, true, 36) shouldBe
      single.limit(36, RouteGrade.Sdr, PreviewTargetKind.SurfaceView) { true }
    previewRouteOf(single, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, 36) shouldBe Media3Route.Single
  }
}
