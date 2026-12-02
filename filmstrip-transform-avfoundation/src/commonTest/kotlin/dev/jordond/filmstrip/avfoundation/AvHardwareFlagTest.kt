package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.writer.hardwareFlag
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class AvHardwareFlagTest {
  @Test
  fun `a session answer wins and an untagged codec with no answer is unknown`() {
    val rows =
      listOf(
        Triple(true, false, true),
        Triple(false, true, false),
        Triple(null, true, true),
        Triple(null, false, null),
      )

    for ((session, listed, expected) in rows) {
      withClue("session $session, listed $listed") { hardwareFlag(session, listed) shouldBe expected }
    }
  }
}
