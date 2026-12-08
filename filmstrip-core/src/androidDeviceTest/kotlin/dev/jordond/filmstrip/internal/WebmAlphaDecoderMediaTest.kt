package dev.jordond.filmstrip.internal

import android.media.MediaCodec
import dev.jordond.filmstrip.media.CodecKind
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlin.test.Test

class WebmAlphaDecoderMediaTest {
  @Test
  fun aSoftwareDecoderIsNamedForVp9AndVp8AndItOpens() {
    for (kind in listOf(CodecKind.Vp9, CodecKind.Vp8)) {
      val name = webmAlphaDecoderOf(kind).shouldNotBeNull()

      MediaCodec.createByCodecName(name).release()
    }
  }

  @Test
  fun noDecoderIsNamedForACodecThatCarriesNoWebmAlpha() {
    webmAlphaDecoderOf(CodecKind.H264).shouldBeNull()
    webmAlphaDecoderOf(CodecKind.Hevc).shouldBeNull()
    webmAlphaDecoderOf(CodecKind.Av1).shouldBeNull()
  }
}
