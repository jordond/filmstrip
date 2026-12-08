package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.libvpxAlphaDecoder
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.CodecKind
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration

class LibvpxInputTest : GraphLoweringCase() {
  private val vp9 = libvpxAlphaDecoder(CodecKind.Vp9).shouldNotBeNull()
  private val vp8 = libvpxAlphaDecoder(CodecKind.Vp8).shouldNotBeNull()

  @Test
  fun `an alpha vp9 clip names its decoder ahead of its input in export and preview`() {
    val invocation = invocationFor(Fill.Solid(SOLID), sourceCodec = "vp9", sourceAlpha = true)

    for (arguments in argumentsOf(invocation)) {
      arguments.decoderBeforeInput() shouldBe vp9
    }
  }

  @Test
  fun `an alpha vp8 clip names libvpx`() {
    val invocation = invocationFor(Fill.Solid(SOLID), sourceCodec = "vp8", sourceAlpha = true)

    for (arguments in argumentsOf(invocation)) {
      arguments.decoderBeforeInput() shouldBe vp8
    }
  }

  @Test
  fun `an opaque vp9 clip and an alpha clip of another codec name no decoder`() {
    val opaque = invocationFor(Fill.Solid(SOLID), sourceCodec = "vp9", sourceAlpha = false)
    val prores = invocationFor(Fill.Solid(SOLID), sourceCodec = "ap4h", sourceAlpha = true)

    for (arguments in argumentsOf(opaque) + argumentsOf(prores)) {
      arguments.decoderBeforeInput() shouldBe null
    }
  }

  @Test
  fun `a looping alpha clip keeps the decoder ahead of its concat input`() {
    val track = loopingTrack(codec = "vp9", alpha = true)
    val arguments = argumentsOf(loopingInvocationFor(track))

    for (command in arguments) {
      command.decoderBeforeInput() shouldBe vp9
      command.indexOf("-c:v") shouldBeLessThan command.indexOf("-i")
    }
  }

  private fun argumentsOf(
    invocation: Invocation,
    inputs: List<String> = List(invocation.inputs.size) { "/a.webm" },
  ): List<List<String>> =
    listOf(
      invocation.arguments(TOOLCHAIN, FfmpegConfig(), inputs, emptyList(), "/out.mp4"),
      invocation.previewArguments(TOOLCHAIN, FfmpegConfig(), inputs, emptyList(), Duration.ZERO),
    )

  private fun List<String>.decoderBeforeInput(): String? =
    take(indexOf("-i"))
      .windowed(2)
      .firstOrNull { it.first() == "-c:v" }
      ?.last()

  private companion object {
    val SOLID = ArgbColor(0xFF000000)
  }
}
