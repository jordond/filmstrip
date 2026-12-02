package dev.jordond.filmstrip.media

import io.kotest.matchers.shouldBe
import kotlin.test.Test

class FileUriJvmTest {
  @Test
  fun `decodes an encoded space`() {
    filePathOf("file:///clips/my%20holiday.mp4") shouldBe "/clips/my holiday.mp4"
  }

  @Test
  fun `decodes exactly once`() {
    filePathOf("file:///clips/100%2520.mp4") shouldBe "/clips/100%20.mp4"
  }

  @Test
  fun `decodes a percent sign`() {
    filePathOf("file:///clips/100%25.mp4") shouldBe "/clips/100%.mp4"
  }

  @Test
  fun `decodes non-ascii as utf-8`() {
    filePathOf("file:///clips/caf%C3%A9.mp4") shouldBe "/clips/café.mp4"
  }

  @Test
  fun `reads both file url forms as the same path`() {
    filePathOf("file:/clips/one.mp4") shouldBe "/clips/one.mp4"
    filePathOf("file:///clips/one.mp4") shouldBe "/clips/one.mp4"
  }

  @Test
  fun `reads the scheme without regard to case`() {
    filePathOf("FILE:///clips/one.mp4") shouldBe "/clips/one.mp4"
  }

  @Test
  fun `refuses a bare path`() {
    filePathOf("/clips/one.mp4") shouldBe null
    filePathOf("/clips/my holiday.mp4") shouldBe null
  }

  @Test
  fun `refuses a scheme this platform cannot open`() {
    filePathOf("http://example.com/clips/one.mp4") shouldBe null
    filePathOf("content://media/external/video/1") shouldBe null
  }

  @Test
  fun `refuses a file url naming another host`() {
    filePathOf("file://host/clips/one.mp4") shouldBe null
  }

  @Test
  fun `refuses a file url it cannot parse`() {
    filePathOf("file:///clips/my holiday.mp4") shouldBe null
  }

  @Test
  fun `refuses a file url that names no path`() {
    filePathOf("file:clips/one.mp4") shouldBe null
  }
}
