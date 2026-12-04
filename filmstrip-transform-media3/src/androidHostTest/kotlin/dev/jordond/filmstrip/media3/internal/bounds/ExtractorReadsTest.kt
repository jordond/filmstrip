package dev.jordond.filmstrip.media3.internal.bounds

import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith

class ExtractorReadsTest {
  private class FakeExtractor(
    val opens: () -> Boolean = { true },
  ) {
    var released = false
  }

  private val source = MediaSource.Path("/clip.mp4")

  private suspend fun <T> FakeExtractor.reading(read: suspend FakeExtractor.() -> T?): T? =
    source.readOpened({ this }, { opens() }, { released = true }, read)

  @Test
  fun `a read returns its value and releases`() =
    runTest {
      val extractor = FakeExtractor()

      extractor.reading { 7 } shouldBe 7
      extractor.released shouldBe true
    }

  @Test
  fun `a source with no extractor read is null`() =
    runTest {
      val extractor = FakeExtractor(opens = { false })

      extractor.reading { 7 }.shouldBeNull()
      extractor.released shouldBe true
    }

  @Test
  fun `an open the platform refuses is null`() =
    runTest {
      val extractor = FakeExtractor(opens = { throw IOException("unrecognised") })

      extractor.reading { 7 }.shouldBeNull()
      extractor.released shouldBe true
    }

  @Test
  fun `an in-memory source that cannot be written is null`() =
    runTest {
      val extractor = FakeExtractor(opens = { throw MediaBytesFileFailure("bytes", "disk full") })

      extractor.reading { 7 }.shouldBeNull()
    }

  @Test
  fun `an IOException from a read is null`() =
    runTest {
      FakeExtractor().reading<Int> { throw IOException("gone") }.shouldBeNull()
    }

  @Test
  fun `a bug in a read propagates and still releases`() =
    runTest {
      val extractor = FakeExtractor()

      assertFailsWith<IllegalStateException> { extractor.reading<Int> { error("ours") } }
      extractor.released shouldBe true
    }

  @Test
  fun `a bug in an open propagates`() =
    runTest {
      val extractor = FakeExtractor(opens = { throw IllegalArgumentException("ours") })

      assertFailsWith<IllegalArgumentException> { extractor.reading { 7 } }
      extractor.released shouldBe true
    }

  @Test
  fun `cancellation propagates`() =
    runTest {
      assertFailsWith<CancellationException> { FakeExtractor().reading<Int> { throw CancellationException("stop") } }
    }
}
