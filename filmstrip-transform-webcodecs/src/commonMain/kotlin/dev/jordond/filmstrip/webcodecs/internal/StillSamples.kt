@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.effects.overlay.StillPixels
import dev.jordond.filmstrip.effects.overlay.StillRaster
import dev.jordond.filmstrip.effects.overlay.stillRaster
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import kotlin.js.ExperimentalWasmJsInterop

internal class StillSamples(
  private val maxSide: Int,
  private val capacity: Int = 0,
  private val raster: suspend (ImageSource, Int) -> StillRaster = ::stillRaster,
) {
  private val kept = LinkedHashMap<Any, Entry>()
  private val seen = mutableListOf<Degradation>()

  var decodes: Int = 0
    private set

  var held: Int = 0
    private set

  var peakHeld: Int = 0
    private set

  val limits: List<Degradation> get() = seen.distinctBy { it.message }

  suspend fun open(
    owner: Any,
    image: ImageSource,
  ): OpenedStill {
    val entry = kept.remove(owner) ?: Entry(decode(image))
    entry.users++
    if (capacity > 0) {
      kept[owner] = entry
      if (kept.size > capacity) kept.remove(kept.keys.first())?.evict()
    } else {
      entry.evict()
    }
    held++
    peakHeld = maxOf(peakHeld, held)
    val drawn = entry.drawn
    return OpenedStill(sampleOf(drawn), drawn.orientation) {
      held--
      entry.users--
      entry.freeIfDone()
    }
  }

  fun forget() {
    kept.values.forEach { it.evict() }
    kept.clear()
  }

  private suspend fun decode(image: ImageSource): StillRaster.Drawn {
    decodes++
    return when (val read = raster(image, maxSide)) {
      is StillRaster.Drawn -> read.also { seen += it.limits }
      is StillRaster.Refused -> throw BrowserExportFailure(read.message)
    }
  }
}

private class Entry(
  val drawn: StillRaster.Drawn,
) {
  var users = 0
  private var evicted = false

  fun evict() {
    evicted = true
    freeIfDone()
  }

  fun freeIfDone() {
    if (evicted && users == 0) drawn.release()
  }
}

internal class OpenedStill(
  val sample: VideoSample,
  val orientation: PictureOrientation,
  val release: () -> Unit,
)

private fun sampleOf(drawn: StillRaster.Drawn): VideoSample {
  val init = JsOptions().put("timestamp", 0.0)
  return when (val pixels = drawn.pixels) {
    is StillPixels.Bitmap -> {
      VideoSample(pixels.image, init.build())
    }
    is StillPixels.Codes -> {
      VideoSample(
        pixels.rgba.toUint8Array(),
        init
          .put("format", "RGBA")
          .put("codedWidth", drawn.size.width)
          .put("codedHeight", drawn.size.height)
          .build(),
      )
    }
  }
}
