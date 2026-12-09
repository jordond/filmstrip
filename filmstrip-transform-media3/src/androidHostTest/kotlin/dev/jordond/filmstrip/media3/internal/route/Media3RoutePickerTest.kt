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
  fun `the single input picker draws on one input at every level, grade and target`() {
    listOf(26, 27, 28, 29, 30, 36).forEach { level ->
      RouteGrade.entries.forEach { grade ->
        targets.forEach { target ->
          Media3RoutePicker.SingleInput.route(level, grade, target) { true } shouldBe Media3Route.Single
          Media3RoutePicker.SingleInput.refusal(level, grade, target, false) { true }.shouldBeNull()
        }
      }
    }
  }

  @Test
  fun `the single input picker names the device limit below the floor`() {
    listOf(26, 27).forEach { level ->
      listOf(null, PreviewTargetKind.SurfaceView).forEach { target ->
        Media3RoutePicker.SingleInput.limit(level, RouteGrade.Sdr, target) { true } shouldBe
          media3RouteLimit(level, RouteGrade.Sdr, target) { true }
      }
    }
  }

  @Test
  fun `the single input picker names the lane match on API 28 and the pipeline from API 29`() {
    Media3RoutePicker.SingleInput.limit(28, RouteGrade.Sdr, null) { true } shouldBe MEDIA3_API_28_LANE_MATCH
    listOf(MEDIA3_TWO_LANE_MIN_SDK, 30, 36).forEach { level ->
      Media3RoutePicker.SingleInput.limit(level, RouteGrade.Sdr, null) { true } shouldBe MEDIA3_SINGLE_INPUT_PIPELINE
      Media3RoutePicker.SingleInput.limit(level, RouteGrade.Sdr, PreviewTargetKind.SurfaceView) { true } shouldBe
        MEDIA3_SINGLE_INPUT_PIPELINE
    }
  }

  @Test
  fun `the single input picker keeps the device limit that opting in cannot lift`() {
    val level = 36
    listOf(
      Triple(RouteGrade.KeptPq, null, { true }),
      Triple(RouteGrade.KeptHlg, null, { false }),
      Triple(RouteGrade.Sdr, PreviewTargetKind.TextureView, { true }),
    ).forEach { (grade, target, surfaceless) ->
      val limit = media3RouteLimit(level, grade, target, surfaceless).shouldNotBeNull()
      Media3RoutePicker.SingleInput.limit(level, grade, target, surfaceless) shouldBe limit
      Media3RoutePicker.SingleInput.refusal(level, grade, target, true, surfaceless) shouldBe limit
    }
  }

  @Test
  fun `the single input picker refuses two pictures and only two pictures`() {
    Media3RoutePicker.SingleInput.refusal(36, RouteGrade.Sdr, null, true) { true } shouldBe
      MEDIA3_SINGLE_INPUT_PIPELINE
    Media3RoutePicker.SingleInput.refusal(36, RouteGrade.Sdr, null, false) { true }.shouldBeNull()
  }

  @Test
  fun `the two input only picker is refused wherever the device names a limit`() {
    everyAsk { level, grade, target, surfaceless ->
      val twoInput = Media3RoutePicker.TwoInputOnly
      val limit = media3RouteLimit(level, grade, target, surfaceless)
      twoInput.route(level, grade, target, surfaceless) shouldBe Media3Route.TwoInput
      twoInput.limit(level, grade, target, surfaceless) shouldBe limit
      twoInput.refusal(level, grade, target, true, surfaceless) shouldBe limit
      twoInput.refusal(level, grade, target, false, surfaceless) shouldBe limit
    }
  }

  @Test
  fun `the two input only picker refuses a plan that mixes nothing below the floor`() {
    Media3RoutePicker.TwoInputOnly
      .refusal(26, RouteGrade.Sdr, null, drawsTwoPictures = false) { true }
      .shouldNotBeNull() shouldBe media3RouteLimit(26, RouteGrade.Sdr, null) { true }
  }

  @Test
  fun `the two input only picker runs where the device can`() {
    Media3RoutePicker.TwoInputOnly
      .refusal(30, RouteGrade.Sdr, PreviewTargetKind.SurfaceView, drawsTwoPictures = true) { false }
      .shouldBeNull()
  }
}
