package dev.jordond.filmstrip.media3.internal

import android.media.MediaExtractor
import android.text.TextUtils
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.bounds.readClips
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.just
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.runs
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ClipReadsUnreadTest : Media3FrameGridCase() {
  @BeforeTest
  fun stubTextUtils() {
    mockkStatic(TextUtils::class)
    every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
    mockkConstructor(MediaExtractor::class)
    every { anyConstructed<MediaExtractor>().setDataSource(any<String>()) } throws IOException("missing")
    every { anyConstructed<MediaExtractor>().release() } just runs
  }

  @Test
  fun `a clip whose container cannot be read leaves its window unread`() {
    val clip = clip(source = "/nowhere/missing.mp4", length = 1.seconds, at = Duration.ZERO, start = Duration.ZERO)

    val reads = runBlocking { composition(listOf(clip), frameRate = FrameRate.of(30)).readClips() }

    reads.readsEveryWindow shouldBe false
    reads[clip] shouldBe null
  }
}
