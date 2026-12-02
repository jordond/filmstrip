package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.effects.overlay.OverlayPictureRead
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.heif.HeifGrid
import dev.jordond.filmstrip.picture.heif.HeifOverlayCut
import dev.jordond.filmstrip.picture.heif.assemblyFrameBudget
import dev.jordond.filmstrip.picture.heif.heifCodedImages
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal class Assembly(
  val size: Size,
  val layout: AssemblyLayout,
  val filter: String,
  val frames: FrameKind,
  val format: String?,
  val texels: (String) -> List<ByteArray>?,
  val reference: String?,
  val post: String,
)

internal enum class FrameKind(
  val arguments: List<String>,
  val read: (InputStream, (Size, Long) -> Boolean, (RunFrame) -> Boolean) -> Int?,
) {
  Y4m(listOf("-f", "yuv4mpegpipe", "-strict", "-1", "-"), ::y4mFrames),

  Pam(listOf("-c:v", "pam", "-f", "image2pipe", "-"), ::pamFrames),
}

internal sealed interface AssemblyLayout {
  val items: List<Long>

  fun placement(
    index: Int,
    frame: Size,
    first: Size,
  ): Placement?

  class Tiles(
    private val grid: HeifGrid,
  ) : AssemblyLayout {
    override val items: List<Long> = grid.tiles

    override fun placement(
      index: Int,
      frame: Size,
      first: Size,
    ): Placement? {
      val covers =
        grid.columns.toLong() * first.width >= grid.size.width && grid.rows.toLong() * first.height >= grid.size.height
      if (frame != first || !covers) return null
      val x = index % grid.columns * first.width
      val y = index / grid.columns * first.height
      return Placement(0, 0, x, y, frame)
    }
  }

  class Cuts(
    private val cuts: List<HeifOverlayCut>,
    unshown: Long?,
  ) : AssemblyLayout {
    override val items: List<Long> = cuts.map { it.input.item }.ifEmpty { listOfNotNull(unshown) }

    override fun placement(
      index: Int,
      frame: Size,
      first: Size,
    ): Placement? {
      val cut = cuts.getOrNull(index) ?: return Placement.NONE
      val holds =
        cut.left.toLong() + cut.size.width <= frame.width && cut.top.toLong() + cut.size.height <= frame.height
      return if (holds) Placement(cut.left, cut.top, cut.x, cut.y, cut.size) else null
    }
  }
}

internal class Placement(
  val left: Int,
  val top: Int,
  val x: Int,
  val y: Int,
  val size: Size,
) {
  companion object {
    val NONE = Placement(0, 0, 0, 0, Size(0, 0))
  }
}

@Throws(InterruptedException::class)
internal fun <R : Any, T> assembled(
  ffmpeg: String,
  assembly: Assembly,
  bytes: ByteArray,
  deadline: Long,
  timeoutMillis: Long,
  scratch: File?,
  output: List<String>,
  collect: (InputStream) -> R?,
  parse: (R) -> T?,
): OverlayPictureRead<T> {
  val items = assembly.layout.items
  val images =
    if (items.isEmpty()) {
      emptyList()
    } else {
      heifCodedImages(bytes, items)
        ?: return OverlayPictureRead.Refused(CODED_IMAGES_REASON)
    }
  val runs = pictureRuns(images) ?: return OverlayPictureRead.Refused(CODED_IMAGES_REASON)
  val painting = Painting(assembly)
  for (run in runs) {
    val format = painting.canvas?.format
    val filter = if (format == null) assembly.filter else "${assembly.filter},format=$format"
    val command =
      decoding(ffmpeg) + listOf("-f", run.format, "-i", "-", "-fps_mode", "passthrough", "-vf", filter) +
        assembly.frames.arguments
    val read = ranToEnd(command, deadline, timeoutMillis, run::writeTo, { painting.ran(it, run.images) }, { it })
    painting.turnedDown?.let { return OverlayPictureRead.Refused(it) }
    when (read) {
      is OverlayPictureRead.Refused -> return read
      is OverlayPictureRead.Expired -> return read
      is OverlayPictureRead.Read -> read.value.refusal?.let { return OverlayPictureRead.Refused(it) }
    }
  }
  val (size, format) = painting.canvasShape() ?: return OverlayPictureRead.Refused(CODED_IMAGES_REASON)
  val raw = listOf("-f", "rawvideo", "-pix_fmt", format, "-s", "${size.width}x${size.height}")
  val post = (painting.tags + assembly.post).joinToString(",")
  val canvasBytes = { out: OutputStream -> painting.writeCanvas(out) }
  val reference =
    assembly.reference ?: return ranToEnd(
      decoding(ffmpeg) + raw + listOf("-i", "-", "-frames:v", "1", "-vf", post) + output,
      deadline,
      timeoutMillis,
      canvasBytes,
      collect,
      parse,
    )
  val first = pictureRun(images.take(1)) ?: return OverlayPictureRead.Refused(CODED_IMAGES_REASON)
  val file =
    try {
      scratchFile(scratch, ".${first.format}", first::writeTo)
    } catch (unwritable: IOException) {
      return OverlayPictureRead.Refused(unwritable.message.orEmpty())
    }
  val graph =
    "[1:v]$reference[ref];[ref][0:v]xstack=inputs=2:layout=0_0|0_0," +
      "crop=${size.width}:${size.height}:0:0:exact=1,${assembly.post}"
  return try {
    val inputs = raw + listOf("-i", "-") + INPUT_OPTIONS + listOf("-f", first.format, "-i", file.path)
    val graphed = listOf("-frames:v", "1", "-filter_complex_threads", "1", "-filter_complex", graph)
    ranToEnd(decoding(ffmpeg) + inputs + graphed + output, deadline, timeoutMillis, canvasBytes, collect, parse)
  } finally {
    file.delete()
  }
}

