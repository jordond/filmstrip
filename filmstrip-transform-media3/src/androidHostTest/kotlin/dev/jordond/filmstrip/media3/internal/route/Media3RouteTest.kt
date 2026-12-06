package dev.jordond.filmstrip.media3.internal.route

import io.kotest.matchers.shouldBe
import kotlin.test.Test

class Media3RouteTest {
  private val levels = listOf(26, 27, 28, 29, 30, 33, 36)

  private val everyTarget = listOf(null) + PreviewTargetKind.entries

  private fun expected(
    sdkInt: Int,
    grade: RouteGrade,
  ): Media3Route =
    if (sdkInt >= FRAME_PROCESSOR_MIN_SDK && grade != RouteGrade.KeptPq) Media3Route.TwoInput else Media3Route.Single

  @Test
  fun `every level and grade pick as the floor and the grade say for an export`() {
    for (level in levels) {
      for (grade in RouteGrade.entries) {
        media3RouteOf(level, grade, null, SURFACELESS) shouldBe expected(level, grade)
      }
    }
  }

  @Test
  fun `27 and below are single for every grade and target`() {
    for (level in listOf(26, 27)) {
      for (grade in RouteGrade.entries) {
        for (target in everyTarget) {
          media3RouteOf(level, grade, target, SURFACELESS) shouldBe Media3Route.Single
        }
      }
    }
  }

  @Test
  fun `kept pq is single at every level and target`() {
    for (level in levels) {
      for (target in everyTarget) {
        media3RouteOf(level, RouteGrade.KeptPq, target, SURFACELESS) shouldBe Media3Route.Single
      }
    }
  }

  @Test
  fun `sdr kept hlg and tone mapped take the route from the floor`() {
    for (grade in listOf(RouteGrade.Sdr, RouteGrade.KeptHlg, RouteGrade.ToneMapped)) {
      media3RouteOf(FRAME_PROCESSOR_MIN_SDK - 1, grade, null, SURFACELESS) shouldBe Media3Route.Single
      media3RouteOf(FRAME_PROCESSOR_MIN_SDK, grade, null, SURFACELESS) shouldBe Media3Route.TwoInput
      media3RouteOf(FRAME_PROCESSOR_MIN_SDK + 1, grade, null, SURFACELESS) shouldBe Media3Route.TwoInput
    }
  }

  @Test
  fun `a surface view takes the route from 28`() {
    for (grade in listOf(RouteGrade.Sdr, RouteGrade.KeptHlg, RouteGrade.ToneMapped)) {
      media3RouteOf(27, grade, PreviewTargetKind.SurfaceView, SURFACELESS) shouldBe Media3Route.Single
      media3RouteOf(28, grade, PreviewTargetKind.SurfaceView, SURFACELESS) shouldBe Media3Route.TwoInput
      media3RouteOf(29, grade, PreviewTargetKind.SurfaceView, SURFACELESS) shouldBe Media3Route.TwoInput
      media3RouteOf(36, grade, PreviewTargetKind.SurfaceView, SURFACELESS) shouldBe Media3Route.TwoInput
    }
  }

  @Test
  fun `a bare surface takes the route from its own floor`() {
    val bare = PreviewTargetKind.BareSurface
    media3RouteOf(27, RouteGrade.Sdr, bare, SURFACELESS) shouldBe Media3Route.Single
    media3RouteOf(FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK - 1, RouteGrade.Sdr, bare, SURFACELESS) shouldBe
      Media3Route.Single
    media3RouteOf(FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK, RouteGrade.Sdr, bare, SURFACELESS) shouldBe Media3Route.TwoInput
    media3RouteOf(36, RouteGrade.Sdr, bare, SURFACELESS) shouldBe Media3Route.TwoInput
  }

  @Test
  fun `a texture view is single at every level`() {
    for (level in levels) {
      for (grade in RouteGrade.entries) {
        media3RouteOf(level, grade, PreviewTargetKind.TextureView, SURFACELESS) shouldBe Media3Route.Single
      }
    }
  }

