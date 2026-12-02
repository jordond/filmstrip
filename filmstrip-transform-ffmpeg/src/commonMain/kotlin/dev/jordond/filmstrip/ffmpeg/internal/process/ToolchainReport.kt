package dev.jordond.filmstrip.ffmpeg.internal.process

internal const val MINIMUM_MAJOR: Int = 8
internal const val MINIMUM_MINOR: Int = 0

internal const val MINIMUM_LIBAVFORMAT_MAJOR: Int = 62
internal const val MINIMUM_LIBAVFORMAT_MINOR: Int = 3

internal class FfmpegVersion(
  val banner: String,
  val major: Int?,
  val minor: Int?,
  val libavformatMajor: Int? = null,
  val libavformatMinor: Int? = null,
) {
  fun meetsFloor(): Boolean {
    major?.let { return it > MINIMUM_MAJOR || (it == MINIMUM_MAJOR && (minor ?: 0) >= MINIMUM_MINOR) }
    val library = libavformatMajor ?: return false
    return library > MINIMUM_LIBAVFORMAT_MAJOR ||
      (library == MINIMUM_LIBAVFORMAT_MAJOR && (libavformatMinor ?: 0) >= MINIMUM_LIBAVFORMAT_MINOR)
  }

  val readable: Boolean
    get() = major != null || libavformatMajor != null

  val printed: String
    get() = banner.removePrefix("ffmpeg version ").substringBefore(' ')
}

internal fun parseVersion(output: String): FfmpegVersion {
  val banner =
    output
      .lineSequence()
      .firstOrNull { it.isNotBlank() }
      ?.trim()
      .orEmpty()
  val token = banner.removePrefix("ffmpeg version ").substringBefore(' ').removePrefix("n")
  val match = VERSION_PATTERN.find(token)
  val library = LIBAVFORMAT_PATTERN.find(output)?.groupValues
  return FfmpegVersion(
    banner = banner,
    major = match?.groupValues?.get(1)?.toIntOrNull(),
    minor = match?.groupValues?.get(2)?.toIntOrNull(),
    libavformatMajor = library?.get(1)?.toIntOrNull(),
    libavformatMinor = library?.get(2)?.toIntOrNull(),
  )
}

private val VERSION_PATTERN = Regex("""^(\d+)\.(\d+)""")
private val LIBAVFORMAT_PATTERN = Regex("""^\s*libavformat\s+(\d+)\.\s*(\d+)\.""", RegexOption.MULTILINE)

internal fun parseNameListing(output: String): Set<String> {
  val body = output.substringAfter("\n --", missingDelimiterValue = output)
  return body
    .lineSequence()
    .mapNotNull { line ->
      val parts = line.trim().split(WHITESPACE)
      if (parts.size < 2) return@mapNotNull null
      parts[1].takeIf { it.isNotBlank() && it.first().isLetter() }
    }.toSet()
}

internal fun parseInputProtocols(output: String): Set<String> =
  output
    .substringAfter("Input:", missingDelimiterValue = "")
    .substringBefore("Output:")
    .lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .toSet()

internal const val PACKET_DROP_FILTER: String = "noise"

internal fun parseBitstreamFilters(output: String): Set<String> =
  output
    .substringAfter("Bitstream filters:", missingDelimiterValue = "")
    .lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .toSet()

private val WHITESPACE = Regex("""\s+""")
