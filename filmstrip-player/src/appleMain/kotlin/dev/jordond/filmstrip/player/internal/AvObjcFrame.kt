package dev.jordond.filmstrip.player.internal

internal inline fun insideObjcFrame(block: () -> Unit): Boolean =
  try {
    block()
    true
  } catch (
    @Suppress("SwallowedException", "TooGenericExceptionCaught") broken: Exception,
  ) {
    false
  }
