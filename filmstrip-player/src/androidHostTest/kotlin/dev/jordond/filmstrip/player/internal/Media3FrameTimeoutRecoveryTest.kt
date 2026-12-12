package dev.jordond.filmstrip.player.internal

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoFrameProcessingException
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.util.concurrent.TimeoutException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class Media3FrameTimeoutRecoveryTest {
  private val time = TestTimeSource()
  private var shown = true
  private var reloads = 0
  private val recovery =
    Media3FrameTimeoutRecovery(surfaceShown = { shown }, reload = { reloads++ }, time = time)

  @BeforeTest
  fun stubClock() {
    mockkStatic(SystemClock::class)
    every { SystemClock.elapsedRealtime() } returns 0L
  }

  @AfterTest
  fun releaseClock() {
    unmockkAll()
  }

  @Test
  fun `a first timeout is absorbed and reloads once`() {
    recovery.absorbs(timeout()) shouldBe true

    reloads shouldBe 1
  }

  @Test
  fun `a second timeout inside the window fails and reloads nothing`() {
    recovery.absorbs(timeout())
    time += FRAME_TIMEOUT_WINDOW - 1.seconds

    recovery.absorbs(timeout()) shouldBe false
    reloads shouldBe 1
  }

  @Test
  fun `a timeout once the window has passed is absorbed again`() {
    recovery.absorbs(timeout())
    time += FRAME_TIMEOUT_WINDOW

    recovery.absorbs(timeout()) shouldBe true
    reloads shouldBe 2
  }

  @Test
  fun `a failure that is not a timeout is left to fail and spends nothing`() {
    val other =
      PlaybackException(
        "Error processing video frames",
        VideoFrameProcessingException(NoSuchElementException()),
        PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
      )

    recovery.absorbs(other) shouldBe false
    recovery.absorbs(timeout()) shouldBe true
    reloads shouldBe 1
  }

  @Test
  fun `with no surface shown it waits and reloads once the surface is back`() {
    shown = false

    recovery.absorbs(timeout()) shouldBe true
    reloads shouldBe 0
    recovery.awaitingSurface shouldBe true

    recovery.resume()
    recovery.resume()

    reloads shouldBe 1
    recovery.awaitingSurface shouldBe false
  }

  @Test
  fun `a load of its own while waiting leaves nothing to resume`() {
    shown = false
    recovery.absorbs(timeout())

    recovery.reloaded()
    recovery.resume()

    reloads shouldBe 0
  }

  private fun timeout() =
    PlaybackException(
      "Error processing video frames",
      VideoFrameProcessingException(TimeoutException()),
      PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
    )
}
