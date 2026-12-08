package dev.jordond.filmstrip.internal

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import platform.posix.RTLD_NOW
import platform.posix.dlopen
import platform.posix.dlsym

internal object AppleDecoders {
  private val registration by lazy { register() }

  fun registerSupplemental() {
    registration
  }

  @OptIn(ExperimentalForeignApi::class)
  private fun register() {
    val symbol = dlsym(dlopen(null, RTLD_NOW), REGISTER_FUNCTION) ?: return
    symbol.reinterpret<CFunction<(UInt) -> Unit>>().invoke(VP9_CODEC_TYPE)
  }

  private const val REGISTER_FUNCTION = "VTRegisterSupplementalVideoDecoderIfAvailable"
  private const val VP9_CODEC_TYPE = 0x76703039u
}
