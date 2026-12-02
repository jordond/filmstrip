package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.contractPump
import dev.jordond.filmstrip.player.contract.contractWarmUp
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode

@OptIn(ExperimentalForeignApi::class)
internal fun pumpMainRunLoopDuringContracts() {
  contractPump = { CFRunLoopRunInMode(kCFRunLoopDefaultMode, PUMP_SECONDS, true) }
  contractWarmUp = appleMediaWarmUp
}

private val appleMediaWarmUp: suspend () -> Unit = ::warmUpAppleMediaStack

private const val PUMP_SECONDS = 0.01