internal fun scratchFile(
  scratch: File?,
  suffix: String,
  write: (OutputStream) -> Unit,
): File {
  val file = File.createTempFile(SCRATCH_PREFIX, suffix, scratch)
  var written = false
  try {
    file.outputStream().buffered().use(write)
    written = true
  } finally {
    if (!written) file.delete()
  }
  return file
}

@Throws(InterruptedException::class)
internal fun <R : Any, T> decodedAlone(
  ffmpeg: String,
  item: Long,
  bytes: ByteArray,
  filter: String,
  deadline: Long,
  timeoutMillis: Long,
  output: List<String>,
  collect: (InputStream) -> R?,
  parse: (R) -> T?,
): OverlayPictureRead<T> {
  val run =
    heifCodedImages(bytes, listOf(item))?.let(::pictureRun) ?: return OverlayPictureRead.Refused(CODED_IMAGES_REASON)
  val command = decoding(ffmpeg) + listOf("-f", run.format, "-i", "-", "-frames:v", "1", "-vf", filter) + output
  return ranToEnd(command, deadline, timeoutMillis, run::writeTo, collect, parse)
}

internal const val CODED_IMAGES_REASON =
  "The overlay image's coded images cannot be read out of the file, so this overlay picture cannot be drawn."

internal fun codedImageSizeReason(
  item: Long,
  size: Size,
): String =
  "The overlay image's coded image $item decodes at ${size.width}x${size.height}, which does not fit where the " +
    "picture places it, so this overlay picture cannot be drawn."

internal fun codedImageFormatReason(
  item: Long,
  format: String,
  canvas: String,
): String =
  "The overlay image's coded image $item decodes as $format on a canvas of $canvas, so this overlay picture cannot " +
    "be drawn."

private fun decoding(ffmpeg: String): List<String> =
  listOf(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error") + INPUT_OPTIONS

private val INPUT_OPTIONS = listOf("-noautorotate", "-threads", "1")

internal class RunRead(
  val refusal: String?,
)

internal class Painting(
  private val assembly: Assembly,
) {
  @Volatile
  var canvas: PictureCanvas? =
    assembly.format?.let { format ->
      canvasPlanes(format)?.let { PictureCanvas.of(assembly.size, format, it, assembly.texels(format)) }
    }
  private var painted = 0
  private var first: Size? = null

  fun canvasShape(): Pair<Size, String>? = canvas?.let { it.size to it.format }

  fun writeCanvas(out: OutputStream) {
    val written = canvas ?: return
    canvas = null
    out.write(written.data)
  }

  var tags: List<String> = emptyList()

  private val frameBudget = assemblyFrameBudget(assembly.size)

  @Volatile
  var turnedDown: String? = null

  fun ran(
    stream: InputStream,
    images: Int,
  ): RunRead {
    val start = painted
    val admits = { size: Size, bytes: Long ->
      turnedDown =
        when {
          painted - start >= images -> CODED_IMAGES_REASON
          bytes > frameBudget -> codedImageSizeReason(assembly.layout.items[painted], size)
          else -> null
        }
      turnedDown == null
    }
    val read =
      assembly.frames.read(stream, admits) { frame ->
        turnedDown = paint(frame)
        turnedDown == null
      }
    return RunRead(turnedDown ?: CODED_IMAGES_REASON.takeIf { read == null || painted - start != images })
  }

  private fun paint(frame: RunFrame): String? {
    val item = assembly.layout.items[painted]
    val laid =
      canvas ?: PictureCanvas.of(assembly.size, frame.format, frame.planes, assembly.texels(frame.format)).also {
        canvas = it
      }
    if (frame.format != laid.format) return codedImageFormatReason(item, frame.format, laid.format)
    val start =
      first ?: frame.size.also {
        first = it
        tags = listOfNotNull(frame.aspect?.let { "setsar=$it" }, frame.range?.let { "setparams=range=$it" })
      }
    val placed = assembly.layout.placement(painted, frame.size, start) ?: return codedImageSizeReason(item, frame.size)
    laid.paint(frame, placed.left, placed.top, placed.x, placed.y, placed.size.width, placed.size.height)
    painted++
    return null
  }
}

private const val SCRATCH_PREFIX = "filmstrip-overlay"
