package androidx.media3.effect

import androidx.annotation.OptIn
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.AsyncFrame
import androidx.media3.common.video.FrameProcessor
import java.util.concurrent.Executor

@OptIn(markerClass = [ExperimentalApi::class])
internal class ItemSwitchDrain(
  private val listenerExecutor: Executor,
  private val listener: FrameProcessor.Listener,
) {
  private val lock = Any()
  private val effects = HashMap<Int, Any?>()
  private var queued = 0L
  private var composited = 0L
  private var waiting = false

  fun gate(inner: FrameProcessor): FrameProcessor = Gated(inner)

  fun compositors(inner: GlTextureFrameCompositor.Factory): GlTextureFrameCompositor.Factory =
    GlTextureFrameCompositor.Factory { objects, working, errors, executor, downstream ->
      Counted(inner.create(objects, working, errors, executor, downstream))
    }

  private fun holds(frames: List<AsyncFrame>): Boolean =
    synchronized(lock) {
      val switches =
        frames.any { frame ->
          val sequence = frame.sequence
          sequence in effects && effects[sequence] != frame.effects
        }
      (switches && composited < queued).also { if (it) waiting = true }
    }

  private fun queued(frames: List<AsyncFrame>) {
    synchronized(lock) {
      queued++
      frames.forEach { effects[it.sequence] = it.effects }
    }
  }

  private fun composited() {
    synchronized(lock) {
      composited++
      if (!waiting || composited < queued) return
      waiting = false
    }
    listenerExecutor.execute(listener::onWakeup)
  }

  private val AsyncFrame.sequence: Int
    get() = frame.metadata[DefaultGlFrameProcessor.KEY_COMPOSITION_SEQUENCE_INDEX] as? Int ?: 0

  private val AsyncFrame.effects: Any?
    get() = frame.metadata[DefaultGlFrameProcessor.KEY_ITEM_EFFECTS]

  private inner class Gated(
    private val inner: FrameProcessor,
  ) : FrameProcessor by inner {
    override fun queue(frames: List<AsyncFrame>): Boolean {
      if (holds(frames)) return false
      if (!inner.queue(frames)) return false
      queued(frames)
      return true
    }
  }

  private inner class Counted(
    private val inner: GlTextureFrameCompositor,
  ) : GlTextureFrameCompositor by inner {
    override fun queue(
      frames: List<GlTextureFrame>,
      listenerExecutor: Executor,
      wakeupListener: Runnable,
    ): Boolean {
      val only =
        frames.singleOrNull() ?: return inner.queue(frames, listenerExecutor, wakeupListener).also {
          if (it) composited()
        }
      return inner.queue(listOf(only.countedOnRelease()), listenerExecutor, wakeupListener)
    }
  }

  private fun GlTextureFrame.countedOnRelease(): GlTextureFrame =
    GlTextureFrame
      .Builder(glTextureInfo, releaseTextureExecutor) { texture ->
        releaseTextureCallback.accept(texture)
        composited()
      }.setPresentationTimeUs(presentationTimeUs)
      .setReleaseTimeNs(releaseTimeNs)
      .setFormat(format)
      .setMetadata(metadata)
      .setFenceSync(fenceSync)
      .build()
}
