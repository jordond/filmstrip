package dev.jordond.filmstrip.media3.internal

import androidx.media3.transformer.Transformer
import dev.jordond.filmstrip.export.Container

internal fun Transformer.Builder.drawingTurnedVideoUprightFor(container: Container): Transformer.Builder =
  apply { if (container == Container.WebM) setPortraitEncodingEnabled(true) }
