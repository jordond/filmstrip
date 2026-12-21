package dev.jordond.filmstrip.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ScrubStateTest {
  @Test
  fun `a gesture brackets its seeks with the engine's scrubbing mode`() =
    runTest {
      val engine = RecordingEngine()
      val filmstrip = filmstripWith(engine)
      val composition = testComposition("first.mp4")
      var scrub: ScrubState? = null

      val runtime = ComposeRuntime(this)
      runtime.setContent {
        val player = rememberVideoPlayer(filmstrip, composition)
        scrub = rememberScrubState(player)
      }

      val state = checkNotNull(scrub)

      state.scrubTo(1.seconds)
      engine.seeks shouldBe emptyList()

      state.beginScrub()
      engine.isScrubbing shouldBe true
      state.scrubTo(1.seconds)
      state.scrubTo(2.seconds)
      state.endScrub()

      engine.isScrubbing shouldBe false
      state.isScrubbing shouldBe false
      engine.seeks shouldBe listOf(1.seconds, 2.seconds)

      runtime.dispose()
    }

  @Test
  fun `a host's own callbacks are bracketed the same way`() =
    runTest {
      val seeks = mutableListOf<Duration>()
      val calls = mutableListOf<String>()
      var scrub: ScrubState? = null

      val runtime = ComposeRuntime(this)
      runtime.setContent {
        scrub =
          rememberScrubState(
            onScrubTo = { position ->
              seeks += position
              calls += "seek"
            },
            onBeginScrub = { calls += "begin" },
            onEndScrub = { calls += "end" },
          )
      }

      val state = checkNotNull(scrub)

      state.scrubTo(1.seconds)
      calls shouldBe emptyList()

      state.beginScrub()
      state.scrubTo(1.seconds)
      state.scrubTo(2.seconds)
      state.endScrub()

      state.isScrubbing shouldBe false
      seeks shouldBe listOf(1.seconds, 2.seconds)
      calls shouldBe listOf("begin", "seek", "seek", "end")

      runtime.dispose()
    }

  @Test
  fun `the state keeps its identity while the callbacks it calls stay current`() =
    runTest {
      val seeks = mutableListOf<String>()
      var target by mutableStateOf("first")
      var scrub: ScrubState? = null

      val runtime = ComposeRuntime(this)
      runtime.setContent {
        val current = target
        scrub = rememberScrubState(onScrubTo = { seeks += current })
      }

      val state = checkNotNull(scrub)
      state.beginScrub()
      state.scrubTo(1.seconds)

      target = "second"
      runtime.settle()

      scrub shouldBe state
      state.scrubTo(2.seconds)
      seeks shouldBe listOf("first", "second")

      runtime.dispose()
    }
}
