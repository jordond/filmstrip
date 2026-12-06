package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.media3RouteLimit
import dev.jordond.filmstrip.transform.internal.probe.OpeningRead
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class Media3DriverTest {
  private fun driver(routes: Media3RoutePicker) =
    Media3Driver(
      prober = MediaProber { error("a still's sync sample is answered without probing") },
      components = ComponentRegistry.Builder().build(),
      routes = routes,
    )

  private val plan = resolvedTrack(listOf(resolvedClip(30, 1.seconds)), FrameRate.of(30))

  private suspend fun Media3Driver.failure(): FilmstripError =
    export(plan, MediaSink.ofPath("out.mp4")).single().shouldBeInstanceOf<ExportStatus.Failure>().error

  @Test
  fun `a still reports no sync sample rather than throwing`() =
    runTest {
      val still = MediaSource.Image(ImageSource.Path("poster.jpg"), duration = 2.seconds)

      driver(Media3RoutePicker.Device)
        .syncSampleAtOrBefore(still, cut = 1.seconds)
        .shouldBeInstanceOf<OpeningRead.At>()
        .opening
        .shouldBeNull()
    }

  @Test
  fun `a fixed frame processor route refuses an export the device cannot run on it`() =
    runTest {
      val refused = driver(Media3RoutePicker.Fixed(Media3Route.TwoInput)).failure()

      refused.shouldBeInstanceOf<FilmstripError.Underlying>().message shouldBe
        media3RouteLimit(0, RouteGrade.Sdr, null) { false }
    }

  @Test
  fun `the device route runs an export that mixes nothing as far as the context`() =
    runTest {
      driver(Media3RoutePicker.Device).failure().shouldBeInstanceOf<FilmstripError.ContextMissing>()
    }
}
