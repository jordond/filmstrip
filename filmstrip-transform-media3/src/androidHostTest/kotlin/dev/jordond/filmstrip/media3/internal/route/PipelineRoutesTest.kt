package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.media3.Media3Registrar
import dev.jordond.filmstrip.media3.media3Backend
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class PipelineRoutesTest {
  @Test
  fun `a builder with no pipeline draws on the single input pipeline`() {
    FilmstripBuilder().media3Routes().value shouldBe Media3RoutePicker.SingleInput
    FilmstripBuilder().media3Backend().media3Routes().value shouldBe Media3RoutePicker.SingleInput
  }

  @Test
  fun `each pipeline gives its picker`() {
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.SingleInput)
      .media3Routes()
      .value shouldBe Media3RoutePicker.SingleInput
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.MultiInput)
      .media3Routes()
      .value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `a later pipeline replaces an earlier one`() {
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.MultiInput)
      .videoPipeline(VideoPipeline.SingleInput)
      .media3Routes()
      .value shouldBe Media3RoutePicker.SingleInput
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.SingleInput)
      .videoPipeline(VideoPipeline.MultiInput)
      .media3Routes()
      .value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `a pipeline set before or after the backend is installed both apply`() {
    FilmstripBuilder()
      .install(Media3Registrar())
      .videoPipeline(VideoPipeline.MultiInput)
      .media3Routes()
      .value shouldBe Media3RoutePicker.Device
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.MultiInput)
      .media3Backend()
      .media3Routes()
      .value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `the choice is read when first asked for`() {
    val builder = FilmstripBuilder()
    val routes = builder.media3Routes()
    builder.videoPipeline(VideoPipeline.MultiInput)

    routes.value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `two builders each read their own pipeline`() {
    val single = FilmstripBuilder().videoPipeline(VideoPipeline.SingleInput)
    val device = FilmstripBuilder().videoPipeline(VideoPipeline.MultiInput)

    device.media3Routes().value shouldBe Media3RoutePicker.Device
    single.media3Routes().value shouldBe Media3RoutePicker.SingleInput
  }

  @Test
  fun `the pipeline alone registers no backend`() {
    FilmstripBuilder()
      .autoRegister(false)
      .videoPipeline(VideoPipeline.MultiInput)
      .build()
      .backends
      .shouldBeEmpty()
  }
}
