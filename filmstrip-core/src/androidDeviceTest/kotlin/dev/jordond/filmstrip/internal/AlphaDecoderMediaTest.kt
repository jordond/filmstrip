package dev.jordond.filmstrip.internal

import android.media.MediaCodec
import dev.jordond.filmstrip.media.CodecKind
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlin.test.Test

class AlphaDecoderMediaTest {
  @Test
  fun aSoftwareDecoderIsNamedForEveryCodecThatCarriesAlphaAndItOpens() {
    for (kind in listOf(CodecKind.Vp9, CodecKind.Vp8, CodecKind.Hevc)) {
      val name = alphaDecoderOf(kind).shouldNotBeNull()

      MediaCodec.createByCodecName(name).release()
    }
  }

  @Test
  fun noDecoderIsNamedForACodecThatCarriesNoAlpha() {
    alphaDecoderOf(CodecKind.H264).shouldBeNull()
    alphaDecoderOf(CodecKind.Av1).shouldBeNull()
  }
}
