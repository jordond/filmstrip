package dev.jordond.filmstrip.media3.internal.transition

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.internal.ForcedExportRoute
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_HDR_NEEDS_SURFACELESS_GL
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_PQ_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.AfterTest
import kotlin.test.Test

class TransitionLimitTest {
  private val driver =
    Media3Driver(prober = MediaProber { error("no probe") }, components = ComponentRegistry.Builder().build())

  private val kinds = listOf(TransitionKind.Dissolve, TransitionKind.FadeThrough())

  private val edged =
    TransitionEdge.entries.flatMap { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge))
    }

  private fun ask(
    shape: TransitionShape,
    kind: TransitionKind = TransitionKind.Dissolve,
    drawsPicture: Boolean = true,
    overlapsSound: Boolean = false,
    hdrTransfer: HdrTransfer? = null,
  ) = TransitionAsk(kind, shape, drawsPicture, overlapsSound, hdrTransfer)

  private val clipShapes = listOf(TransitionShape.BetweenVideos, TransitionShape.WithStill)

  private val routeLimits =
    listOf(
      MEDIA3_ONE_VIDEO_INPUT,
      MEDIA3_PQ_ONE_VIDEO_INPUT,
      MEDIA3_HDR_NEEDS_SURFACELESS_GL,
      MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT,
      MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT,
    )

  @AfterTest
  fun releaseTheRoute() {
    ForcedExportRoute.route = null
  }

  @Test
  fun `two videos are refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.BetweenVideos)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a video beside a still is refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.WithStill)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a clip beside a solid that did not fold is refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.WithStill, kind = TransitionKind.FadeThrough())) shouldBe
      MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `the refusal stays when both sides sound`() {
    driver.transitionLimit(ask(TransitionShape.BetweenVideos, overlapsSound = true)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a fade through a colour is not refused`() {
    driver.transitionLimit(ask(TransitionShape.WithColour, kind = TransitionKind.FadeThrough())).shouldBeNull()
  }

  @Test
  fun `a transition on an audio track is not refused`() {
    TransitionShape.entries.forEach { shape ->
      driver.transitionLimit(ask(shape, drawsPicture = false, overlapsSound = true)).shouldBeNull()
    }
  }

  @Test
  fun `a last clips transition out beside the fill is not refused`() {
    kinds.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind)).shouldBeNull()
    }
  }

  @Test
  fun `a kept HDR grade over a colour is not refused`() {
    kinds.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind, hdrTransfer = HdrTransfer.Hlg)).shouldBeNull()
    }
  }

  @Test
  fun `two videos on a kept HDR grade are refused for the one video input`() {
    HdrTransfer.entries.forEach { transfer ->
      driver.transitionLimit(ask(TransitionShape.BetweenVideos, hdrTransfer = transfer)) shouldBe MEDIA3_ONE_VIDEO_INPUT
      driver.transitionLimit(ask(TransitionShape.WithStill, hdrTransfer = transfer)) shouldBe MEDIA3_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a wipe a slide and a push beside a colour are not refused`() {
    edged.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind)).shouldBeNull()
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind, hdrTransfer = HdrTransfer.Hlg)).shouldBeNull()
    }
  }

  @Test
  fun `a wipe a slide and a push beside a clip keep the one video input`() {
    edged.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.BetweenVideos, kind = kind)) shouldBe MEDIA3_ONE_VIDEO_INPUT
      driver.transitionLimit(ask(TransitionShape.WithStill, kind = kind)) shouldBe MEDIA3_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a wipe a slide and a push that draw no picture are not refused`() {
    edged.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind, drawsPicture = false)).shouldBeNull()
    }
  }

  @Test
  fun `a clip partner is drawn on the frame processor route`() {
    (kinds + edged).forEach { kind ->
      clipShapes.forEach { shape ->
        media3TransitionLimit(ask(shape, kind = kind), null, MEDIA3_TWO_LANE_MIN_SDK).shouldBeNull()
        media3TransitionLimit(
          ask(shape, kind = kind, overlapsSound = true),
          null,
          MEDIA3_TWO_LANE_MIN_SDK,
        ).shouldBeNull()
      }
    }
  }

  @Test
  fun `a clip partner off the frame processor route is refused with the route's limit`() {
    (kinds + edged).forEach { kind ->
      clipShapes.forEach { shape ->
        routeLimits.forEach { limit ->
          media3TransitionLimit(ask(shape, kind = kind), limit, LATEST) shouldBe limit
        }
      }
    }
  }

  @Test
  fun `a clip partner below the two lane floor is refused for media3s API 28 match`() {
    (kinds + edged).forEach { kind ->
      clipShapes.forEach { shape ->
        media3TransitionLimit(ask(shape, kind = kind), null, MEDIA3_TWO_LANE_MIN_SDK - 1) shouldBe
          MEDIA3_API_28_LANE_MATCH
      }
    }
  }

  @Test
  fun `a colour partner and a picture the plan does not draw pass on both routes at every level`() {
    (routeLimits + null).forEach { limit ->
      listOf(FRAME_PROCESSOR_MIN_SDK, LATEST).forEach { level ->
        media3TransitionLimit(ask(TransitionShape.WithColour), limit, level).shouldBeNull()
        TransitionShape.entries.forEach { shape ->
          media3TransitionLimit(ask(shape, drawsPicture = false), limit, level).shouldBeNull()
        }
      }
    }
  }

  @Test
  fun `below the frame processor floor every grade takes the single input route`() {
    listOf(26, FRAME_PROCESSOR_MIN_SDK - 1).forEach { level ->
      listOf(null, HdrTransfer.Hlg, HdrTransfer.Pq).forEach { transfer ->
        ask(TransitionShape.BetweenVideos, hdrTransfer = transfer).exportRouteLimit(level, SURFACELESS) shouldBe
          MEDIA3_ONE_VIDEO_INPUT
      }
    }
  }

  @Test
  fun `from the frame processor floor SDR and kept HLG take the frame processor route`() {
    listOf(FRAME_PROCESSOR_MIN_SDK, 31, 36).forEach { level ->
      listOf(null, HdrTransfer.Hlg).forEach { transfer ->
        ask(TransitionShape.BetweenVideos, hdrTransfer = transfer).exportRouteLimit(level, SURFACELESS).shouldBeNull()
      }
    }
  }

  @Test
  fun `kept PQ is refused for the frame processor's grade from the floor`() {
    listOf(FRAME_PROCESSOR_MIN_SDK, 36).forEach { level ->
      ask(TransitionShape.BetweenVideos, hdrTransfer = HdrTransfer.Pq).exportRouteLimit(level, SURFACELESS) shouldBe
        MEDIA3_PQ_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `kept HLG is refused where the GL context needs a surface and SDR is not`() {
    val hlg = ask(TransitionShape.BetweenVideos, hdrTransfer = HdrTransfer.Hlg)
    hlg.exportRouteLimit(36) { false } shouldBe MEDIA3_HDR_NEEDS_SURFACELESS_GL
    ask(TransitionShape.BetweenVideos).exportRouteLimit(36) { false }.shouldBeNull()
  }

  @Test
  fun `a forced route wins over the level`() {
    ForcedExportRoute.route = Media3Route.Single
    ask(TransitionShape.BetweenVideos).exportRouteLimit(36, SURFACELESS) shouldBe MEDIA3_ONE_VIDEO_INPUT

    ForcedExportRoute.route = Media3Route.TwoInput
    ask(TransitionShape.BetweenVideos).exportRouteLimit(26, SURFACELESS).shouldBeNull()
  }

  private companion object {
    const val LATEST = 36
  }
}

private val SURFACELESS: () -> Boolean = { true }
