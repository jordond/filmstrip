@file:OptIn(BetaInteropApi::class)

package dev.jordond.filmstrip.player.internal

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerLayer
import platform.Foundation.NSKeyValueObservingOptionNew
import platform.Foundation.NSLock
import platform.Foundation.addObserver
import platform.Foundation.removeObserver
import platform.darwin.NSObject
import platform.objc.class_addMethod
import platform.objc.object_getClass
import platform.objc.sel_registerName

@OptIn(ExperimentalForeignApi::class)
internal class AvKeyValueObserver(
  private val boundary: AvCallbackBoundary,
  private val onChanged: () -> Unit,
) : NSObject() {
  private var player: AVPlayer? = null
  private var item: AVPlayerItem? = null
  private var layer: AVPlayerLayer? = null

  init {
    installObserveSelector(this)
    registerObserver(objcPtr().toLong(), this)
  }

  fun observePlayer(player: AVPlayer) {
    if (this.player != null) return
    this.player = player
    PLAYER_KEYS.forEach { key -> player.addObserver(this, forKeyPath = key, options = OPTIONS, context = null) }
  }

  fun observeItem(item: AVPlayerItem?) {
    detachItem()
    if (item != null) {
      ITEM_KEYS.forEach { key -> item.addObserver(this, forKeyPath = key, options = OPTIONS, context = null) }
    }
    this.item = item
  }

  fun observeLayer(layer: AVPlayerLayer?) {
    detachLayer()
    if (layer != null) {
      LAYER_KEYS.forEach { key -> layer.addObserver(this, forKeyPath = key, options = OPTIONS, context = null) }
    }
    this.layer = layer
  }

  fun dispose() {
    detachItem()
    detachLayer()
    player?.let { player -> PLAYER_KEYS.forEach { key -> player.removeObserver(this, forKeyPath = key) } }
    player = null
    registerObserver(objcPtr().toLong(), null)
  }

  private fun detachItem() {
    val observed = item ?: return
    item = null
    ITEM_KEYS.forEach { key -> observed.removeObserver(this, forKeyPath = key) }
  }

  private fun detachLayer() {
    val observed = layer ?: return
    layer = null
    LAYER_KEYS.forEach { key -> observed.removeObserver(this, forKeyPath = key) }
  }

  internal fun changed() {
    boundary.guard(onChanged)
  }
}

private val PLAYER_KEYS = listOf("timeControlStatus")

private val ITEM_KEYS = listOf("status", "playbackLikelyToKeepUp", "playbackBufferEmpty")

private val LAYER_KEYS = listOf("readyForDisplay")

@OptIn(ExperimentalForeignApi::class)
private val OPTIONS = NSKeyValueObservingOptionNew

private val observers = mutableMapOf<Long, AvKeyValueObserver>()

private var selectorInstalled = false

private val registryLock = NSLock()

private fun registerObserver(
  key: Long,
  observer: AvKeyValueObserver?,
) {
  registryLock.lock()
  try {
    if (observer == null) observers.remove(key) else observers[key] = observer
  } finally {
    registryLock.unlock()
  }
}

private fun observerFor(key: Long): AvKeyValueObserver? {
  registryLock.lock()
  try {
    return observers[key]
  } finally {
    registryLock.unlock()
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun installObserveSelector(instance: NSObject) {
  registryLock.lock()
  try {
    if (selectorInstalled) return

    val implementation =
      staticCFunction<
        COpaquePointer?,
        COpaquePointer?,
        COpaquePointer?,
        COpaquePointer?,
        COpaquePointer?,
        COpaquePointer?,
        Unit,
      > { self, _, _, _, _, _ ->
        self?.let { observerFor(it.rawValue.toLong())?.changed() }
      }

    val added =
      class_addMethod(
        object_getClass(instance),
        sel_registerName("observeValueForKeyPath:ofObject:change:context:"),
        implementation.reinterpret(),
        "v@:@@@^v",
      )
    check(added) { "could not install the key-value observing selector on the generated class" }
    selectorInstalled = true
  } finally {
    registryLock.unlock()
  }
}
