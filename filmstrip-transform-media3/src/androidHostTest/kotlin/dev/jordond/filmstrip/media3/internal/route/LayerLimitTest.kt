package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class LayerLimitTest {
  private val sdr = LayerAsk(hdrTransfer = null)

  private val routeLimits =
    listOf(
      MEDIA3_ONE_VIDEO_INPUT,
      MEDIA3_PQ_ONE_VIDEO_INPUT,
      MEDIA3_HDR_NEEDS_SURFACELESS_GL,
      MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT,
    )

  @Test
  fun `a layer below the frame processor floor is refused for the one video input`() {
    val driver =
      Media3Driver(
        prober =
          MediaProber {
            error("no probe")
          },
        components = ComponentRegistry.Builder().build(),
        routes = DEVICE,
      )

    driver.layerLimit(sdr) shouldBe MEDIA3_ONE_VIDEO_INPUT
    limitOf(sdr, DEVICE, API_27) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a layer on the single input picker is refused for the level's own reason`() {
    fun limit(level: Int) = limitOf(sdr, SINGLE, level)

    limit(API_27) shouldBe MEDIA3_ONE_VIDEO_INPUT
    limit(MEDIA3_TWO_LANE_MIN_SDK - 1) shouldBe MEDIA3_API_28_LANE_MATCH
    limit(LATEST) shouldBe MEDIA3_SINGLE_INPUT_PIPELINE
  }

  @Test
  fun `a layer and a kept HLG layer are drawn on the frame processor route`() {
    listOf(sdr, sdr.copy(hdrTransfer = HdrTransfer.Hlg)).forEach { ask -> limitOf(ask, DEVICE, LATEST).shouldBeNull() }
  }

  @Test
  fun `a layer on API 28 is refused for media3s lane match`() {
    val level = MEDIA3_TWO_LANE_MIN_SDK - 1

    limitOf(sdr, DEVICE, level) shouldBe MEDIA3_API_28_LANE_MATCH
  }

  @Test
  fun `a layer on a kept PQ grade takes the route's PQ limit`() {
    val pq = sdr.copy(hdrTransfer = HdrTransfer.Pq)

    pq.exportRouteLimit(DEVICE, LATEST, SURFACELESS) shouldBe MEDIA3_PQ_ONE_VIDEO_INPUT
    limitOf(pq, DEVICE, LATEST) shouldBe MEDIA3_PQ_ONE_VIDEO_INPUT
  }

  @Test
  fun `a layer off the frame processor route takes the route's limit`() {
    routeLimits.forEach { limit -> media3LayerLimit(limit, LATEST) shouldBe limit }
  }

  @Test
  fun `a layer of stills asks like any layer and a builder's pipeline decides it from API 29`() {
    val none = FilmstripBuilder().media3Routes().value
    val opted = FilmstripBuilder().videoPipeline(VideoPipeline.MultiInput).media3Routes().value

    listOf(MEDIA3_TWO_LANE_MIN_SDK, MEDIA3_TWO_LANE_MIN_SDK + 1, LATEST).forEach { level ->
      limitOf(sdr, none, level) shouldBe MEDIA3_SINGLE_INPUT_PIPELINE
      limitOf(sdr, opted, level).shouldBeNull()
    }
  }

  private fun limitOf(
    ask: LayerAsk,
    routes: Media3RoutePicker,
    level: Int,
  ): String? = media3LayerLimit(ask.exportRouteLimit(routes, level, SURFACELESS), level)

  private companion object {
    const val API_27 = 27
    const val LATEST = 36
    val SURFACELESS: () -> Boolean = { true }
    val DEVICE: Media3RoutePicker = Media3RoutePicker.Device
    val SINGLE: Media3RoutePicker = Media3RoutePicker.SingleInput
  }
}
