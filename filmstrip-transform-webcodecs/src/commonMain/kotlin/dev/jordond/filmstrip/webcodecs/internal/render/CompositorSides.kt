package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.webcodecs.internal.RenderedClip
import dev.jordond.filmstrip.webcodecs.internal.RenderedLayer
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample

internal class TransitionSide(
  val clip: RenderedClip,
  val frame: VideoSample,
  val reference: VideoSample? = null,
)

internal class LayerSide(
  val layer: RenderedLayer,
  val clip: RenderedClip,
  val frame: VideoSample,
  val partner: TransitionSide? = null,
  val reference: VideoSample? = null,
)
