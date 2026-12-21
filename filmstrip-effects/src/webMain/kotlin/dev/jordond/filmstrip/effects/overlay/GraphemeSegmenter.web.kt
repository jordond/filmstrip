@file:JsQualifier("Intl")
@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsQualifier

internal external class Segmenter : JsAny {
  fun segment(input: String): Segments
}

internal external interface Segments : JsAny {
  fun containing(index: Int): SegmentData?
}

internal external interface SegmentData : JsAny {
  val segment: String
}
