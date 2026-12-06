package dev.jordond.filmstrip.media3.internal.route

import android.content.Context
import androidx.media3.common.ColorInfo
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.DefaultGlFrameProcessor
import androidx.media3.transformer.EditedMediaItem
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import androidx.media3.common.util.Size as Media3Size

class DecoderSamplingTest {
  private val builder = media3Class("androidx.media3.effect.DefaultGlFrameProcessor\$Factory\$Builder")

  private val converterFactory = media3Class("androidx.media3.effect.FrameToGlTextureConverter\$Factory")

  private fun setter(): Method = builder.getDeclaredMethod(SETTER, converterFactory)

  @Test
  fun `media3 still declares the converter setter on the frame processor builder`() {
    setter().returnType shouldBe builder
  }

  @Test
  fun `the converter setter is still package private`() {
    val modifiers = setter().modifiers

    listOf(Modifier.isPublic(modifiers), Modifier.isProtected(modifiers), Modifier.isPrivate(modifiers)) shouldBe
      listOf(false, false, false)
  }

  @Test
  fun `the converter factory interface is still package private`() {
    val modifiers = media3Class("androidx.media3.effect.FrameToGlTextureConverter").modifiers

    Modifier.isPublic(modifiers) shouldBe false
  }

  @Test
  fun `the consumer keep rule names the setter media3 declares`() {
    val member = "${builder.name} $SETTER(${converterFactory.name});"

    File(KEEP_RULES).readText() shouldContain member
  }

  @Test
  fun `media3 still declares the restricted shader program factories filmstrip draws with`() {
    val program = media3Class(SHADER_PROGRAM)
    val factories =
      listOf(
        program.getMethod(
          "createWithExternalSampler",
          Context::class.java,
          ColorInfo::class.java,
          ColorInfo::class.java,
          Int::class.java,
          Boolean::class.java,
        ),
        program.getMethod(
          "createApplyingOetf",
          Context::class.java,
          List::class.java,
          List::class.java,
          ColorInfo::class.java,
          Int::class.java,
        ),
      )

    Modifier.isPublic(program.modifiers) shouldBe true
    factories.map { it.returnType to Modifier.isStatic(it.modifiers) } shouldBe listOf(program to true, program to true)
  }

  @Test
  fun `media3 still declares the restricted shader program members the converter draws through`() {
    val program = media3Class(SHADER_PROGRAM)

    listOf(
      program.getMethod("configure", Int::class.java, Int::class.java).returnType,
      program.getMethod("setTextureTransformMatrix", FloatArray::class.java).returnType,
      program.getMethod("drawFrame", Int::class.java, Long::class.java).returnType,
      program.getMethod("release").returnType,
    ) shouldBe listOf(Media3Size::class.java, Void.TYPE, Void.TYPE, Void.TYPE)
  }

  @Test
  fun `media3 still declares the restricted nearest sampling switch on a gl program`() {
    GlProgram::class.java.getMethod(NEAREST, Boolean::class.java).returnType shouldBe Void.TYPE
  }

  @Test
  fun `media3 still declares the restricted bitmap decoding ceiling`() {
    val ceiling = GlUtil::class.java.getField(CEILING)

    ceiling.type shouldBe Int::class.java
    Modifier.isStatic(ceiling.modifiers) shouldBe true
  }

  @Test
  fun `media3 still declares the restricted presentation duration of an edited item`() {
    EditedMediaItem::class.java.getMethod(PRESENTATION).returnType shouldBe Long::class.java
  }

  @Test
  fun `a kept grade reads its transfer and a tone map reads as tone mapped`() {
    planOf(ResolvedHdr.Keep, null).routeGrade shouldBe RouteGrade.Sdr
    planOf(ResolvedHdr.Keep, HdrTransfer.Hlg).routeGrade shouldBe RouteGrade.KeptHlg
    planOf(ResolvedHdr.Keep, HdrTransfer.Pq).routeGrade shouldBe RouteGrade.KeptPq
    planOf(ResolvedHdr.ToneMap, null).routeGrade shouldBe RouteGrade.ToneMapped
  }

  @Test
  fun `a tone mapped plan works in srgb and kept hlg in its signal`() {
    workingColorSpaceOf(RouteGrade.ToneMapped) shouldBe DefaultGlFrameProcessor.BT709_SRGB
    workingColorSpaceOf(RouteGrade.KeptHlg) shouldBe DefaultGlFrameProcessor.BT2020_HLG
    workingColorSpaceOf(RouteGrade.Sdr).shouldBeNull()
  }

  private fun media3Class(name: String): Class<*> = Class.forName(name, false, javaClass.classLoader)

  private fun planOf(
    hdr: ResolvedHdr,
    transfer: HdrTransfer?,
  ): ResolvedComposition =
    ResolvedComposition(
      tracks = emptyList(),
      compositionEffects = emptyList(),
      output =
        OutputFormat(
          size = SIZE,
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      layoutSize = SIZE,
      fill = Fill.Solid(),
      duration = 1.seconds,
      hdr = hdr,
      hdrTransfer = transfer,
      path = ExportPath.Transcode,
      audio = AudioSpec.Keep,
      adjustments = emptyList(),
    )

  private companion object {
    const val SETTER = "setFrameToGlTextureConverterFactory"
    const val SHADER_PROGRAM = "androidx.media3.effect.DefaultShaderProgram"
    const val NEAREST = "setInternalTexturesRequireNearestSampling"
    const val CEILING = "MAX_BITMAP_DECODING_SIZE"
    const val PRESENTATION = "getPresentationDurationUs"
    const val KEEP_RULES = "consumer-rules.pro"
    val SIZE = Size(320, 180)
  }
}
