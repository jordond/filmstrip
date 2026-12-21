package dev.jordond.filmstrip.media3.internal

import androidx.media3.transformer.Transformer
import dev.jordond.filmstrip.export.Container
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test

class TransformerSettingsTest {
  @Test
  fun `a webm turns portrait encoding on`() {
    val builder = mockk<Transformer.Builder>(relaxed = true)

    builder.drawingTurnedVideoUprightFor(Container.WebM)

    verify(exactly = 1) { builder.setPortraitEncodingEnabled(true) }
  }

  @Test
  fun `an mp4 and a mov leave portrait encoding alone`() {
    val builder = mockk<Transformer.Builder>(relaxed = true)

    builder.drawingTurnedVideoUprightFor(Container.Mp4)
    builder.drawingTurnedVideoUprightFor(Container.Mov)

    verify(exactly = 0) { builder.setPortraitEncodingEnabled(any()) }
  }
}
