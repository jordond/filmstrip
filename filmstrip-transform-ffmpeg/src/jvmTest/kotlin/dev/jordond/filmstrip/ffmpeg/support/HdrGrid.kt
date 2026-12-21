package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.AuxInput
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.ffmpeg.internal.lowering.FilterGraphBuilder
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.roundToInt
import kotlin.time.Duration

internal object HdrGrid {
  const val STEPS = 64
  private const val EDGE_STEPS = 1024

  val SIGNALS: List<FloatArray> =
    buildList {
      val steps = 0..STEPS
      steps.forEach { r -> steps.forEach { g -> steps.forEach { b -> add(signalOf(r, g, b, STEPS)) } } }
      (0..2).forEach { axis ->
        (0..3).forEach { corner ->
          (1 until EDGE_STEPS).forEach { step ->
            val others = listOf(corner and 1, corner shr 1).map { it * EDGE_STEPS }.iterator()
            val at = IntArray(3) { if (it == axis) step else others.next() }
            add(signalOf(at[0], at[1], at[2], EDGE_STEPS))
          }
        }
      }
    }

  const val WIDTH = 1024
  val ROWS = (SIGNALS.size + WIDTH - 1) / WIDTH
  val PIXELS = WIDTH * ROWS

  const val MISSES_SHOWN = 20

  private fun signalOf(
    r: Int,
    g: Int,
    b: Int,
    steps: Int,
  ): FloatArray = floatArrayOf(r.toFloat() / steps, g.toFloat() / steps, b.toFloat() / steps)
}

internal object HdrRender {
  const val GRADE_YUV = "yuv420p10le"

  const val WIDE_YUV = "yuv444p16le"

  const val FRAME_YUV = "yuv444p10le"

  const val FLOAT_RGB = "gbrpf32le"

  const val GRADE_YUVA = "yuva420p10le"

  const val WIDE_YUVA = "yuva444p16le"

  const val FRAME_YUVA = "yuva444p10le"

  const val FLOAT_RGBA = "gbrapf32le"

  const val SIDE = 16

  const val RATE = 30f

  val FIXTURE_SIZE = Size(1280, 720)

  val CAPABILITIES =
    RenderCapabilities(
      api = RenderApi.FilterGraph,
      supportsFragmentShader = false,
      supportsComputeShader = false,
      supportsHdr = true,
      colorSpaces = setOf(ColorSpace.Bt2020),
      maxTextureSize = 16_384,
      features = emptySet(),
    )

  fun attributes(
    transfer: HdrTransfer,
    length: Duration,
  ): Attributes =
    Attributes(
      inputSize = FIXTURE_SIZE,
      outputSize = FIXTURE_SIZE,
      layoutSize = FIXTURE_SIZE,
      colorSpace = ColorSpace.Bt2020,
      hdrTransfer = transfer,
      frameRate = FrameRate.of(RATE.toInt()),
      span = TimeRange.of(Duration.ZERO, length),
      opaque = NormalizedRect.Full,
      previewClock = null,
      storedSize = FIXTURE_SIZE,
    )
}

internal class RawFrame(
  val bytes: ByteArray,
  val format: String,
  val tag: FilterNode? = null,
)

internal fun RawFrame.rendered(
  nodes: List<FilterNode>,
  format: String,
): ByteArray = ffmpeg(nodes, format, loglevel = "error").first

internal fun RawFrame.logged(
  nodes: List<FilterNode>,
  format: String,
): String = ffmpeg(nodes, format, loglevel = "info").second

private fun RawFrame.ffmpeg(
  nodes: List<FilterNode>,
  format: String,
  loglevel: String,
): Pair<ByteArray, String> {
  val file = Files.createTempFile("grid", ".raw").toFile().apply { deleteOnExit() }
  file.writeBytes(bytes)
  val size = "${HdrGrid.WIDTH}x${HdrGrid.ROWS}"
  val input = listOf("-f", "rawvideo", "-pix_fmt", this.format, "-s", size, "-i", file.path)
  return try {
    ffmpeg(input, "[0:v]" + (tag?.render() ?: "null"), nodes, format, loglevel)
  } finally {
    file.delete()
  }
}

internal fun filtered(
  input: List<String>,
  source: String,
  nodes: List<FilterNode>,
  format: String,
): ByteArray = ffmpeg(input, source, nodes, format, loglevel = "error").first

