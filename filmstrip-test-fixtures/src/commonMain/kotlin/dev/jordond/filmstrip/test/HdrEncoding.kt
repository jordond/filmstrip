package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.CapabilitiesResult
import dev.jordond.filmstrip.Filmstrip
import kotlin.test.fail

public fun CapabilitiesResult.encodesHdr(): Boolean =
  when (this) {
    is CapabilitiesResult.Success -> capabilities.supportsHdrEncoding
    is CapabilitiesResult.Failure -> fail("the capabilities query failed: $error")
  }

public suspend fun Filmstrip.encodesHdr(): Boolean = capabilities().encodesHdr()
