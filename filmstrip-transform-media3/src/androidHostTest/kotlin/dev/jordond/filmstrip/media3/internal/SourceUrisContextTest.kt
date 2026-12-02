package dev.jordond.filmstrip.media3.internal

import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * What lowering an in-memory source fails with when nothing installed a Context.
 */
class SourceUrisContextTest {
  @BeforeTest
  fun forgetTheContext() {
    FilmstripContext.clear()
  }

  @Test
  fun `an in-memory source with no context fails as context missing`() {
    val failure = assertFailsWith<Media3LoweringFailure> { MediaSource.ofBytes(byteArrayOf(1, 2, 3)).toAndroidUri() }

    failure.error.shouldBeInstanceOf<FilmstripError.ContextMissing>().message shouldEndWith
      FilmstripContext.MISSING_CONTEXT
  }
}
