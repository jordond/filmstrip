package dev.jordond.filmstrip.player.internal

internal class AvCallbackBoundary(
  private val onBroken: (Throwable) -> Unit,
) {
  fun guard(block: () -> Unit): Boolean =
    try {
      block()
      true
    } catch (
      @Suppress("TooGenericExceptionCaught") kotlinNativeAbortsAcrossObjcFrame: Throwable,
    ) {
      onBroken(kotlinNativeAbortsAcrossObjcFrame)
      false
    }
}
