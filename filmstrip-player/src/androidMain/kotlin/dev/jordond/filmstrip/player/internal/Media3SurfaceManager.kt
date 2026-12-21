package dev.jordond.filmstrip.player.internal

import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.TextureView
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.geometry.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

@ExperimentalApi
internal class Media3SurfaceManager(
  private val scope: CoroutineScope,
  private val handler: Handler,
  private val player: () -> PreviewOutput?,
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

  val routeOutput = RouteOutput()

  private var bufferSize: Size? = null

  private var lostDrawn = false

  @Volatile
  var shown: Boolean = false
    private set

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
    attach(SurfaceViewTarget(view, routeOutput))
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

  fun attachSurface(target: SurfaceTarget) {
    checkMainThread()
    attach(target)
    scope.launch { onTargetMoved() }
  }

  fun detachTarget(
    key: Any,
    cleared: () -> Unit = {},
  ) {
    checkMainThread()
    detach(key, cleared)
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
      val previous = attached
      val drawnBefore = if (previous != null) drawnOnto() else lostDrawn
      lostDrawn = false
      attached = target
      val standing = player()
      if (standing != null && previous != null) previous.replacedBy(target, standing)
      standing?.let(target::applyTo)
      shown = true
      onSurface()
      applications++
      if (standing != null && attachSeeksBack(drawnBefore, graphUp(), standing.drawsOnItsOwn)) {
        seekBack(SurfaceChange.Handed)
      }
    }
  }

  fun detach(
    key: Any,
    cleared: () -> Unit = {},
  ) {
    val preview = previewTarget
    if (preview?.key === key) {
      preview.stopListening()
      previewTarget = null
      scope.launch { bufferSize = null }
    }
    val posted =
      handler.post {
        val target = attached?.takeIf { it.key === key }
        if (target == null) {
          cleared()
          return@post
        }
        attached = null
        shown = false
        lostDrawn = drawnOnto()
        val standing = player()
        try {
          standing?.let(target::clearFrom)
        } finally {
          cleared()
        }
        scope.launch { onDetached() }
        standing?.let { act(it, target, SurfaceChange.Lost) }
      }
    if (!posted) cleared()
  }

  /**
   * Lets go of the attached view as the player goes away. Player thread only.
   */
  fun release() {
    attached?.release(player())
    attached = null
    shown = false
    lostDrawn = false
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
      if (change == SurfaceChange.Lost) shown = false
      if (change == SurfaceChange.Handed) {
        shown = true
        onSurface()
      }
      if (refusedByRouteWriter(change, buffer, rendered(), writerPinsBuffer())) return@post
      act(standing, target, change)
    }
  }

  private fun act(
    standing: PreviewOutput,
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
        standing.redrawLastFrame()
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

internal val Media3PlayerEngine.surfaceApplications: Int get() = surfaces.applications

internal val Media3PlayerEngine.surfaceRedraws: Int get() = surfaces.redraws

internal val Media3PlayerEngine.surfaceRepresents: Int get() = surfaces.represents

internal fun refusedByRouteWriter(
  change: SurfaceChange,
  buffer: Size?,
  frame: Size?,
  writerPinsBuffer: Boolean,
): Boolean = writerPinsBuffer && change == SurfaceChange.Handed && buffer != null && frame != null && buffer != frame
