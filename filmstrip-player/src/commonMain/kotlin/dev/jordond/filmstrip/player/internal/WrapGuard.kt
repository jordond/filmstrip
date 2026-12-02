package dev.jordond.filmstrip.player.internal

internal class WrapGuard {
  private var seeking = false
  private var wrapping = false
  private var rangeMoved = false

  fun seekIssued(wrap: Boolean = false) {
    seeking = true
    wrapping = wrap
    rangeMoved = false
  }

  fun seekLanded(current: LoopWrap?): Long? {
    val redirect = if (wrapping && rangeMoved) current?.firstSlot else null
    rangeMoved = false
    if (redirect == null) {
      seeking = false
      wrapping = false
    }
    return redirect
  }

  fun rangeChanged() {
    if (wrapping) rangeMoved = true
  }

  fun mayWrap(running: Boolean): Boolean = running && !seeking

  fun reset() {
    seeking = false
    wrapping = false
    rangeMoved = false
  }
}
