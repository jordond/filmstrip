package dev.jordond.filmstrip.iosharness

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatus
import platform.AVFoundation.AVPlayerStatus
import platform.AVFoundation.AVPlayerTimeControlStatus
import platform.AVFoundation.playbackLikelyToKeepUp
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.timeControlStatus
import platform.Foundation.NSKeyValueObservingOptionInitial
import platform.Foundation.NSKeyValueObservingOptionNew
import platform.Foundation.addObserver
import platform.Foundation.removeObserver
import platform.darwin.NSObject
import platform.objc.class_addMethod
import platform.objc.object_getClass
import platform.objc.sel_registerName

data class PlayerState(
  val playerStatus: AVPlayerStatus,
  val timeControlStatus: AVPlayerTimeControlStatus,
  val itemStatus: AVPlayerItemStatus?,
  val likelyToKeepUp: Boolean?,
)

@OptIn(ExperimentalForeignApi::class)
class PlayerObserver(
  private val player: AVPlayer,
  private val onState: (PlayerState) -> Unit,
) : NSObject() {
  private var observedItem: AVPlayerItem? = null
  private var applying = false
  private var queuedNotifications = 0

  var notifications: Int = 0
    private set

  init {
    installKvoSelectorOnce(this)
    registry[objcPtr().toLong()] = this
    player.addObserver(this, forKeyPath = PLAYER_STATUS, options = OPTIONS, context = null)
    player.addObserver(this, forKeyPath = TIME_CONTROL_STATUS, options = OPTIONS, context = null)
  }

  fun replaceItem(item: AVPlayerItem?) {
    detach()
    if (item != null) {
      item.addObserver(this, forKeyPath = ITEM_STATUS, options = OPTIONS, context = null)
      item.addObserver(this, forKeyPath = LIKELY_TO_KEEP_UP, options = OPTIONS, context = null)
    }
    observedItem = item
    player.replaceCurrentItemWithPlayerItem(item)
  }

  fun dispose() {
    detach()
    player.removeObserver(this, forKeyPath = PLAYER_STATUS)
    player.removeObserver(this, forKeyPath = TIME_CONTROL_STATUS)
    registry.remove(objcPtr().toLong())
  }

  fun snapshot(): PlayerState =
    PlayerState(
      playerStatus = player.status,
      timeControlStatus = player.timeControlStatus,
      itemStatus = observedItem?.status,
      likelyToKeepUp = observedItem?.playbackLikelyToKeepUp,
    )

  private fun detach() {
    val item = observedItem ?: return
    observedItem = null
    item.removeObserver(this, forKeyPath = ITEM_STATUS)
    item.removeObserver(this, forKeyPath = LIKELY_TO_KEEP_UP)
  }

  internal fun notifyChanged() {
    notifications++
    if (applying) {
      queuedNotifications++
      return
    }
    applying = true
    try {
      onState(snapshot())
      while (queuedNotifications > 0) {
        queuedNotifications--
        onState(snapshot())
      }
    } finally {
      applying = false
    }
  }
}

const val PLAYER_STATUS: String = "status"
const val TIME_CONTROL_STATUS: String = "timeControlStatus"
const val ITEM_STATUS: String = "status"
const val LIKELY_TO_KEEP_UP: String = "playbackLikelyToKeepUp"

@OptIn(ExperimentalForeignApi::class)
private val OPTIONS = NSKeyValueObservingOptionNew or NSKeyValueObservingOptionInitial

private val registry = mutableMapOf<Long, PlayerObserver>()

private var selectorInstalled = false

@OptIn(ExperimentalForeignApi::class)
private fun installKvoSelectorOnce(instance: NSObject) {
  if (selectorInstalled) return
  selectorInstalled = true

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
      self?.let { registry[it.rawValue.toLong()]?.notifyChanged() }
    }

  val added =
    class_addMethod(
      object_getClass(instance),
      sel_registerName("observeValueForKeyPath:ofObject:change:context:"),
      implementation.reinterpret(),
      "v@:@@@^v",
    )
  check(added) { "could not install the KVO selector on the generated Objective-C class" }
}
