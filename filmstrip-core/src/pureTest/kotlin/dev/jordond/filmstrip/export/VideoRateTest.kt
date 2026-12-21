package dev.jordond.filmstrip.export

import dev.jordond.filmstrip.codec.Bitrate
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

class VideoRateTest {
  @Test
  fun aFixedRateAtZeroOrLessThrows() {
    assertFailsWith<IllegalArgumentException> { VideoRate.Fixed(Bitrate(0)) }
    assertFailsWith<IllegalArgumentException> { VideoRate.Fixed(Bitrate(-1)) }
  }

  @Test
  fun aFixedRateOfOneBitASecondIsKept() {
    VideoRate.Fixed(Bitrate(1)).bitrate shouldBe Bitrate(1)
  }

  @Test
  fun ratesCompareByWhatTheyHold() {
    VideoRate.Fixed(Bitrate.kbps(2_500)) shouldBe VideoRate.Fixed(Bitrate(2_500_000))
    VideoRate.Quality(VideoQuality.Medium) shouldBe VideoRate.Quality(VideoQuality.Medium)
    VideoRate.Quality(VideoQuality.Medium) shouldNotBe VideoRate.Quality(VideoQuality.High)
  }

  @Test
  fun aSpecLeftAloneIsOnAuto() {
    ExportSpec().videoRate shouldBe VideoRate.Auto
  }
}
