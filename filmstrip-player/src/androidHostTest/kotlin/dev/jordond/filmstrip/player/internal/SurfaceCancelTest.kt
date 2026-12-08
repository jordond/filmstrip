package dev.jordond.filmstrip.player.internal

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

class SurfaceCancelTest {
  @Test
  fun `a cancel from another thread returns once the engine has cleared`() {
    var posted = 0

    val cleared =
      cancelSurfaceAttachment(onEngineThread = false, bound = 1.minutes) { done ->
        posted++
        done()
      }

    cleared.shouldBeTrue()
    posted shouldBe 1
  }

  @Test
  fun `a cancel from the engine thread returns at once and still posts the clear`() {
    var posted = 0
    var clear: (() -> Unit)? = null
    val started = TimeSource.Monotonic.markNow()

    val cleared =
      cancelSurfaceAttachment(onEngineThread = true, bound = 1.minutes) { done ->
        posted++
        clear = done
      }

    cleared.shouldBeFalse()
    posted shouldBe 1
    (started.elapsedNow() < 30_000.milliseconds).shouldBeTrue()
    clear?.invoke()
  }

  @Test
  fun `a cancel the engine never answers returns once the bound elapses`() {
    val bound = 100.milliseconds
    val started = TimeSource.Monotonic.markNow()

    val cleared = cancelSurfaceAttachment(onEngineThread = false, bound = bound) { }

    cleared.shouldBeFalse()
    (started.elapsedNow() >= bound).shouldBeTrue()
  }
}
