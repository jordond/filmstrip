package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.Media3Config
import dev.jordond.filmstrip.media3.Media3Pipeline
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.negotiation.layerLimit
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class LayerLimitTest {
  private val sdr = LayerAsk(hdrTransfer = null, transitions = false, looping = false)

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
    media3LayerLimit(sdr, sdr.exportRouteLimit(DEVICE, API_27, SURFACELESS), API_27) shouldBe
      MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a layer on the single input picker is refused for the level's own reason`() {
    fun limit(level: Int) = media3LayerLimit(sdr, sdr.exportRouteLimit(SINGLE, level, SURFACELESS), level)

    limit(API_27) shouldBe MEDIA3_ONE_VIDEO_INPUT
    limit(MEDIA3_TWO_LANE_MIN_SDK - 1) shouldBe MEDIA3_API_28_LANE_MATCH
    limit(LATEST) shouldBe MEDIA3_SINGLE_INPUT_PIPELINE
  }

  @Test
  fun `an HDR, looping or transitioned layer is told its own reason on the single input picker`() {
    listOf(sdr.copy(hdrTransfer = HdrTransfer.Hlg), sdr.copy(looping = true), sdr.copy(transitions = true))
      .forEach { ask ->
        val own = layerLimit(ask).shouldNotBeNull()
        media3LayerLimit(ask, ask.exportRouteLimit(SINGLE, LATEST, SURFACELESS), LATEST) shouldBe own
        media3LayerLimit(ask, ask.exportRouteLimit(DEVICE, LATEST, SURFACELESS), LATEST) shouldBe own
      }
  }

  @Test
  fun `a layer on API 28 is refused for media3s lane match`() {
    val level = MEDIA3_TWO_LANE_MIN_SDK - 1

    media3LayerLimit(sdr, sdr.exportRouteLimit(DEVICE, level, SURFACELESS), level) shouldBe MEDIA3_API_28_LANE_MATCH
  }

  @Test
  fun `a layer on a kept PQ grade takes the shared HDR limit before the route's`() {
    val pq = sdr.copy(hdrTransfer = HdrTransfer.Pq)

    pq.exportRouteLimit(DEVICE, LATEST, SURFACELESS) shouldBe MEDIA3_PQ_ONE_VIDEO_INPUT
    media3LayerLimit(pq, pq.exportRouteLimit(DEVICE, LATEST, SURFACELESS), LATEST) shouldBe layerLimit(pq)
  }

  @Test
  fun `a layer off the frame processor route takes the route's limit`() {
    routeLimits.forEach { limit -> media3LayerLimit(sdr, limit, LATEST) shouldBe limit }
  }

  @Test
  fun `an SDR layer on the frame processor route is drawn and the rest take the shared limit`() {
    listOf(sdr, sdr.copy(hdrTransfer = HdrTransfer.Hlg), sdr.copy(transitions = true), sdr.copy(looping = true))
      .forEach { ask ->
        media3LayerLimit(ask, null, LATEST) shouldBe layerLimit(ask)
      }
    media3LayerLimit(sdr, sdr.exportRouteLimit(DEVICE, LATEST, SURFACELESS), LATEST).shouldBeNull()
  }

  @Test
  fun `a layer of stills asks like any layer and a builder's pipeline decides it from API 29`() {
    val none = FilmstripBuilder().media3Routes().value
    val opted = FilmstripBuilder().media3Backend(Media3Config(Media3Pipeline.FrameProcessor)).media3Routes().value

    listOf(MEDIA3_TWO_LANE_MIN_SDK, MEDIA3_TWO_LANE_MIN_SDK + 1, LATEST).forEach { level ->
      media3LayerLimit(sdr, sdr.exportRouteLimit(none, level, SURFACELESS), level) shouldBe
        MEDIA3_SINGLE_INPUT_PIPELINE
      media3LayerLimit(sdr, sdr.exportRouteLimit(opted, level, SURFACELESS), level).shouldBeNull()
    }
  }

  private companion object {
    const val API_27 = 27
    const val LATEST = 36
    val SURFACELESS: () -> Boolean = { true }
    val DEVICE: Media3RoutePicker = Media3RoutePicker.Device
    val SINGLE: Media3RoutePicker = Media3RoutePicker.SingleInput
  }
}
