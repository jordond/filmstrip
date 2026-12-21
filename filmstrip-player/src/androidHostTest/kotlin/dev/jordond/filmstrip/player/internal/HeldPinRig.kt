package dev.jordond.filmstrip.player.internal

import android.os.Handler
import androidx.media3.common.Player
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.preview.KeySeekReach
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class HeldPinRig(
  scope: TestScope,
  var playing: Boolean,
  var scrubbing: Boolean = false,
  private val deferred: Boolean = false,
  restingMs: Long = FIRST_AT.inWholeMilliseconds,
  playbackDeferred: Boolean = false,
  holdsLater: Boolean = false,
  restsThroughReplay: Boolean = false,
  gate: RouteSeekGate? = null,
  splitsLeads: Boolean = false,
  real: ResolvedComposition? = null,
  private val rate: FrameRate = FrameRate.of(RATE),
  private val heldFirstSlot: (Duration) -> Duration = { firstSlotOf(it) },
) {
  val pins = mutableListOf<Duration?>()
  var references: (Duration) -> List<Duration> = { emptyList() }
  var hidden: ClosedRange<Duration>? = null
  var reseek: (() -> Unit)? = null
  val keyReach = KeySeekReach()
  val reachAtSeek = mutableListOf<Long>()
  var showsFrames = true
  var length: Duration = LENGTH
  var resting: Duration? = null
  var nearest: suspend (
    Duration,
  ) -> NearestSeekLanding = { NearestSeekLanding(composition.seekLandingOf(it), onKey = false) }
  var drawn: Duration? = null
  private val playbackQueued = ArrayDeque<Runnable>()

  fun runPlayback(turns: Int = Int.MAX_VALUE) {
    var left = turns
    while (playbackQueued.isNotEmpty() && left-- > 0) playbackQueued.removeFirst().run()
  }

  private val playback =
    mockk<Handler>()
      .also {
        every { it.post(any()) } answers {
          playbackQueued += firstArg<Runnable>()
          true
        }
      }.takeIf { playbackDeferred }
  var platformMs: Long = FIRST_AT.inWholeMilliseconds
  private val queued = ArrayDeque<Runnable>()

  fun runQueued() {
    while (queued.isNotEmpty()) queued.removeFirst().run()
  }

  private val handler =
    mockk<Handler>().also {
      every { it.post(any()) } answers {
        if (deferred) queued += firstArg<Runnable>() else firstArg<Runnable>().run()
        true
      }
    }

  val player =
    mockk<Player>().also {
      every { it.currentPosition } returns restingMs
      every { it.playbackState } returns Player.STATE_READY
      every { it.isPlaying } returns false
      every { it.playWhenReady } answers { playing }
      every { it.playWhenReady = any() } answers { playing = firstArg() }
      every { it.seekTo(any<Long>()) } answers {
        reachAtSeek += keyReach.reachUsFor(PRIMARY_TRACK)
        Unit
      }
    }

  private val composition =
    real
      ?: mockk<ResolvedComposition>().also {
        every { it.duration } answers { length }
        every { it.frameRate } returns rate
      }

  val pin =
    Media3HeldPin(
      player = { player },
      frameRate = { rate },
      firstSlotOf = heldFirstSlot,
      pinSlot = { pins += it },
      drawn = { drawn },
    )

  val seeks =
    Media3SeekCoordinator(
      scope = scope,
      handler = handler,
      player = { player },
      playback = { playback },
      resolved = { composition },
      guard = WrapGuard(),
      platformPositionMs = { platformMs },
      loopWrap = { null },
      scrubbing = { this.scrubbing },
      showsFrames = { showsFrames },
      onIssued = { },
      onRedirected = { },
      firstSlotOf = heldFirstSlot,
      shutterReferencesOf = { references(it) },
      hideFrames = { from, until, reseek ->
        hidden = from..until
        this.reseek = reseek.takeIf { splitsLeads }
        splitsLeads
      },
      showFrames = { hidden = null },
      restsThroughReplay = { restsThroughReplay },
      holdsLaterSlots = { holdsLater && holdsLaterSlots(it, rate, heldFirstSlot) },
      pin = pin,
      resting = { resting },
      playWanted = { playing },
      gate = { gate },
      onRepresented = { },
      nearestLanding = { nearest(it) },
      keyReach = keyReach,
    )

  companion object {
    private fun firstSlotOf(slot: Duration): Duration = if (slot in FIRST_AT..<AFTER_AT) FIRST_AT else slot

    const val RATE = 30
    const val CLOCK_BEHIND_MS = 40L
    const val ELSEWHERE_MS = 100L
    val LENGTH = 3.seconds
    val FIRST_AT = outputSlotTime(20, FrameRate.of(RATE))
    val HELD_AT = outputSlotTime(21, FrameRate.of(RATE))
    val LATER_AT = outputSlotTime(22, FrameRate.of(RATE))
    val AFTER_AT = outputSlotTime(23, FrameRate.of(RATE))
    val INTO_SLOT = 10.milliseconds
  }
}
