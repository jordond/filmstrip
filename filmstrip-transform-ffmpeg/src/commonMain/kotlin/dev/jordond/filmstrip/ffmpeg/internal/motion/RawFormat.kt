package dev.jordond.filmstrip.ffmpeg.internal.motion

import dev.jordond.filmstrip.geometry.Size

internal enum class RawPlaneKind { Luma, ChromaBlue, ChromaRed, Green, Blue, Red, Alpha }

internal class RawPlane(
  val kind: RawPlaneKind,
  val width: Int,
  val height: Int,
  val offset: Int,
)

internal class RawFormat(
  val name: String,
  val depth: Int,
  private val kinds: List<RawPlaneKind>,
  private val shiftX: Int = 0,
  private val shiftY: Int = 0,
) {
  val hasAlpha: Boolean get() = RawPlaneKind.Alpha in kinds

  val bytesPerSample: Int get() = if (depth > Byte.SIZE_BITS) 2 else 1

  val isFullRange: Boolean get() = name.startsWith("yuvj")

  fun planesOf(size: Size): List<RawPlane> {
    var offset = 0
    return kinds.map { kind ->
      val shrinks = kind == RawPlaneKind.ChromaBlue || kind == RawPlaneKind.ChromaRed
      val width = if (shrinks) -((-size.width) shr shiftX) else size.width
      val height = if (shrinks) -((-size.height) shr shiftY) else size.height
      RawPlane(kind, width, height, offset).also { offset += width * height * bytesPerSample }
    }
  }

  fun bytesOf(size: Size): Int = planesOf(size).last().let { it.offset + it.width * it.height * bytesPerSample }

  companion object {
    fun of(
      decoded: String?,
      keepsAlpha: Boolean,
    ): RawFormat {
      val named = rawFormatNamed(CARRIED_AS[decoded] ?: decoded.orEmpty())
      val format = named ?: rawFormatNamed(carriedAs(decoded.orEmpty())) ?: DEEPEST
      return if (keepsAlpha && !format.hasAlpha) format.withAlpha() else format
    }

    val TONE_MAPPED: RawFormat = checkNotNull(rawFormatNamed("yuv420p"))
  }
}

private fun RawFormat.withAlpha(): RawFormat =
  when {
    name.startsWith("gbrp") -> rawFormatNamed(name.replace("gbrp", "gbrap"))
    name.startsWith("yuvj") -> null
    else -> rawFormatNamed(name.replace("yuv", "yuva"))
  } ?: DEEPEST_ALPHA

internal fun rawFormatNamed(name: String): RawFormat? {
  if (name !in CARRIED) return null
  val depth =
    Regex("p?(\\d+)le$")
      .find(name)
      ?.groupValues
      ?.get(1)
      ?.toInt() ?: Byte.SIZE_BITS
  val alpha = if (name.startsWith("yuva") || name.startsWith("gbrap")) listOf(RawPlaneKind.Alpha) else emptyList()
  if (name.startsWith("gray")) return RawFormat(name, depth, listOf(RawPlaneKind.Luma))
  if (name.startsWith("gbr")) return RawFormat(name, depth, RGB_KINDS + alpha)
  val (shiftX, shiftY) = SHIFTS.getValue(Regex("4\\d\\d").find(name)?.value.orEmpty())
  return RawFormat(name, depth, YCBCR_KINDS + alpha, shiftX, shiftY)
}

private fun carriedAs(decoded: String): String {
  val depth = DEEP_RGB.firstOrNull { decoded.contains(it.first) }?.second.orEmpty()
  return when {
    PACKED_ALPHA.containsMatchIn(decoded) -> "gbrap$depth"
    PACKED_RGB.containsMatchIn(decoded) -> "gbrp$depth"
    else -> ""
  }
}

private val YCBCR_KINDS = listOf(RawPlaneKind.Luma, RawPlaneKind.ChromaBlue, RawPlaneKind.ChromaRed)
private val RGB_KINDS = listOf(RawPlaneKind.Green, RawPlaneKind.Blue, RawPlaneKind.Red)

private val SHIFTS =
  mapOf(
    "444" to (0 to 0),
    "422" to (1 to 0),
    "420" to (1 to 1),
    "440" to (0 to 1),
    "411" to (2 to 0),
    "410" to (2 to 2),
  )

private val CARRIED: Set<String> =
  buildSet {
    listOf("420", "422", "444", "440", "411", "410").forEach { add("yuv${it}p") }
    listOf("420", "422", "444", "440").forEach { add("yuvj${it}p") }
    listOf("420", "422", "444").forEach { chroma ->
      add("yuva${chroma}p")
      listOf(9, 10, 12, 14, 16).forEach { add("yuv${chroma}p${it}le") }
      listOf(10, 16).forEach { add("yuva${chroma}p${it}le") }
    }
    add("yuva422p12le")
    add("yuva444p12le")
    add("gbrp")
    add("gbrap")
    listOf(10, 12, 14, 16).forEach { add("gbrp${it}le") }
    listOf(10, 12, 16).forEach { add("gbrap${it}le") }
    add("gray")
    listOf(10, 12, 16).forEach { add("gray${it}le") }
  }

private val CARRIED_AS =
  mapOf(
    "nv12" to "yuv420p",
    "nv21" to "yuv420p",
    "nv16" to "yuv422p",
    "nv24" to "yuv444p",
    "nv42" to "yuv444p",
    "yuyv422" to "yuv422p",
    "uyvy422" to "yuv422p",
    "yvyu422" to "yuv422p",
    "uyyvyy411" to "yuv411p",
    "p010le" to "yuv420p10le",
    "p012le" to "yuv420p12le",
    "p016le" to "yuv420p16le",
    "p210le" to "yuv422p10le",
    "p212le" to "yuv422p12le",
    "p216le" to "yuv422p16le",
    "p410le" to "yuv444p10le",
    "p412le" to "yuv444p12le",
    "p416le" to "yuv444p16le",
    "y210le" to "yuv422p10le",
    "y212le" to "yuv422p12le",
    "v210" to "yuv422p10le",
    "ya8" to "yuva444p",
    "ayuv" to "yuva444p",
    "vuya" to "yuva444p",
    "ayuv64le" to "yuva444p16le",
    "pal8" to "gbrap",
  )

private val PACKED_ALPHA = Regex("rgba|bgra|argb|abgr")
private val PACKED_RGB = Regex("^(x2)?(0?rgb|0?bgr)")
private val DEEP_RGB = listOf("64" to "16le", "48" to "16le", "x2" to "10le", "f16" to "16le", "f32" to "16le")

private val DEEPEST = checkNotNull(rawFormatNamed("yuv444p16le"))
private val DEEPEST_ALPHA = checkNotNull(rawFormatNamed("yuva444p16le"))
