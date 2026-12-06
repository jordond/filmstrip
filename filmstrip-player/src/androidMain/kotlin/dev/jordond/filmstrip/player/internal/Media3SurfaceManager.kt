package dev.jordond.filmstrip.player.internal

import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.CompositionPlayer
import dev.jordond.filmstrip.geometry.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

@ExperimentalApi
internal class Media3SurfaceManager(
  private val scope: CoroutineScope,
  private val handler: Handler,
  private val player: () -> CompositionPlayer?,
  private val rendered: () -> Size?,
  private val graphUp: () -> Boolean,
  private val onDetached: () -> Unit,
  private val drawnOnto: () -> Boolean,
  private val represent: (surfaceLost: Boolean) -> Unit,
  private val onTargetMoved: () -> Unit = {},
  private val writerPinsBuffer: () -> Boolean = { false },
  private val onSurface: () -> Unit = {},
) {
  /**
   * The view the player draws into. Player thread only. The surface posts its attachment across rather than writing
   * it here.
   */
  var attached: PreviewTarget? = null
    private set

  @Volatile
  var previewTarget: PreviewTarget? = null
    private set

  private var bufferSize: Size? = null

  /**
   * How many times the player has been pointed at a surface.
   *
   * One for the attachment, and one more each time the surface changed shape under it.
   */
  @Volatile
  var applications: Int = 0
    private set

  /**
   * How many times a resized surface has been asked to draw again.
   *
   * The cheap half of [applications]: media3 has the new size already and only the pixels
   * are missing.
   */
  @Volatile
  var redraws: Int = 0
    private set

  /**
   * How many times a player that was not playing was seeked back to the slot it held, as its surface went or as it
   * was handed another.
   */
  @Volatile
  var represents: Int = 0
    private set

  /**
   * Draws into [view] from now on, replacing whatever surface the player was pointed at.
   *
   * A player rebuilt for a different video graph takes the same view with it.
   */
  fun attachSurfaceView(view: SurfaceView) {
    checkMainThread()
    attach(SurfaceViewTarget(view))
    scope.launch { onTargetMoved() }
  }

  /**
   * Draws into [view] from now on, through a surface the engine owns over the view's texture.
   *
   * A texture shows SDR only, so an HDR edit is planned again as a tone map, and every frame is copied once more on
   * its way to the screen.
   */
  fun attachTextureView(view: TextureView) {
    checkMainThread()
    attach(TextureViewTarget(view, handler))
    scope.launch { onTargetMoved() }
  }

  /**
   * Stops drawing into [view], leaving a view another surface has since attached alone, and releases the surface over
   * a texture.
   *
   * The next surface has to earn its own first frame, which media3 raises again as it takes over the player's video
   * output.
   */
  fun detachView(view: View) {
    checkMainThread()
    detach(view)
    scope.launch { onTargetMoved() }
  }

  private fun checkMainThread() {
    check(Looper.getMainLooper().isCurrentThread) { "A preview surface is attached and detached on the main thread." }
  }

  fun attach(target: PreviewTarget) {
    target.listen { change, buffer -> onChanged(target, change, buffer) }
    previewTarget = target

    scope.launch { fixBuffer(target, rendered()) }
    handler.post {
      val replaces = attached != null && drawnOnto()
      attached = target
      val standing = player()
      standing?.let(target::applyTo)
      onSurface()
      applications++
      if (standing != null && replaces && !standing.drawsOnItsOwn && graphUp()) seekBack(SurfaceChange.Handed)
    }
  }

  /**
   * Lets go of [view], leaving a view attached since alone.
   */
  fun detach(view: View) {
    val preview = previewTarget
    if (preview?.view === view) {
      preview.stopListening()
      previewTarget = null
      scope.launch { bufferSize = null }
    }
    handler.post {
      val target = attached?.takeIf { it.view === view } ?: return@post
      attached = null
      val standing = player()
      standing?.let(target::clearFrom)
      scope.launch { onDetached() }
      standing?.let { act(it, target, SurfaceChange.Lost) }
    }
  }

  /**
   * Lets go of the attached view as the player goes away. Player thread only.
   */
  fun release() {
    attached?.release(player())
    attached = null
  }

  /**
   * Fixes [target]'s buffer to [rendered], leaving it alone when nothing changed.
   *
   * See [previewBufferChange] for why the buffer follows the rendered frame rather than the view.
   */
  fun fixBuffer(
    target: PreviewTarget?,
    rendered: Size?,
  ) {
    if (target == null || rendered == null) return
    val next = previewBufferChange(bufferSize, rendered) ?: return
    bufferSize = next
    target.fixBuffer(next)
  }

  private fun onChanged(
    target: PreviewTarget,
    change: SurfaceChange,
    buffer: Size?,
  ) {
    handler.post {
      val standing = player() ?: return@post
      if (attached !== target) return@post
      if (change == SurfaceChange.Handed) onSurface()
      if (refusedByRouteWriter(change, buffer, rendered(), writerPinsBuffer())) return@post
      act(standing, target, change)
    }
  }

  private fun act(
    standing: CompositionPlayer,
    target: PreviewTarget,
    change: SurfaceChange,
  ) {
    when (surfaceChangeAction(graphUp(), change, standing.drawsOnItsOwn)) {
      SurfaceResize.Leave -> {}
      SurfaceResize.Reapply -> {
        target.clearFrom(standing)
        target.applyTo(standing)
        applications++
      }
      SurfaceResize.Redraw -> {
        standing.experimentalRedrawLastFrame()
        redraws++
      }
      SurfaceResize.Represent -> {
        seekBack(change)
      }
    }
  }

  private fun seekBack(change: SurfaceChange) {
    represent(change == SurfaceChange.Lost)
    represents++
  }
}

private val CompositionPlayer.drawsOnItsOwn: Boolean
  get() = playWhenReady && playbackState != Player.STATE_ENDED

internal val Media3PlayerEngine.surfaceApplications: Int get() = surfaces.applications

internal val Media3PlayerEngine.surfaceRedraws: Int get() = surfaces.redraws

internal val Media3PlayerEngine.surfaceRepresents: Int get() = surfaces.represents

internal fun refusedByRouteWriter(
  change: SurfaceChange,
  buffer: Size?,
  frame: Size?,
  writerPinsBuffer: Boolean,
): Boolean = writerPinsBuffer && change == SurfaceChange.Handed && buffer != null && frame != null && buffer != frame
