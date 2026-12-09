package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.media3.Media3Config
import dev.jordond.filmstrip.media3.Media3Pipeline
import dev.jordond.filmstrip.media3.Media3Registrar
import dev.jordond.filmstrip.media3.media3Backend
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class PipelineRoutesTest {
  private val frameProcessor = Media3Config(Media3Pipeline.FrameProcessor)

  @Test
  fun `a builder with no option draws on the single input pipeline`() {
    FilmstripBuilder().media3Routes().value shouldBe Media3RoutePicker.SingleInput
  }

  @Test
  fun `the backend with no config and the default config draw on the single input pipeline`() {
    FilmstripBuilder().media3Backend().media3Routes().value shouldBe Media3RoutePicker.SingleInput
    FilmstripBuilder().media3Backend(Media3Config()).media3Routes().value shouldBe Media3RoutePicker.SingleInput
  }

  @Test
  fun `the frame processor config gives the device picker`() {
    FilmstripBuilder().media3Backend(frameProcessor).media3Routes().value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `a later config replaces an earlier one`() {
    FilmstripBuilder()
      .media3Backend(frameProcessor)
      .media3Backend(Media3Config())
      .media3Routes()
      .value shouldBe Media3RoutePicker.SingleInput
    FilmstripBuilder()
      .media3Backend(Media3Config())
      .media3Backend(frameProcessor)
      .media3Routes()
      .value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `a config set after the backend is installed still wins`() {
    FilmstripBuilder()
      .install(Media3Registrar())
      .media3Backend(frameProcessor)
      .media3Routes()
      .value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `the choice is read when first asked for`() {
    val builder = FilmstripBuilder()
    val routes = builder.media3Routes()
    builder.media3Backend(frameProcessor)

    routes.value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `two builders each read their own config`() {
    val single = FilmstripBuilder().media3Backend(Media3Config())
    val device = FilmstripBuilder().media3Backend(frameProcessor)

    device.media3Routes().value shouldBe Media3RoutePicker.Device
    single.media3Routes().value shouldBe Media3RoutePicker.SingleInput
  }

  @Test
  fun `a config copies with another pipeline`() {
    Media3Config().withPipeline(Media3Pipeline.FrameProcessor) shouldBe frameProcessor
    frameProcessor.withPipeline(Media3Pipeline.SingleInput) shouldBe Media3Config()
  }
}
