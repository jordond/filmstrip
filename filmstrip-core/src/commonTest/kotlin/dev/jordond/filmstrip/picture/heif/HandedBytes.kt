package dev.jordond.filmstrip.picture.heif

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.fail

internal val UnturnedHeif.handed: ByteArray
  get() =
    when (this) {
      is UnturnedHeif.Handed -> bytes
      is UnturnedHeif.Refused -> fail("The rewrite was refused, since $reason")
    }

internal val RestatedHeif.restated: ByteArray
  get() =
    when (this) {
      is RestatedHeif.Restated -> bytes
      is RestatedHeif.Unrestated -> fail("The restate does not apply")
      is UnturnedHeif.Refused -> fail("The rewrite was refused, since $reason")
    }

internal val RestatedHeif.unrestated: ByteArray get() = shouldBeInstanceOf<RestatedHeif.Unrestated>().bytes

internal val UnturnedHeif.dropped: ByteArray get() = shouldBeInstanceOf<UnturnedHeif.Dropped>().bytes

internal val UnturnedHeif.untagged: ByteArray get() = shouldBeInstanceOf<UnturnedHeif.Untagged>().bytes

internal fun UnturnedHeif.shouldBeRefused(reason: String) {
  shouldBeInstanceOf<UnturnedHeif.Refused>().reason shouldBe reason
}

internal fun RestatedHeif.shouldBeRefused(reason: String) {
  shouldBeInstanceOf<UnturnedHeif.Refused>().reason shouldBe reason
}
