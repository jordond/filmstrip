package dev.jordond.filmstrip.media3.internal.route

import androidx.media3.effect.laneMixShader
import androidx.media3.effect.layerMixShader
import dev.jordond.filmstrip.effects.color.glsl
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.matchers.floats.shouldBeExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.test.Test

class LaneShadersTest {
  @Test
  fun `the fp16 target floor is the smallest normal half float`() {
    GPU_FP16_TARGET_FLOOR shouldBeExactly 6.1035156e-5f
  }

  @Test
  fun `every light mix flushes what the fp16 target cannot hold`() {
    listOf(null, HdrTransfer.Hlg, HdrTransfer.Pq).forEach { transfer ->
      val glsl = laneLightMixGlsl(transfer)

      glsl shouldContain "vec3 flushedLight(vec3 light)"
      glsl shouldContain GPU_FP16_TARGET_FLOOR.glsl()
    }
  }

  @Test
  fun `both mix shaders write their light mix through the flush`() {
    val light = laneLightMixGlsl(HdrTransfer.Hlg)

    laneMixShader(light) shouldContain "flushedLight(mixInLight("
    layerMixShader(light) shouldContain "flushedLight(mixInLight("
  }

  @Test
  fun `a shader copies its lanes at the precision it is given`() {
    val light = laneLightMixGlsl(HdrTransfer.Hlg)

    laneMixShader(light, "mediump") shouldContain "mediump vec4 texel("
    layerMixShader(light, "mediump") shouldContain "mediump vec4 texel("
    laneMixShader(light) shouldContain "highp vec4 texel("
    laneMixShader(light, "mediump").contains("highp vec4 texel(") shouldBe false
  }
}