private fun ffmpeg(
  input: List<String>,
  source: String,
  nodes: List<FilterNode>,
  format: String,
  loglevel: String,
): Pair<ByteArray, String> {
  val graph = FilterGraphBuilder().apply { chain(listOf(SOURCE_PAD), nodes, OUTPUT_PAD) }.build(OUTPUT_PAD)
  val filter = "$source[$SOURCE_PAD];$graph"
  val command =
    listOf(hostFfmpeg, "-hide_banner", "-loglevel", loglevel) + input +
      listOf("-filter_complex", filter, "-map", "[$OUTPUT_PAD]", "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", format)
  val process = ProcessBuilder(command + "-").redirectErrorStream(false).start()
  val log = StringBuilder()
  val drain = Thread { log.append(process.errorStream.readAllBytes().decodeToString()) }.apply { start() }
  val bytes = process.inputStream.readAllBytes()
  val exit = process.waitFor()
  drain.join()
  withClue("ffmpeg failed on $filter: $log") { exit shouldBe 0 }
  return bytes to log.toString()
}

internal fun FilterFragment.writtenChain(): List<FilterNode> = written().chain

internal fun FilterFragment.written(): FilterFragment {
  val paths =
    sidecars.associate { sidecar ->
      val file = Files.createTempFile("sidecar", ".${sidecar.extension}").toFile().apply { deleteOnExit() }
      file.writeBytes(sidecar.bytes)
      sidecar.placeholder to file.path
    }

  fun List<FilterNode>.swapped(): List<FilterNode> =
    map { node ->
      FilterNode(
        node.name,
        node.arguments.map { FilterArgument(it.key, paths[it.value] ?: it.value) },
        node.fork.swapped(),
      )
    }

  return FilterFragment(
    chain = chain.swapped(),
    auxInputs = auxInputs.map { AuxInput(it.image, it.chain.swapped(), it.timeline) },
    merge = merge,
    sidecars = sidecars,
    crop = crop,
    post = post.swapped(),
  )
}

internal fun ByteArray.withoutAlpha(format: String): ByteArray =
  when (format) {
    HdrRender.GRADE_YUVA -> copyOf(size / 5 * 3)
    HdrRender.FRAME_YUVA, HdrRender.WIDE_YUVA, HdrRender.FLOAT_RGBA -> copyOf(size / 4 * 3)
    else -> error("$format holds no alpha plane this reads")
  }

internal fun planarFloats(planes: List<List<Float>>): ByteArray {
  val buffer = ByteBuffer.allocate(planes.size * HdrGrid.PIXELS * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
  planes.forEach { plane -> repeat(HdrGrid.PIXELS) { buffer.putFloat(plane[minOf(it, plane.lastIndex)]) } }
  return buffer.array()
}

internal fun planarShorts(planes: List<IntArray>): ByteArray {
  val buffer = ByteBuffer.allocate(planes.size * HdrGrid.PIXELS * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
  planes.forEach { plane -> repeat(HdrGrid.PIXELS) { buffer.putShort(plane[minOf(it, plane.lastIndex)].toShort()) } }
  return buffer.array()
}

internal fun packedShorts(channels: List<IntArray>): ByteArray {
  val buffer = ByteBuffer.allocate(channels.size * HdrGrid.PIXELS * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
  repeat(HdrGrid.PIXELS) { pixel -> channels.forEach { buffer.putShort(it[minOf(pixel, it.lastIndex)].toShort()) } }
  return buffer.array()
}

internal fun gridSamples(
  bytes: ByteArray,
  count: Int,
): List<IntArray> {
  val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
  withClue("a sixteen-bit planar grid frame") { samples.remaining() shouldBe HdrGrid.PIXELS * 3 }
  return (0..2).map { plane -> IntArray(count) { samples.get(plane * HdrGrid.PIXELS + it).toInt() and 0xFFFF } }
}

internal fun gridLight(
  bytes: ByteArray,
  count: Int,
): List<FloatArray> {
  val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
  val plane = HdrGrid.PIXELS
  withClue("a planar float grid frame") { samples.remaining() shouldBe plane * 3 }
  return (0 until count).map { floatArrayOf(samples.get(2 * plane + it), samples.get(it), samples.get(plane + it)) }
}

internal fun flatCodes(
  bytes: ByteArray,
  side: Int,
): IntArray {
  val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
  val luma = side * side
  val chroma = luma / 4
  withClue("a ten-bit 4:2:0 frame of $side pixels square") { samples.remaining() shouldBe luma + chroma * 2 }

  fun mean(
    from: Int,
    count: Int,
  ): Int = ((from until from + count).sumOf { samples.get(it).toInt() and 0xFFFF } / count.toDouble()).roundToInt()

  return intArrayOf(mean(0, luma), mean(luma, chroma), mean(luma + chroma, chroma))
}

internal fun flatLight(
  bytes: ByteArray,
  side: Int,
): FloatArray {
  val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
  val plane = side * side
  withClue("a planar float frame of $side pixels square") { samples.remaining() shouldBe plane * 3 }

  fun mean(index: Int): Float = (index * plane until (index + 1) * plane).map { samples.get(it) }.average().toFloat()

  return floatArrayOf(mean(2), mean(0), mean(1))
}

private const val SOURCE_PAD = "source"
private const val OUTPUT_PAD = "out"
