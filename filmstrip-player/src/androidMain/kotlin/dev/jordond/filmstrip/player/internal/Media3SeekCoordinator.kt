package dev.jordond.filmstrip.player.internal

import android.os.Handler
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.media3.internal.preview.KeySeekReach
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@ExperimentalApi
internal class Media3SeekCoordinator(
  private val scope: CoroutineScope,
  private val handler: Handler,
  private val player: () -> Player?,
  private val playback: () -> Handler?,
  private val resolved: () -> ResolvedComposition?,
  private val guard: WrapGuard,
  private val platformPositionMs: () -> Long,
  private val loopWrap: () -> LoopWrap?,
  private val showsFrames: () -> Boolean,
  private val scrubbing: () -> Boolean,
  private val inScrubbingMode: () -> Boolean = { true },
  private val enterScrubbingMode: () -> Unit = {},
  private val onIssued: () -> Unit,
  private val onRedirected: (Duration) -> Unit,
  private val firstSlotOf: (Duration) -> Duration = { it },
  private val holdsLaterSlots: (Duration) -> Boolean = { false },
  private val shutterReferencesOf: (Duration) -> List<Duration> = { emptyList() },
  private val hideFrames: (from: Duration, until: Duration, reseek: () -> Unit) -> Boolean = { _, _, _ -> false },
  private val showFrames: () -> Unit = {},
  private val restsThroughReplay: () -> Boolean = { false },
  private val pin: Media3HeldPin = Media3HeldPin(player, { resolved()?.frameRate }, firstSlotOf),
  private val resting: () -> Duration? = { null },
  private val restingAt: (Duration) -> Duration = { it },
  private val playWanted: () -> Boolean = { true },
  private val gate: () -> RouteSeekGate? = { null },
  private val onRepresented: () -> Unit,
  private val nearestLanding: suspend (position: Duration) -> NearestSeekLanding = {
    NearestSeekLanding(resolved()?.seekLandingOf(it) ?: it, onKey = false)
  },
  val keyReach: KeySeekReach = KeySeekReach(),
) {
  private var completion: ((Duration) -> Unit)? = null

  private var representing = false

  private var landsUnseen = false

  private var landsHanded = false

  /**
   * Where the seek in flight is going, or null when none is.
   */
  var target: Duration? = null
    private set

  var landing: Duration? = null

  private var mediaLanding: Duration? = null

  private var restsOnSeek = false

  private var playPending = false

  /**
   * Whether the player has played since the last seek it was handed, or was handed none. It may be playing still. Read
   * on the player's thread.
   */
  val playedSinceSeek: Boolean get() = !restsOnSeek

  /**
   * Rests the playhead on [slot], which media3 reads from [media], as a new graph starts there.
   */
  fun rest(
    slot: Duration,
    media: Duration,
  ): Int {
    landing = slot
    mediaLanding = media
    floor.clear()
    return serial
  }

  fun open(
    standing: Player,
    slot: Duration,
    media: Duration,
    plays: Boolean,
    rested: Int,
  ): Long {
    hiddenLead = null
    val mediaMs = media.toMediaMs()
    if (plays) return mediaMs
    val gate = gate()
    val referencesMs =
      referencesOf(slot, media, gate) {
        handler.post {
          if (serial != rested) return@post
          readsFrom(media, rested)
          standing.seekTo(mediaMs)
        }
      }.map { it.toMediaMs() }
    val opensMs = referencesMs.firstOrNull() ?: return mediaMs
    hiddenLead = HiddenLead(opensMs, mediaMs)
    nudge.through(referencesMs)
    readsFrom(opensMs.milliseconds, rested)
    gate?.openThrough(standing, referencesMs, mediaMs) { readsFrom(media, rested) }
    return opensMs
  }

  private fun readsFrom(
    media: Duration,
    issued: Int,
  ) {
    scope.launch { if (issued == serial) mediaLanding = media }
  }

  private var serial = 0

  private var issues = 0

  /**
   * The serial of the seek media3 was handed last. Read and written on the player's thread only.
   */
  var playerSerial: Int = 0
    private set

  private val nudge = Media3SeekNudge()

  private val drawnSeeks = Media3DrawnSeeks()

  private var hiddenLead: HiddenLead? = null

  private var startsBehind: Int? = null

  /**
   * The accuracy the last seek was asked at.
   *
   * An exact seek goes to the slot its position lands on. A nearest one goes to the slot of a sync sample in reach when
   * it snaps to one.
   */
  var lastAccuracy: SeekAccuracy = SeekAccuracy.Exact
    private set

  private val floor = Media3PlayheadFloor(resting, playWanted)

  fun position(): Duration = target ?: positionAt(platformPositionMs())

  /**
   * The slot the last replay was for, or null where a seek or a new graph has moved the playhead since.
   */
  fun replayed(): Duration? = floor.replayed()

  private fun positionAt(clockMs: Long): Duration =
    floor.read(clockMs, restingAt(playheadOf(clockMs, landing, mediaLanding)))

  /**
   * How many seeks were asked for, counted on the engine's dispatcher.
   *
   * A play reads it as it is asked for, so a replay can tell a seek asked after the play from one asked before it.
   */
  var seeksAsked: Long = 0
    private set

  /**
   * Seeks to the slot [position] lands on and calls [onComplete] once media3 has landed there.
   *
   * @param wrap Whether the chase marked this seek as a loop wrap.
   */
  fun seek(
    position: Duration,
    accuracy: SeekAccuracy,
    wrap: Boolean,
    onComplete: (landed: Duration) -> Unit,
  ) {
    val loaded = resolved()
    if (loaded == null) {
      onComplete(position)
      return
    }

    seeksAsked++
    lastAccuracy = accuracy
    guard.seekIssued(wrap = wrap)
    representing = false
    landsUnseen = false
    landsHanded = false
    completion = onComplete
    if (accuracy == SeekAccuracy.Exact) {
      issue(loaded.seekLandingOf(position))
      return
    }

    target = loaded.seekLandingOf(position)
    onIssued()
    val ticket = ++issues
    scope.launch {
      val landing = nearestLanding(position)
      if (ticket != issues) return@launch
      issue(landing.time, keyAt = landing.keyAt.takeIf { landing.onKey }, sourceSpan = landing.sourceSpan)
    }
  }

  /**
   * Seeks back to the slot the preview holds, so it is the frame media3 draws next.
   *
   * A seek in flight is handed over again and answers the chase as it would have. With none in flight the slot the
   * playhead reports is seeked to, which for a paused player is the frame it drew last and not where media3's clock
   * stopped, and nothing but [onRepresented] hears it land. The player is read once the playback thread has said all
   * it had to, since a player paused a moment ago still reports an estimate.
   *
   * @param surfaceLost Whether this is for a surface that just went, rather than one the player was handed. A player
   * told to play by the time the seek back would be issued is left to play, since it has no paused frame to keep and
   * the seek would take it back to the slot it rested on.
   * @param ended Whether the player ran to its end. media3 still means to play there, and would play the last slot out
   * again from the seek back, so it is stopped first and the seek only draws that slot. The last slot is drawn whatever
   * frame the play drew last, since a player too slow to keep up drops the frames late at the end and stops short of
   * it, while the playhead of an ended player reads the end.
   * @param whilePaused Whether a player told to play since is left to play.
   */
  fun represent(
    surfaceLost: Boolean,
    ended: Boolean = false,
    whilePaused: Boolean = surfaceLost,
  ) {
    handler.post {
      if (ended) player()?.playWhenReady = false
      val playback = playback()
      playback.run {
        handler.post {
          val standing = player() ?: return@post
          if (whilePaused && !ended && (standing.playWhenReady || playPending)) return@post
          val restingMs = standing.currentPosition
          scope.launch { representFrom(restingMs, surfaceLost, ended) }
        }
      }
    }
  }

  /**
   * Starts the player, replaying the held sample it rests on where [at] is in a later slot of one and it was paused, or
   * in its first slot where the preview drew none of the later ones while it rested there.
   *
   * Called on the player's thread, in the order it was asked for among the plays and pauses. A seek issued just before
   * reaches the player two hops later, so it can be handed over after this, and pins nothing since the player is
   * playing by then. Only a paused player has drawn nothing but the slot it rests on, so a play asked for while one is
   * already under way draws the sample as it goes and is not sent back to the sample's first slot, which would be a
   * seek that flushes what is playing.
   *
   * A replay starts the player in the same task that hands its seek over, right behind the seek, so the player draws
   * nothing from where it rested before the seek takes it back. Behind the seek gate with a surface showing frames it
   * starts once the seek's first frame was drawn instead, so the frames after it reach the screen at their own times.
   * Until then the play is pending, and a pause clears it.
   *
   * @param at Where the playhead read as the play was asked for. A player that played its way there reads a time inside
   * a slot, so it is the slot [at] lands on that is looked up. At or past the end there is nothing left to play, so
   * nothing is replayed, though the last slot is the nearest one to land on.
   * @param asked [seeksAsked] as the play was asked for, so a seek asked after it takes over from the replay.
   */
  fun resume(
    at: Duration,
    asked: Long,
  ) {
    floor.played()
    val standing = player()
    val wasPlaying = standing?.playWhenReady == true || playPending
    val loaded = resolved()
    val slot = loaded?.seekLandingOf(at) ?: at
    val leads = standing != null && hiddenLead?.seekedMs == standing.currentPosition
    val replays =
      !wasPlaying && (loaded == null || at < loaded.duration) &&
        (firstSlotOf(slot) != slot || holdsLaterSlots(slot) || leads)
    if (!replays || !restsThroughReplay()) unpin()
    if (!replays) {
      if (!playPending) standing?.playWhenReady = true
      return
    }
    playPending = true
    scope.launch { replay(slot, asked, leads) }
  }

  /**
   * Stops the player and pins the preview to the slot it rests on. Called on the player's thread.
   *
   * The pin starts at [at], the slot read as the pause was asked for, and [stopped] moves it to the frame on the
   * surface.
   */
  fun pause(at: Duration) {
    playPending = false
    startsBehind = null
    pin.pin(at)
    player()?.playWhenReady = false
    stopped()
  }

  /**
   * Hears that the player was stopped, by a pause or by media3 itself, as it is when the audio focus goes. Called on
   * the player's thread.
   *
   * A frame the player had released before it stopped is drawn after that, so once the playback thread has stopped the
   * pin is moved to the frame on the surface, which is the slot the playhead reports. The playback thread says which
   * seek that frame was drawn after, so a frame from before a seek handed over since is left to that seek.
   */
  fun stopped() {
    playback().run {
      val drawnAfter = drawnSeeks.drawn
      handler.post {
        pin.settle(drawnAfter, playerSerial)
        showKeptBack()
      }
    }
  }

  /**
   * Hears that the preview kept a frame back for the one after it. Called on the thread that draws.
   *
   * A player that was stopped by then draws no frame after it, so the slot on the surface is seeked back to, and media3
   * holds that slot's frame again rather than the one kept back.
   */
  fun keptBack() {
    handler.post { showKeptBack() }
  }

  private fun showKeptBack() {
    if (player()?.playWhenReady != false || playPending) return
    if (gate()?.takeKeptBack() == true) represent(surfaceLost = false, whilePaused = true)
  }

  /**
   * Hears that the player was started, by the engine or by media3's own controls. Called on the player's thread.
   *
   * A scrub under way keeps the pin its seeks set, since scrubbing mode stops the player on the frame each one lands
   * on, and lets go of it as the scrub ends. A play asked for in a scrub can start the player after its seek was
   * handed over, so letting go here would leave a later slot of a hold undrawn.
   */
  fun started() {
    floor.played()
    if (!scrubbing()) unpin()
  }

  /**
   * Lets go of the slot a paused player was pinned to, as it is about to play. Called on the player's thread. A seek
   * handed over after it finds the player playing and pins nothing.
   */
  fun unpin() {
    pin.release()
    restsOnSeek = false
  }

  /**
   * Seeks back to the first slot of the sample the player rests on, so a player about to play draws every later slot of
   * it, and starts the player behind that seek. Nothing but the playhead hears it land. A seek in flight is left to
   * carry on, since it is handed over after the pin was let go of, and the player is started at once. A seek back to a
   * held slot in flight, a replay among them, is one the player has to draw before it plays, so there the play waits
   * until that seek was handed over, and a replay takes it on itself. A seek asked after the play takes the player
   * somewhere else, so there is nothing to replay and the player is started behind that seek.
   *
   * @param asked [seeksAsked] as the play was asked for.
   */
  fun replay(
    slot: Duration,
    asked: Long,
    leads: Boolean = false,
  ) {
    if (asked != seeksAsked) {
      handler.post(::startPendingPlay)
      return
    }
    target?.takeIf { leads }?.let {
      issue(it, fresh = true, keepsCarry = true, starts = true)
      return
    }
    if (representing) {
      roundTrip { startPendingPlay() }
      return
    }
    if (target != null) {
      handler.post(::startPendingPlay)
      return
    }
    floor.raiseTo(slot)
    guard.seekIssued(wrap = false)
    representing = true
    completion = {}
    issue(slot, fresh = true, keepsCarry = true, starts = true)
  }

  /**
   * Hands over the play still pending, for a new player to take on. Called on the player's thread.
   *
   * @return Whether a play was pending.
   */
  fun takePendingPlay(): Boolean = playPending.also { playPending = false }

  private fun startPendingPlay() {
    if (!takePendingPlay()) return
    if (!scrubbing()) unpin()
    player()?.playWhenReady = true
  }

  fun lead(slot: Duration) {
    if (target != null || representing) return
    guard.seekIssued(wrap = false)
    representing = true
    completion = {}
    issue(slot, fresh = true, keepsCarry = true)
  }

  private fun representFrom(
    restingMs: Long,
    surfaceLost: Boolean,
    ended: Boolean,
  ) {
    val loaded = resolved() ?: return
    if (representing) return
    val inFlight = target
    if (inFlight == null) {
      guard.seekIssued(wrap = false)
      representing = true
      landsUnseen = surfaceLost
      completion = { onRepresented() }
    }
    landsHanded = !surfaceLost
    val resting = if (ended) loaded.duration else positionAt(restingMs)
    issue(inFlight ?: loaded.seekLandingOf(resting), fresh = true, keepsCarry = !ended)
  }

  private fun issue(
    target: Duration,
    fresh: Boolean = false,
    keepsCarry: Boolean = false,
    starts: Boolean = false,
    keyAt: Duration? = null,
    sourceSpan: (from: Duration, to: Duration) -> Duration = { from, to -> to - from },
  ) {
    val issued = ++serial
    issues++
    this.target = target
    if (!keepsCarry) floor.clear()
    landing = target
    val media = firstSlotOf(target)
    val keyRead = keyAt?.let { minOf(media, it) }
    val mediaAt = keyRead?.toMediaMs()?.milliseconds ?: media
    mediaLanding = mediaAt
    val reach = keyRead?.let { keySeekReach(mediaAt, it, sourceSpan) }
    val scrubbed = scrubbing()
    onIssued()

    val onKey = keyAt != null
    roundTrip { playback -> handOver(issued, target, media, mediaAt, reach, playback, fresh, scrubbed, starts, onKey) }
  }

  private fun roundTrip(block: (playback: Handler?) -> Unit) {
    handler.post {
      val playback = playback()
      playback.run { handler.post { block(playback) } }
    }
  }

  private fun handOver(
    issued: Int,
    target: Duration,
    media: Duration,
    mediaAt: Duration,
    reach: Duration?,
    playback: Handler?,
    fresh: Boolean,
    scrubbed: Boolean,
    starts: Boolean,
    onKey: Boolean,
  ) {
    keyReach.clear()
    val standing = player()
    if (standing == null) {
      if (starts) playPending = false
      scope.launch { settle(issued) }
      return
    }

    playerSerial = issued
    val positionMs = mediaAt.toMediaMs()
    val plays = starts && playPending
    val playWanted = standing.playWhenReady || plays
    val pinned = heldSlotOf(target, media, playWanted, scrubbed && scrubbing())
    val resting = restingSlotOf(target, playWanted, scrubbed && scrubbing())
    val inMode = inScrubbingMode()
    val snaps = scrubbed && onKey
    val fresh = fresh || (scrubbed && !inMode)
    val scrubbed = scrubbed && inMode
    val moved = pin.moveTo(pinned, resting)
    val idle = !standing.isPlaying
    val awaits = { if (idle) playback.run { drawnSeeks.await(issued) } }
    val gate = gate()
    val shows = showsFrames() || landsHanded
    val leads = resting != null && !snaps && shutterReferencesOf(target).isNotEmpty()
    val rests = !fresh && !moved && restsOnSeek && !leads
    val skipped = rests && standing.skipsSeekTo(positionMs, shownMsOf(standing))
    if (!skipped) showFrames()
    val references =
      if (leads) {
        referencesOf(target, media, gate) {
          handler.post {
            if (playerSerial != issued) return@post
            readsFrom(mediaAt, issued)
            standing.seekTo(positionMs)
          }
        }
      } else {
        emptyList()
      }
    val hiddenMs = references.firstOrNull()?.takeIf { gate == null }?.toMediaMs()
    val seekMs = hiddenMs ?: positionMs
    if (!skipped) hiddenLead = hiddenMs?.let { HiddenLead(it, positionMs) }
    hiddenMs?.let { readsFrom(it.milliseconds, issued) }
    val nudged =
      if (references.isNotEmpty()) {
        gate == null && standing.skipsSeekTo(seekMs)
      } else if (shows) {
        seekGoesThroughNudge(fresh, skipped, standing.isPlaying, scrubbed, standing.currentPosition == positionMs)
      } else {
        gate != null && !skipped && standing.skipsSeekTo(positionMs)
      }
    val start = { if (plays && takePendingPlay()) standing.playWhenReady = true }
    val referencesMs = if (gate == null) emptyList() else references.map { it.toMediaMs() }
    val nudgeMs = if (nudged) seekNudgeMs(seekMs) else null
    nudge.through(referencesMs + listOfNotNull(nudgeMs))
    reach?.takeIf { hiddenMs == null }?.let { keyReach.arm(it.inWholeMicroseconds, PRIMARY_TRACK) }
    if (gate == null) {
      awaits()
      nudgeMs?.let(standing::seekTo)
      standing.seekTo(seekMs)
      start()
    } else {
      nudgeMs?.let { gate.seekTo(standing, it, onWanted = awaits) }
      if (plays && shows) {
        startsBehind = issued
        gate.seekTo(standing, positionMs, referencesMs, awaits)
      } else {
        gate.seekTo(standing, positionMs, referencesMs, awaits, start)
      }
    }
    restsOnSeek = !standing.playWhenReady && !plays
    enterScrubbingMode()
    val swallowed = gate != null && skipped && !shows
    playback.run { if (drawnSeeks.onHandled(issued, skipped) || swallowed) scope.launch { settle(issued) } }
  }

  private fun referencesOf(
    target: Duration,
    media: Duration,
    gate: RouteSeekGate?,
    reseek: () -> Unit,
  ): List<Duration> {
    val references = shutterReferencesOf(target)
    if (gate == null && references.isNotEmpty()) hideFrames(references.first(), media, reseek)
    return references
  }

  private fun shownMsOf(standing: Player): Long {
    val atMs = standing.currentPosition
    return hiddenLead?.takeIf { it.seekedMs == atMs }?.shownMs ?: atMs
  }

  /**
   * Whether a seek media3 reports landing on [positionMs] is one to answer. Called on the player's thread.
   *
   * The landing on the millisecond a seek was nudged through is not, since the seek to its target comes right behind
   * it and is the one the player rests on.
   */
  fun landsOn(positionMs: Long): Boolean = nudge.landsOn(positionMs)

  private fun Handler?.run(block: () -> Unit) {
    if (this == null) block() else post(block)
  }

  /**
   * Hears that media3 is about to draw a frame. Called on media3's playback thread.
   */
  fun frameDrawn() {
    val handled = drawnSeeks.handled
    handler.post {
      pin.settle(handled, playerSerial)
      startBehind(handled)
    }
    if (drawnSeeks.frameAfter(handled)) scope.launch { settle(handled) }
  }

  /**
   * Answers media3 accepting the seek numbered [serial], which is as much as it says when no frame reaches a surface.
   */
  fun accepted(serial: Int) {
    if (!showsFrames() || landsUnseen) settle(serial)
  }

  /**
   * Answers the seek in flight when the frames it was waiting on stopped coming, as they do when the surface goes, the
   * player fails or the graph is replaced.
   */
  fun framesStopped() {
    handler.post { startBehind(Int.MAX_VALUE) }
    settle(serial)
  }

  private fun startBehind(drawn: Int) {
    val waits = startsBehind ?: return
    if (drawn < waits) return
    startsBehind = null
    startPendingPlay()
  }

  private fun settle(serial: Int) {
    if (serial != this.serial) return
    val waiting = completion ?: return
    val redirect = guard.seekLanded(loopWrap())
    val rate = resolved()?.frameRate
    if (redirect != null && rate != null) {
      val sentOn = outputSlotTime(redirect, rate)
      issue(sentOn)
      onRedirected(sentOn)
      return
    }

    val landed = target ?: position()
    completion = null
    target = null
    representing = false
    landsUnseen = false
    landsHanded = false
    keyReach.clear()
    waiting(landed)
  }

  /**
   * Drops the seek in flight without answering it.
   */
  fun cancel() {
    issues++
    completion = null
    target = null
    floor.clear()
    representing = false
    landsUnseen = false
    landsHanded = false
  }
}

private class HiddenLead(
  val seekedMs: Long,
  val shownMs: Long,
)
