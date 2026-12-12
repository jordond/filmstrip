package dev.jordond.filmstrip.player.internal

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import dev.jordond.filmstrip.player.PlaybackError
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class Media3PlaybackErrorTest {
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
  fun `a codec the system took back reads as reclaimed whatever code media3 gave`() {
    listOf(
      "flush() is valid only at Executing states; currently at Released state",
      "Released by resource manager",
      "Invalid to call during release()",
    ).forEach { message ->
      val failure =
        PlaybackException(
          "Unexpected runtime error",
          IllegalStateException(message),
          PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )

      failure.toPlaybackError().shouldBeInstanceOf<PlaybackError.Underlying>().platformCode shouldBe
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
    }
  }

  @Test
  fun `a codec refusing a call in another state keeps media3's code`() {
    val failure =
      PlaybackException(
        "Unexpected runtime error",
        IllegalStateException("flush() is valid only at Executing states; currently at Configured state"),
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
      )

    failure.toPlaybackError().shouldBeInstanceOf<PlaybackError.Underlying>().platformCode shouldBe
      PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK
  }

  @Test
  fun `a source failure keeps the cause under the stage name`() {
    val failure =
      PlaybackException(
        SOURCE_ERROR,
        IOException("Unable to connect to the source"),
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
      )

    val error = failure.toPlaybackError()

    error.shouldBeInstanceOf<PlaybackError.SourceUnreadable>().message shouldBe
      "$SOURCE_ERROR: Unable to connect to the source"
  }

  @Test
  fun `every cause down the chain is named`() {
    val chain = IllegalStateException("decoder released", IllegalStateException("surface lost"))
    val failure = PlaybackException(SOURCE_ERROR, chain, PlaybackException.ERROR_CODE_DECODING_FAILED)

    val error = failure.toPlaybackError()

    error.shouldBeInstanceOf<PlaybackError.DecoderUnavailable>().message shouldBe
      "$SOURCE_ERROR: decoder released: surface lost"
  }

  @Test
  fun `a failure carrying no message anywhere falls back to the code's name`() {
    val failure = PlaybackException(null, null, PlaybackException.ERROR_CODE_DECODING_FAILED)

    val error = failure.toPlaybackError()

    error.shouldBeInstanceOf<PlaybackError.DecoderUnavailable>().message shouldBe failure.errorCodeName
  }

  @Test
  fun `the code still decides what the failure is classified as`() {
    val failure =
      PlaybackException(
        SOURCE_ERROR,
        IllegalStateException("effect graph gone"),
        PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
      )

    val error = failure.toPlaybackError()

    val underlying = error.shouldBeInstanceOf<PlaybackError.Underlying>()
    underlying.platformCode shouldBe PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED
    underlying.message shouldBe "$SOURCE_ERROR: effect graph gone"
  }

  private companion object {
    const val SOURCE_ERROR = "Source error"
  }
}
