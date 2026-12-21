package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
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
