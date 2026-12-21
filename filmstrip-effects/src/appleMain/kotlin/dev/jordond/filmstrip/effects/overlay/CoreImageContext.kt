package dev.jordond.filmstrip.effects.overlay

import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreImage.CIContext
import platform.CoreImage.kCIContextUseSoftwareRenderer
import platform.CoreImage.kCIContextWorkingColorSpace
import platform.CoreImage.kCIContextWorkingFormat
import platform.CoreImage.kCIFormatRGBAf
import platform.Foundation.NSMutableDictionary
import platform.Foundation.NSNull
import platform.Foundation.NSNumber
import platform.Foundation.numberWithBool
import platform.Foundation.numberWithInt
import platform.Foundation.setValue

@OptIn(ExperimentalForeignApi::class)
internal val codeReader: CIContext? by lazy {
  contextOrNull(contextOptions(unmanaged = true, floatFormat = true))
    ?: contextOrNull(contextOptions(unmanaged = true, floatFormat = true, softwareRenderer = true))
}

@OptIn(ExperimentalForeignApi::class)
private fun contextOrNull(options: Map<Any?, *>): CIContext? =
  try {
    CIContext.contextWithOptions(options)
  } catch (absent: NullPointerException) {
    null
  }

@Suppress("CAST_NEVER_SUCCEEDS", "UNCHECKED_CAST")
@OptIn(ExperimentalForeignApi::class)
internal fun contextOptions(
  unmanaged: Boolean = false,
  floatFormat: Boolean = false,
  softwareRenderer: Boolean = false,
): Map<Any?, *> {
  val options = NSMutableDictionary()
  if (unmanaged) kCIContextWorkingColorSpace?.let { options.setValue(NSNull.`null`(), forKey = it) }
  if (floatFormat) {
    kCIContextWorkingFormat?.let { options.setValue(NSNumber.numberWithInt(kCIFormatRGBAf), forKey = it) }
  }
  if (softwareRenderer) {
    kCIContextUseSoftwareRenderer?.let { options.setValue(NSNumber.numberWithBool(true), forKey = it) }
  }
  return options as Map<Any?, *>
}
