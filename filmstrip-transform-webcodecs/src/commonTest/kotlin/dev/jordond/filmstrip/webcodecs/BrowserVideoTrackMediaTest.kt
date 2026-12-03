package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class BrowserVideoTrackMediaTest {
  @Test
  fun theProbeReadsTheFirstVideoTrackEvenWhenALaterOneIsTheDefault() =
    runTest {
      val source = MediaSource.ofBytes(makeClipWithVideoTracks(listOf(FIRST, SECOND), defaultIndex = 1))

      val info = BrowserProber().probe(source).shouldBeInstanceOf<ProbeResult.Success>().info

      info.video.shouldNotBeNull().codedSize shouldBe FIRST
    }

  private companion object {
    val FIRST = Size(64, 48)
    val SECOND = Size(96, 64)
  }
}
