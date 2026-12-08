package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FilterBranch
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal const val BEFORE_ZERO_SECONDS: Double = -0.04

internal val BEFORE_ZERO: String = ",setpts=PTS$BEFORE_ZERO_SECONDS/TB"

internal fun fragmentOf(
  resolver: EffectResolver,
  spec: EffectSpec,
  frame: Size,
): FilterFragment {
  val attributes =
    Attributes(
      inputSize = frame,
      outputSize = frame,
      layoutSize = frame,
      colorSpace = ColorSpace.Bt709,
      hdrTransfer = null,
      frameRate = FrameRate.of(FILTER_RATE),
      span = TimeRange(Duration.ZERO, 1.seconds),
      opaque = NormalizedRect.Full,
      previewClock = null,
      storedSize = frame,
    )
  return resolver
    .resolve(spec, FILTER_GRAPH, attributes)
    .shouldBeInstanceOf<EffectResolution.Resolved>()
    .effect.fragment
}

internal fun graySource(
  frame: Size,
  luma: String,
): String =
  "color=c=black:s=${frame.width}x${frame.height}:r=$FILTER_RATE:d=0.04,format=yuv420p," +
    "geq=lum='$luma':cb=$NEUTRAL_CHROMA:cr=$NEUTRAL_CHROMA,setparams=range=tv:colorspace=bt709"

internal fun fragmentFrame(
  source: String,
  frame: Size,
  fragment: FilterFragment? = null,
): Yuv420Frame {
  val directory = File.createTempFile("fragment-frame", "").apply { delete() }
  directory.mkdirs()
  try {
    val paths =
      fragment?.sidecars.orEmpty().withIndex().associate { (index, sidecar) ->
        val file = File(directory, "sidecar$index.${sidecar.extension}")
        file.writeBytes(sidecar.bytes)
        sidecar.placeholder to file.path
      }
    val graph = if (fragment == null) source else graphOf(source, fragment.branches, paths)
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        graph,
        "-frames:v",
        "1",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "yuv420p",
        "-",
      ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val out = ByteArrayOutputStream()
    process.inputStream.copyTo(out)
    process.waitFor() shouldBe 0
    out.size() shouldBe frame.width * frame.height * 3 / 2
    return Yuv420Frame(frame.width, frame.height, out.toByteArray())
  } finally {
    directory.deleteRecursively()
  }
}

internal fun fragmentFrame(
  source: String,
  frame: Size,
  chain: String,
): Yuv420Frame = fragmentFrame("$source,$chain", frame)

private fun graphOf(
  source: String,
  branches: List<FilterBranch>,
  paths: Map<String, String>,
): String {
  val last = branches.last().writes.single()
  val pad = { name: String -> if (name == last) "[out0]" else "[$name]" }
  return "$source[${FilterBranch.INPUT}];" +
    branches.joinToString(";") { branch ->
      val nodes = branch.nodes.ifEmpty { listOf(FilterNode("split", "outputs" to "${branch.writes.size}")) }
      branch.reads.joinToString("") { "[$it]" } + nodes.joinToString(",") { it.rendered(paths) } +
        branch.writes.joinToString("") { pad(it) }
    }
}

private fun FilterNode.rendered(paths: Map<String, String>): String =
  if (arguments.isEmpty()) {
    name
  } else {
    name + "=" + arguments.joinToString(":") { "${it.key}='${paths[it.value] ?: it.value}'" }
  }

private val FILTER_GRAPH =
  RenderCapabilities(
    api = RenderApi.FilterGraph,
    supportsFragmentShader = false,
    supportsComputeShader = false,
    supportsHdr = false,
    colorSpaces = setOf(ColorSpace.Bt709),
    maxTextureSize = 16_384,
    features = emptySet(),
  )

private const val NEUTRAL_CHROMA = 128
