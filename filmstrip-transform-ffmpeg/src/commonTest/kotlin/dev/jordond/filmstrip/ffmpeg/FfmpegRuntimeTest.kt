package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.FfmpegRuntime
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlin.test.Test

class FfmpegRuntimeTest {
  @Test
  fun `an equal config reaches one runtime`() {
    val first = FfmpegRuntime.of(FfmpegConfig(executablePath = SOMEWHERE))
    val second = FfmpegRuntime.of(FfmpegConfig(executablePath = SOMEWHERE))

    first shouldBeSameInstanceAs second
  }

  @Test
  fun `a different config gets a runtime of its own`() {
    val first = FfmpegRuntime.of(FfmpegConfig(executablePath = SOMEWHERE))
    val second = FfmpegRuntime.of(FfmpegConfig(executablePath = ELSEWHERE))

    first shouldNotBeSameInstanceAs second
  }

  @Test
  fun `an unshared runtime is nobody else's`() {
    val config = FfmpegConfig(executablePath = SOMEWHERE)

    FfmpegRuntime.unshared(config) shouldNotBeSameInstanceAs FfmpegRuntime.of(config)
  }

  @Test
  fun `a runtime nobody has asked for lately is dropped once the cap is passed`() {
    val stale = FfmpegConfig(executablePath = STALE)
    val dropped = FfmpegRuntime.of(stale)

    val churn = List(FfmpegRuntime.MAX_RUNTIMES) { FfmpegConfig(executablePath = "$CHURN$it/ffmpeg") }
    val newest = churn.map { FfmpegRuntime.of(it) }.last()

    FfmpegRuntime.of(stale) shouldNotBeSameInstanceAs dropped
    FfmpegRuntime.of(churn.last()) shouldBeSameInstanceAs newest
  }

  private companion object {
    const val SOMEWHERE = "/nonexistent/one/ffmpeg"
    const val ELSEWHERE = "/nonexistent/two/ffmpeg"
    const val STALE = "/nonexistent/stale/ffmpeg"
    const val CHURN = "/nonexistent/churn-"
  }
}
