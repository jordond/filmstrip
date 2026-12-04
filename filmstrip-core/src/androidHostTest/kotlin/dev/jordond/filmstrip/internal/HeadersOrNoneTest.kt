package dev.jordond.filmstrip.internal

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class HeadersOrNoneTest {
  @Test
  fun `headers that read are kept`() {
    val read = MovieHeaders(2.seconds, emptyList())

    headersOrNone { read } shouldBeSameInstanceAs read
  }

  @Test
  fun `a file that cannot be read has no headers`() {
    headersOrNone { throw IOException("gone") } shouldBe MovieHeaders.None
    headersOrNone { throw FileNotFoundException("gone") } shouldBe MovieHeaders.None
  }

  @Test
  fun `a uri the app may not open has no headers`() {
    headersOrNone { throw SecurityException("no grant") } shouldBe MovieHeaders.None
  }

  @Test
  fun `a bug in the header parser propagates`() {
    assertFailsWith<IllegalStateException> { headersOrNone { error("ours") } }
    assertFailsWith<IndexOutOfBoundsException> { headersOrNone { throw IndexOutOfBoundsException() } }
  }
}
