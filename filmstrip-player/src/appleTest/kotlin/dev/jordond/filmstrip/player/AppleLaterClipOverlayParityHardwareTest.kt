package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.LaterClipOverlayParityContractTest

class AppleLaterClipOverlayParityHardwareTest : LaterClipOverlayParityContractTest(AppleClipParity) {
  init {
    pumpMainRunLoopDuringContracts()
  }
}