  @Test
  fun `export and preview of one plan agree unless the target forces single`() {
    for (level in levels) {
      for (grade in RouteGrade.entries) {
        val export = media3RouteOf(level, grade, null, SURFACELESS)
        media3RouteOf(level, grade, PreviewTargetKind.SurfaceView, SURFACELESS) shouldBe export
        if (level >= FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK) {
          media3RouteOf(level, grade, PreviewTargetKind.BareSurface, SURFACELESS) shouldBe export
        }
      }
    }
  }

  @Test
  fun `a texture view preview is single beside an export on the route`() {
    media3RouteOf(36, RouteGrade.Sdr, null, SURFACELESS) shouldBe Media3Route.TwoInput
    media3RouteOf(36, RouteGrade.Sdr, PreviewTargetKind.TextureView, SURFACELESS) shouldBe Media3Route.Single
  }

  @Test
  fun `a bare surface at 28 is single beside an export on the route`() {
    media3RouteOf(28, RouteGrade.KeptHlg, null, SURFACELESS) shouldBe Media3Route.TwoInput
    media3RouteOf(28, RouteGrade.KeptHlg, PreviewTargetKind.BareSurface, SURFACELESS) shouldBe Media3Route.Single
  }

  @Test
  fun `kept hlg is single where the gl context needs a surface and takes the route where it does not`() {
    for (level in levels.filter { it >= FRAME_PROCESSOR_MIN_SDK }) {
      for (target in listOf(null, PreviewTargetKind.SurfaceView)) {
        media3RouteOf(level, RouteGrade.KeptHlg, target, surfacelessGl = { false }) shouldBe Media3Route.Single
        media3RouteOf(level, RouteGrade.KeptHlg, target, surfacelessGl = { true }) shouldBe Media3Route.TwoInput
        media3RouteLimit(level, RouteGrade.KeptHlg, target, surfacelessGl = { false }) shouldBe
          MEDIA3_HDR_NEEDS_SURFACELESS_GL
      }
    }
  }

  @Test
  fun `sdr and tone mapped plans take the route whatever the gl context`() {
    for (grade in listOf(RouteGrade.Sdr, RouteGrade.ToneMapped)) {
      media3RouteOf(FRAME_PROCESSOR_MIN_SDK, grade, null, surfacelessGl = { false }) shouldBe Media3Route.TwoInput
      media3RouteLimit(FRAME_PROCESSOR_MIN_SDK, grade, null, surfacelessGl = { false }) shouldBe null
    }
  }

  @Test
  fun `every single route plan names its limit and every route plan names none`() {
    for (level in levels) {
      for (grade in RouteGrade.entries) {
        for (target in everyTarget) {
          for (surfaceless in listOf(false, true)) {
            val limit = media3RouteLimit(level, grade, target) { surfaceless }
            val route = media3RouteOf(level, grade, target) { surfaceless }
            (limit == null) shouldBe (route == Media3Route.TwoInput)
          }
        }
      }
    }
  }

  @Test
  fun `the limit names the api floor first then the grade then the target`() {
    media3RouteLimit(27, RouteGrade.KeptPq, PreviewTargetKind.TextureView, SURFACELESS) shouldBe MEDIA3_ONE_VIDEO_INPUT
    media3RouteLimit(36, RouteGrade.KeptPq, PreviewTargetKind.TextureView, SURFACELESS) shouldBe
      MEDIA3_PQ_ONE_VIDEO_INPUT
    media3RouteLimit(36, RouteGrade.KeptHlg, PreviewTargetKind.TextureView, surfacelessGl = { false }) shouldBe
      MEDIA3_HDR_NEEDS_SURFACELESS_GL
    media3RouteLimit(36, RouteGrade.Sdr, PreviewTargetKind.TextureView, SURFACELESS) shouldBe
      MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
    media3RouteLimit(28, RouteGrade.Sdr, PreviewTargetKind.BareSurface, SURFACELESS) shouldBe
      MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT
    media3RouteLimit(29, RouteGrade.Sdr, PreviewTargetKind.BareSurface, SURFACELESS) shouldBe null
  }
}

private val SURFACELESS: () -> Boolean = { true }
