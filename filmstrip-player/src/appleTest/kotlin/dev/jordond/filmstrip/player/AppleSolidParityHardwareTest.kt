package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.player.contract.SolidParityContractTest

class AppleSolidParityHardwareTest : SolidParityContractTest(AppleClipParity) {
  init {
    pumpMainRunLoopDuringContracts()
  }
}
