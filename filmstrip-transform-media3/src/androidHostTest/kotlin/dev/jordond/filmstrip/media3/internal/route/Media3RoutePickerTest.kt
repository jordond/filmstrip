package dev.jordond.filmstrip.media3.internal.route

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class Media3RoutePickerTest {
  private val levels = listOf(26, 28, 30, 36)

  private val targets = listOf(null) + PreviewTargetKind.entries

  private val gl = listOf(true, false)

  private fun everyAsk(check: (Int, RouteGrade, PreviewTargetKind?, () -> Boolean) -> Unit) {
    levels.forEach { level ->
      RouteGrade.entries.forEach { grade ->
        targets.forEach { target ->
          gl.forEach { surfaceless -> check(level, grade, target) { surfaceless } }
        }
      }
    }
  }

  @Test
  fun `the device picker reads the device route and its limit`() {
    everyAsk { level, grade, target, surfaceless ->
      val device = Media3RoutePicker.Device
      device.route(level, grade, target, surfaceless) shouldBe media3RouteOf(level, grade, target, surfaceless)
      device.limit(level, grade, target, surfaceless) shouldBe media3RouteLimit(level, grade, target, surfaceless)
      device.refusal(level, grade, target, true, surfaceless) shouldBe
        media3RouteLimit(level, grade, target, surfaceless)
      device.refusal(level, grade, target, false, surfaceless).shouldBeNull()
    }
  }

  @Test
  fun `a bare surface preview is refused for two pictures at every level on the frame processor route`() {
    levels.forEach { level ->
      Media3RoutePicker.Device.refusal(level, RouteGrade.Sdr, PreviewTargetKind.Surface, true) { true } shouldBe
        if (level < FRAME_PROCESSOR_MIN_SDK) MEDIA3_ONE_VIDEO_INPUT else MEDIA3_SURFACE_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a fixed single input route never draws two pictures`() {
    everyAsk { level, grade, target, surfaceless ->
      val single = Media3RoutePicker.Fixed(Media3Route.Single)
      single.route(level, grade, target, surfaceless) shouldBe Media3Route.Single
      single.limit(level, grade, target, surfaceless) shouldBe MEDIA3_ONE_VIDEO_INPUT
      single.refusal(level, grade, target, true, surfaceless) shouldBe MEDIA3_ONE_VIDEO_INPUT
      single.refusal(level, grade, target, false, surfaceless).shouldBeNull()
    }
  }

  @Test
  fun `a fixed frame processor route is refused wherever the device names a limit`() {
    everyAsk { level, grade, target, surfaceless ->
      val twoInput = Media3RoutePicker.Fixed(Media3Route.TwoInput)
      val limit = media3RouteLimit(level, grade, target, surfaceless)
      twoInput.route(level, grade, target, surfaceless) shouldBe Media3Route.TwoInput
      twoInput.limit(level, grade, target, surfaceless) shouldBe limit
      twoInput.refusal(level, grade, target, true, surfaceless) shouldBe limit
      twoInput.refusal(level, grade, target, false, surfaceless) shouldBe limit
    }
  }

  @Test
  fun `a fixed frame processor route refuses a plan that mixes nothing below the floor`() {
    Media3RoutePicker
      .Fixed(Media3Route.TwoInput)
      .refusal(26, RouteGrade.Sdr, null, drawsTwoPictures = false) { true }
      .shouldNotBeNull() shouldBe media3RouteLimit(26, RouteGrade.Sdr, null) { true }
  }

  @Test
  fun `a fixed frame processor route runs where the device can`() {
    Media3RoutePicker
      .Fixed(Media3Route.TwoInput)
      .refusal(30, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, drawsTwoPictures = true) { false }
      .shouldBeNull()
  }
}
