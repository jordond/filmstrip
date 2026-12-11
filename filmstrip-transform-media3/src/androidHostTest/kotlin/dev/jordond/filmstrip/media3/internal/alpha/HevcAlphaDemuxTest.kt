package dev.jordond.filmstrip.media3.internal.alpha

import android.net.Uri
import android.text.TextUtils
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import dev.jordond.filmstrip.media.hevcAlphaIsKey
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.test.HevcAlphaClips
import dev.jordond.filmstrip.test.WebmAlphaClips
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

@UnstableApi
class HevcAlphaDemuxTest {
  @BeforeTest
  fun stubTextUtils() {
    mockkStatic(TextUtils::class)
    every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
  }

  @AfterTest
  fun unstubTextUtils() {
    unmockkStatic(TextUtils::class)
  }

  @Test
  fun `the ramp yields its payloads in stored order with a key every fourth frame`() {
    val payloads = generateSequence(demux()::next).toList()

    payloads.size shouldBe WebmAlphaClips.RAMP_FRAMES
    payloads.map { it.timeUs }.sorted() shouldBe List(WebmAlphaClips.RAMP_FRAMES) { it * FRAME_US }
    payloads.take(6).map { it.timeUs / FRAME_US } shouldBe listOf(0L, 4L, 2L, 1L, 3L, 8L)
    for (payload in payloads) {
      payload.isKey shouldBe (payload.timeUs / FRAME_US % HevcAlphaClips.RAMP_KEY_SPACING == 0L)
      hevcAlphaIsKey(payload.bytes.shouldNotBeNull()) shouldBe payload.isKey
    }
  }

  @Test
  fun `a seek starts at the key before it and hands out nothing shown before that key`() {
    val demux = demux()

    demux.seekTo(7 * FRAME_US)
    val after = List(6) { demux.next()!!.timeUs / FRAME_US }
    after shouldBe listOf(4L, 8L, 6L, 5L, 7L, 12L)
    demux.seekTo(22 * FRAME_US)
    demux.next()!!.timeUs shouldBe 20 * FRAME_US
    demux.seekTo(3 * FRAME_US)
    demux.next()!!.timeUs shouldBe 0L
  }

  @Test
  fun `the track's format gives the alpha's parameter sets`() {
    val samples = HevcAlphaSamples()
    val demux = demux(samples = samples)
    demux.peek()

    samples.setsOf(demux.videoFormat.shouldNotBeNull()).shouldNotBeNull()
  }

  @Test
  fun `a file that is no container is refused by name`() {
    val failure = assertFailsWith<Media3LoweringFailure> { demux(ByteArray(4096) { 7 }) }

    failure.message shouldContain SOURCE
    failure.message shouldContain "container"
  }

  private fun demux(
    bytes: ByteArray = Base64.decode(HevcAlphaClips.RAMP),
    samples: AlphaSamples = HevcAlphaSamples(),
  ): AlphaDemux =
    AlphaDemux(DataSource.Factory { ByteArrayDataSource(bytes) }, mockk<Uri>(relaxed = true), samples, SOURCE)

  private companion object {
    const val FRAME_US = 100_000L
    const val SOURCE = "ramp.mov"
  }
}
