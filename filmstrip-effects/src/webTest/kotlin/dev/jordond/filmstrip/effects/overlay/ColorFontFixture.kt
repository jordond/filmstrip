@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.media.ArrayBuffer
import dev.jordond.filmstrip.media.fetch
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsName
import kotlin.js.Promise

internal const val COLOR_FAMILY: String = "Filmstrip Colr"

internal val COLOR_PALETTE: List<Int> =
  listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt(), 0xFF009900.toInt(), 0xFFFFCC00.toInt())

internal suspend fun loadColorFont() {
  if (colorFontLoaded) return
  val response = fetch(COLOR_FONT_URL).await()
  check(response.ok) { "the test server has no $COLOR_FONT_URL" }
  val bytes =
    response
      .blob()
      .await()
      .arrayBuffer()
      .await()
  val face = FontFace(COLOR_FAMILY, bytes)
  face.load().await()
  page.fonts.add(face)
  colorFontLoaded = true
}

private var colorFontLoaded = false

private const val COLOR_FONT_URL = "/base/kotlin/colr-glyphs.ttf"

private external class FontFace(
  family: String,
  source: ArrayBuffer,
) : JsAny {
  fun load(): Promise<FontFace>
}

private external interface PageDocument : JsAny {
  val fonts: PageFonts
}

private external interface PageFonts : JsAny {
  fun add(face: FontFace)
}

@JsName("document")
private external val page: PageDocument
