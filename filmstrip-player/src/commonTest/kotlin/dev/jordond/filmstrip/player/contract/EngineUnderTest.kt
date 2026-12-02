package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlayerEngine
import kotlin.time.Duration

interface EngineUnderTest {
  val engine: PlayerEngine

  val platformLoads: Int

  val reportsPlatformDuration: Boolean get() = false

  val platformDuration: Duration? get() = null

  suspend fun shownAt(): Duration? = null

  val namesPictureShown: Boolean get() = false

  val pauseLandsOnSlot: Boolean get() = false

  suspend fun awaitQuiet()

  fun stage(interruption: Interruption): Unit =
    throw NotImplementedError("This backend stages no interruption, so $interruption cannot be raised.")
}

class FailingItem(
  val subject: EngineUnderTest,
  val composition: Composition,
  val refusedAtLoad: Boolean = false,
  val restoreSource: () -> Unit = { },
)

enum class Interruption {
  AudioFocusLost,

  OutputRouteChanged,

  AppBackgrounded,

  AutoplayBlocked,

  IncomingCall,

  MediaServicesReset,
}

val UNSTAGEABLE_INTERRUPTIONS: Set<Interruption> =
  setOf(Interruption.IncomingCall, Interruption.MediaServicesReset)
