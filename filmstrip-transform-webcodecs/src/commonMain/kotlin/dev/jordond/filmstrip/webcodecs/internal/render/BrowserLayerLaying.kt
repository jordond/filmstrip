@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.geometry.PixelRect
import dev.jordond.filmstrip.transform.internal.layerEdgeSpanOf
import dev.jordond.filmstrip.transform.internal.layerEdgeWeightOf
import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.time.Duration.Companion.microseconds

internal suspend fun BrowserCompositor.layLayers(
  layers: List<LayerSide>,
  compositionUs: Double,
  target: JsAny?,
) {
  if (layers.isEmpty()) return
  for (side in layers) layLayer(side, compositionUs, target)
  current?.let { uploadClip(it) }
}

private suspend fun BrowserCompositor.layLayer(
  side: LayerSide,
  compositionUs: Double,
  target: JsAny?,
) {
  val layer = side.layer
  val rect = layer.scissor
  val mix = side.clip.transitionMixAt(compositionUs)
  when {
    mix == null -> {
      layDirect(side, compositionUs, target, layer.weight)
    }
    mix.beneath && mix.kind == TransitionKind.Dissolve -> {
      val weight = layerEdgeWeightOf(layer.weight.toDouble(), mix.kind, mix.sense(), mix.progress)
      layDirect(side, compositionUs, target, weight.toFloat())
    }
    mix.beneath -> {
      val picture = layerPicture(underFill(), side.clip, side.frame, side.reference, compositionUs, rect)
      val cut = layerCutOf(mix, rect)
      layOnto(layerEdges().cut(picture, cut, rect, width, height), layer.weight, target)
    }
    else -> {
      val colour = mix.color?.let { transitionColourOf(it, hdrTransfer != null) }
      val later = layerPicture(underFill(), side.clip, side.frame, side.reference, compositionUs, rect)
      val earlier =
        if (colour != null) {
          later
        } else {
          val behind = checkNotNull(side.partner) { "A transition between two layer clips needs the other frame." }
          layerPicture(secondUnderFill(), behind.clip, behind.frame, behind.reference, compositionUs, rect)
        }
      val geometry =
        edgeGeometryOf(mix.kind, mix.progress, rect.width, rect.height, rect.left, height - rect.bottom)
      layOnto(layerEdges().mixed(earlier, later, mix, colour, geometry, rect, width, height), layer.weight, target)
    }
  }
}

private suspend fun BrowserCompositor.layDirect(
  side: LayerSide,
  compositionUs: Double,
  target: JsAny?,
  weight: Float,
) {
  val clip = side.clip
  val scissor = side.layer.scissor
  if (clip.passesUnderFill.isEmpty()) {
    uploadClip(clip)
    val source = pictureOf(clip, side.frame, side.reference, compositionUs)
    gl.bindFramebuffer(GL_FRAMEBUFFER, target)
    gl.useProgram(program)
    gl.uniform1f(opacity, weight)
    scissored(scissor) { drawPicture(clip, source, compositionUs) }
    gl.uniform1f(opacity, 1f)
  } else {
    layOnto(layerPicture(underFill(), clip, side.frame, side.reference, compositionUs, scissor), weight, target)
  }
}

private suspend fun BrowserCompositor.layerPicture(
  stage: UnderFillStage,
  clip: RenderedClip,
  frame: VideoSample,
  reference: VideoSample?,
  compositionUs: Double,
  scissor: PixelRect,
): JsAny {
  uploadClip(clip)
  val source = pictureOf(clip, frame, reference, compositionUs)
  stage.open(width, height, clearColor)
  scissored(scissor) { drawPicture(clip, source, compositionUs) }
  if (clip.passesUnderFill.isEmpty()) return stage.picture(width, height)
  return stage.run(shaderPass, clip.passesUnderFill, width, height, compositionUs.microseconds)
}

private fun BrowserCompositor.layOnto(
  picture: JsAny,
  weight: Float,
  target: JsAny?,
) {
  gl.bindFramebuffer(GL_FRAMEBUFFER, target)
  underFill().lay(picture, weight)
}

private fun BrowserCompositor.layerCutOf(
  mix: TransitionMix,
  rect: PixelRect,
): LayerCut {
  val kind = mix.kind
  val from =
    when (kind) {
      is TransitionKind.Wipe -> kind.from
      is TransitionKind.Slide -> kind.from
      is TransitionKind.Push -> kind.from
      else -> error("No layer cut for transition kind ${mix.kind}.")
    }
  val across = from == TransitionEdge.Start || from == TransitionEdge.End
  val extent = if (across) rect.width else rect.height
  val span = layerEdgeSpanOf(kind, from, mix.sense(), mix.progress, extent)
  return if (across) {
    LayerCut(true, extent, rect.left, span.start, span.length, span.shift)
  } else {
    LayerCut(false, extent, height - rect.bottom, extent - span.end, span.length, -span.shift)
  }
}

private fun TransitionMix.sense(): LayerEdgeSense = if (partnerIsLater) LayerEdgeSense.Out else LayerEdgeSense.In

private fun BrowserCompositor.scissored(
  rect: PixelRect,
  draw: () -> Unit,
) {
  gl.enable(GL_SCISSOR_TEST)
  gl.scissor(rect.left, height - rect.bottom, rect.width, rect.height)
  try {
    draw()
  } finally {
    gl.disable(GL_SCISSOR_TEST)
  }
}
