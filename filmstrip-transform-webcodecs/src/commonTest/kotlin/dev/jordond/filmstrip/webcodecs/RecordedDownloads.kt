package dev.jordond.filmstrip.webcodecs

import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.get

internal external interface RecordedDownload : JsAny {
  val name: String
}

internal external val filmstripDownloads: JsArray<RecordedDownload>

internal fun recordedDownloads(): List<String> = List(filmstripDownloads.length) { filmstripDownloads[it]!!.name }
