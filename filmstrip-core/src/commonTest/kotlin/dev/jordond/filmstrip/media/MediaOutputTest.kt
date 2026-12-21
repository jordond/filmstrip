package dev.jordond.filmstrip.media

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.test.Test

class MediaOutputTest {
  @Test
  fun `a file reads back as the path it was written to`() {
    MediaOutput.File("/exports/out.mp4").toSourceOrNull() shouldBe MediaSource.Path("/exports/out.mp4")
  }

  @Test
  fun `a platform uri reads back as the uri it was written to`() {
    MediaOutput.Uri("content://media/external/video/media/42").toSourceOrNull() shouldBe
      MediaSource.Uri("content://media/external/video/media/42")
  }

  @Test
  fun `an object url reads back as a uri source`() {
    MediaOutput.ObjectUrl("blob:https://example.com/1").toSourceOrNull() shouldBe
      MediaSource.Uri("blob:https://example.com/1")
  }

  @Test
  fun `a download leaves nothing to read back`() {
    MediaOutput.Download("out.mp4").toSourceOrNull().shouldBeNull()
  }

  @Test
  fun `arms holding the same string are not equal`() {
    MediaOutput.File("a") shouldBe MediaOutput.File("a")
    MediaOutput.File("a") shouldNotBe MediaOutput.Uri("a")
    MediaOutput.ObjectUrl("a") shouldNotBe MediaOutput.Download("a")
  }
}
