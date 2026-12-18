package dev.jordond.filmstrip.media3.internal.bounds

import android.content.Context
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.matchers.maps.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.lang.reflect.Modifier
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

  @Test
  fun `a read of one kind opens extractors set the way the inspector sets its own`() {
    val own =
      MediaExtractorCompat::class.java
        .getDeclaredMethod("createDefaultExtractorsFactory")
        .apply { isAccessible = true }
        .invoke(null) as DefaultExtractorsFactory

    own.settings().shouldNotBeEmpty()
    (inspectedExtractors() as DefaultExtractorsFactory).settings() shouldBe own.settings()
  }

  @Test
  fun `a read of one kind opens a path as a file and a uri through the context`() {
    val context = mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it }

    dataSourcesFor(source, context).shouldBeInstanceOf<FileDataSource.Factory>()
    dataSourcesFor(source, null).shouldBeInstanceOf<FileDataSource.Factory>()
    dataSourcesFor(MediaSource.Uri("content://clips/1"), context).shouldBeInstanceOf<DefaultDataSource.Factory>()
  }

  private fun DefaultExtractorsFactory.settings(): Map<String, Any?> =
    javaClass.declaredFields
      .filter { !Modifier.isStatic(it.modifiers) && it.type.isPrimitive }
      .associate { it.name to it.apply { isAccessible = true }.get(this) }
}
