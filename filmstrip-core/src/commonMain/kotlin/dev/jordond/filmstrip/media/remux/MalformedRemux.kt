package dev.jordond.filmstrip.media.remux

internal open class MalformedRemux(
  val reason: String,
) : Exception(reason)

internal class RemuxRefusal(
  reason: String,
) : MalformedRemux(reason)

internal fun malformedRemux(reason: String): Nothing = throw MalformedRemux(reason)

internal fun refuseRemux(reason: String): Nothing = throw RemuxRefusal(reason)
