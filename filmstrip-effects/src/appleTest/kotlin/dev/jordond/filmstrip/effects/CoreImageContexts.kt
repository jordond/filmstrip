package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.effects.overlay.codeReader
import dev.jordond.filmstrip.effects.overlay.contextOptions
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreImage.CIContext
import kotlin.test.fail

@OptIn(ExperimentalForeignApi::class)
internal fun renderingContext(floatFormat: Boolean = false): CIContext {
  val failures = mutableListOf<String>()

  fun built(software: Boolean): CIContext? =
    try {
      CIContext.contextWithOptions(contextOptions(floatFormat = floatFormat, softwareRenderer = software))
    } catch (absent: NullPointerException) {
      failures += "${if (software) "the software" else "the GPU"} context: $absent"
      null
    }

  val format = if (floatFormat) "a float" else "the default"
  return built(software = false) ?: built(software = true)
    ?: fail("this process cannot build a Core Image context with $format working format, ${failures.joinToString()}")
}

internal fun rasterReader(): CIContext =
  withClue("the overlay raster built no code reader, so it reads no samples back") { codeReader.shouldNotBeNull() }

internal fun assertRasterReads() {
  rasterReader()
}
