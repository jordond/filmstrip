package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.internal.platformProber
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class SolidProbeTest {
  @Test
  fun thePlatformProberAnswersASolidWithTheCommonAnswer() =
    runTest {
      val solid = MediaSource.Solid(ArgbColor(0xFF336699), 3.seconds)

      platformProber().probe(solid).shouldBeInstanceOf<ProbeResult.Success>().info shouldBe solidMediaInfoOf(solid)
    }
}
