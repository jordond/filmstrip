package dev.jordond.filmstrip.player.internal

import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.AfterTest
import kotlin.test.Test

class PreviewRouteRefusalTest {
  @AfterTest
  fun releaseTheRoute() {
    ForcedPreviewRoute.route = null
  }

  @Test
  fun `a texture view preview of two clips mixing is refused at every level`() {
    listOf(28, 29, 33, 36).forEach { level ->
      previewRouteRefusal(RouteGrade.Sdr, PreviewTargetKind.TextureView, mixesTwoClips = true, sdkInt = level) shouldBe
        MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a bare surface preview of two clips mixing is refused below its floor and drawn from it`() {
    val bare = PreviewTargetKind.BareSurface
    previewRouteRefusal(RouteGrade.Sdr, bare, true, FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK - 1) shouldBe
      MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT
    previewRouteRefusal(RouteGrade.Sdr, bare, true, FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK).shouldBeNull()
  }

  @Test
  fun `a surface view preview of two clips mixing is drawn`() {
    listOf(28, 36).forEach { level ->
      previewRouteRefusal(RouteGrade.Sdr, PreviewTargetKind.SurfaceView, true, level).shouldBeNull()
    }
  }

  @Test
  fun `a plan with one clip at a time is never refused for its target`() {
    PreviewTargetKind.entries.forEach { target ->
      previewRouteRefusal(RouteGrade.Sdr, target, mixesTwoClips = false, sdkInt = 36).shouldBeNull()
      previewRouteRefusal(RouteGrade.KeptPq, target, mixesTwoClips = false, sdkInt = 26).shouldBeNull()
    }
  }

  @Test
  fun `a forced single route refuses two clips mixing for the one video input`() {
    ForcedPreviewRoute.route = Media3Route.Single
    previewRouteRefusal(RouteGrade.Sdr, PreviewTargetKind.SurfaceView, true, 36) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }
}
