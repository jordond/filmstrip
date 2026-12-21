package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanners
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalFilmstripApi::class)
class PlatformPlaybackAndroidTest {
  private val components = ComponentRegistry.Builder().build()

  @BeforeTest
  fun forgetTheContext() {
    FilmstripContext.clear()
    Dispatchers.setMain(UnconfinedTestDispatcher())
  }

  @AfterTest
  fun restoreTheMainDispatcher() {
    Dispatchers.resetMain()
  }

  @Test
  fun `no option gives the single input picker`() {
    val playback = platformPlayback(FilmstripBuilder()).shouldBeInstanceOf<Media3Playback>()

    playback.routes.value shouldBe Media3RoutePicker.SingleInput
  }

  @Test
  fun `the multi input pipeline gives the device picker`() {
    val builder = FilmstripBuilder().videoPipeline(VideoPipeline.MultiInput).media3Backend()

    platformPlayback(builder).shouldBeInstanceOf<Media3Playback>().routes.value shouldBe Media3RoutePicker.Device
  }

  @Test
  fun `an engine built without a context fails every load with the missing install`() {
    val engine = platformPlayback(FilmstripBuilder()).createPlayerEngine(PlayerConfig(), components).shouldNotBeNull()
    var result: SetCompositionResult? = null

    engine.setComposition(SetCompositionRequest(Composition(tracks = emptyList()))) { result = it }

    val error = result.shouldBeInstanceOf<SetCompositionResult.Failure>().error
    error.shouldBeInstanceOf<PlaybackError.ContextMissing>().message shouldBe FilmstripContext.MISSING_CONTEXT
    engine.dispose()
  }

  @Test
  fun `an engine built without a context answers a load after dispose with superseded`() {
    val engine = platformPlayback(FilmstripBuilder()).createPlayerEngine(PlayerConfig(), components).shouldNotBeNull()
    var result: SetCompositionResult? = null
    engine.dispose()

    engine.setComposition(SetCompositionRequest(Composition(tracks = emptyList()))) { result = it }

    result shouldBe SetCompositionResult.Superseded
  }

  @Test
  fun `thumbnail sources for one registry share one planner`() {
    val planners = Media3ThumbnailPlanners(lazy { Media3RoutePicker.SingleInput })
    val planner = planners.of(components)

    planners.of(components) shouldBeSameInstanceAs planner
    planners.of(ComponentRegistry.Builder().build()) shouldNotBeSameInstanceAs planner
  }

  @Test
  fun `a thumbnail source built without a context fails every request with the missing install`() {
    val request = ThumbnailRequest(Composition(tracks = emptyList()), Duration.ZERO, 90, 1L, precise = false)
    var result: FrameResult? = null

    platformPlayback(
      FilmstripBuilder(),
    ).createThumbnailSource(request, components).shouldNotBeNull().requestThumbnail(request) {
      result =
        it
    }

    val error = result.shouldBeInstanceOf<FrameResult.Failure>().error
    error.shouldBeInstanceOf<FilmstripError.ContextMissing>().message shouldBe FilmstripContext.MISSING_CONTEXT
  }
}
