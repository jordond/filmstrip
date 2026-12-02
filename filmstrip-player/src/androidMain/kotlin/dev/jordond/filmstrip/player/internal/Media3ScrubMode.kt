package dev.jordond.filmstrip.player.internal

import android.os.Handler

internal class Media3ScrubMode(
  private val handler: Handler,
  private val holdsOff: () -> Boolean = { false },
  private val onEnded: () -> Unit = {},
  private val setEnabled: (Boolean) -> Unit,
) {
  @Volatile
  private var scrubbing = false

  @Volatile
  private var shuttling = false

  /**
   * Whether a scrub or a shuttle is under way.
   */
  val active: Boolean get() = scrubbing || shuttling

  /**
   * Whether the player standing now was put in the mode. Read and written on the player's thread only.
   */
  var entered: Boolean = false
    private set

  fun scrubbingChanged(scrubbing: Boolean) {
    this.scrubbing = scrubbing
    apply()
  }

  fun shuttlingChanged(shuttling: Boolean) {
    this.shuttling = shuttling
    apply()
  }

  /**
   * Puts a player that has just replaced the one standing in the mode a scrub or a shuttle under way asked for. A fresh
   * player starts out of it. Called on the player's thread.
   */
  fun carry() {
    entered = false
    enter()
  }

  /**
   * Puts the player in the mode when a scrub or a shuttle is under way and it was held out of it. Called on the
   * player's thread, behind a seek handed to the player.
   */
  fun enter() {
    if (active && !entered) set(true)
  }

  private fun apply() {
    val enabled = active
    handler.post {
      if (!enabled || !holdsOff()) set(enabled)
      if (!enabled) onEnded()
    }
  }

  private fun set(enabled: Boolean) {
    entered = enabled
    setEnabled(enabled)
  }
}
