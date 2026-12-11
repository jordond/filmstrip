package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.lowering.SdColor
import dev.jordond.filmstrip.ffmpeg.internal.lowering.sdColorOf
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.frameRateOf
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.audioLanguageOf
import dev.jordond.filmstrip.media.audioTrackIdOf
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media.trackCodecOf
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal val PROBE_ARGUMENTS: List<String> =
  listOf("-v", "error", "-show_streams", "-show_format", "-of", "default")

internal class ProbeSection(
  val name: String,
  val values: Map<String, String>,
  val children: List<ProbeSection>,
) {
  operator fun get(key: String): String? = values[key]

  fun child(name: String): ProbeSection? = children.firstOrNull { it.name == name }
}

internal fun parseProbeSections(output: String): List<ProbeSection> {
  val roots = mutableListOf<ProbeSection>()
  val stack = ArrayDeque<Pair<String, MutableList<Pair<String, String>>>>()
  val childrenOf = mutableMapOf<Int, MutableList<ProbeSection>>()

  output.lineSequence().forEach { raw ->
    val line = raw.trim()
    when {
      line.startsWith("[/") -> {
        val (name, values) = stack.removeLastOrNull() ?: return@forEach
        val section = ProbeSection(name, values.toMap(), childrenOf.remove(stack.size + 1).orEmpty())
        if (stack.isEmpty()) roots += section else childrenOf.getOrPut(stack.size) { mutableListOf() } += section
      }
      line.startsWith("[") && line.endsWith("]") -> {
        stack.addLast(line.trim('[', ']') to mutableListOf())
      }
      line.contains('=') -> {
        stack.lastOrNull()?.second?.add(line.substringBefore('=') to line.substringAfter('='))
      }
    }
  }

  return roots
}

internal fun parseDecodedFrame(output: String): DecodedFrame {
  val video = parseProbeSections(output).firstOrNull { it.name == "STREAM" && it["codec_type"] == "video" }
  return DecodedFrame(
    pixelFormat = video?.get("pix_fmt"),
    range = video?.get("color_range"),
    matrix = video?.get("color_space"),
    primaries = video?.get("color_primaries"),
    transfer = video?.get("color_transfer"),
    chromaLocation = video?.get("chroma_location"),
  )
}

internal fun parseSdColor(output: String): SdColor? {
  val video = parseProbeSections(output).firstOrNull { it.name == "STREAM" && it["codec_type"] == "video" }
  return video?.let { sdColorOf(it["color_primaries"], it["color_space"], it["color_transfer"]) }
}

internal fun parseMediaInfo(
  output: String,
  movieLength: Duration? = null,
): MediaInfo? {
  val sections = parseProbeSections(output)
  val streams = sections.filter { it.name == "STREAM" }
  val format = sections.firstOrNull { it.name == "FORMAT" }

  val video = streams.firstOrNull { it["codec_type"] == "video" }
  val audio = streams.filter { it["codec_type"] == "audio" }
  if (video == null && audio.isEmpty()) return null

  val durationSeconds =
    format?.get("duration")?.toDoubleOrNull()
      ?: video?.get("duration")?.toDoubleOrNull()
      ?: audio.firstOrNull()?.get("duration")?.toDoubleOrNull()
      ?: 0.0

  return MediaInfo(
    duration = movieLength?.takeIf { format.isMovie() } ?: durationSeconds.seconds,
    video = video?.toVideoTrack(),
    audioTracks = audio.mapIndexed { ordinal, stream -> stream.toAudioTrack(ordinal, format.isMovie()) },
    isExportable = true,
  )
}

private fun ProbeSection.codecName(): String {
  val tag = this["codec_tag_string"]?.takeIf { it.isNotBlank() && it != UNTAGGED }
  val name = this["codec_name"].orEmpty()
  return if (tag == MPEG4_AUDIO_TAG && name != "aac" && name.isNotBlank()) name else tag ?: name
}

private const val MPEG4_AUDIO_TAG = "mp4a"

private fun ProbeSection.pixelFormatDepth(): Int? {
  val format = this["pix_fmt"]?.takeIf { it.isNotBlank() } ?: return null
  return DEEP_FORMATS.firstOrNull { (marker, _) -> format.contains(marker) }?.second ?: EIGHT_BIT
}

private fun ProbeSection.pixelFormatHasAlpha(): Boolean {
  val format = this["pix_fmt"] ?: return false
  return ALPHA_FORMATS.containsMatchIn(format)
}

internal val ALPHA_FORMATS = Regex("^(yuva|ya\\d|ayuv|gbrap)|rgba|bgra|argb|abgr")

private fun ProbeSection.toVideoTrack(): VideoTrackInfo {
  val coded = Size(this["width"]?.toIntOrNull() ?: 0, this["height"]?.toIntOrNull() ?: 0)
  val rotation = rotationDegrees()
  val pixelAspect = ratio(this["sample_aspect_ratio"]) ?: 1f

  return VideoTrackInfo(
    codedSize = coded,
    displaySize = displaySizeOf(coded, rotation, pixelAspect),
    rotationDegrees = rotation,
    pixelAspectRatio = pixelAspect,
    frameRate = (ratio(this["avg_frame_rate"]) ?: ratio(this["r_frame_rate"]))?.let { frameRateOf(it.toDouble()) },
    codec = trackCodecOf(codecName()),
    bitDepth = this["bits_per_raw_sample"]?.toIntOrNull() ?: pixelFormatDepth(),
    colorSpace =
      when (this["color_space"]) {
        "bt709" -> ColorSpace.Bt709
        "bt2020nc", "bt2020c" -> ColorSpace.Bt2020
        "smpte170m", "bt470bg" -> ColorSpace.Bt601
        else -> ColorSpace.Unknown
      },
    hdrTransfer =
      when (this["color_transfer"]) {
        "arib-std-b67" -> HdrTransfer.Hlg
        "smpte2084" -> HdrTransfer.Pq
        else -> null
      },
    bitrate = this["bit_rate"]?.toLongOrNull()?.takeIf { it > 0 }?.let(::Bitrate),
    hasAlpha = pixelFormatHasAlpha(),
  )
}

private fun ProbeSection.toAudioTrack(
  ordinal: Int,
  isMovie: Boolean,
): AudioTrackInfo =
  AudioTrackInfo(
    id = audioTrackIdOf(isMovie, this["id"]?.removePrefix(HEX)?.toLongOrNull(radix = 16), ordinal),
    codec = trackCodecOf(codecName()),
    sampleRate = this["sample_rate"]?.toIntOrNull() ?: 0,
    channelCount = this["channels"]?.toIntOrNull() ?: 0,
    bitrate = this["bit_rate"]?.toLongOrNull()?.takeIf { it > 0 }?.let(::Bitrate),
    language = audioLanguageOf(this["TAG:language"]),
    isDefault = this["DISPOSITION:default"] == "1",
  )

private fun ProbeSection?.isMovie(): Boolean = this?.get("format_name")?.split(',')?.contains("mov") == true

private fun ProbeSection.rotationDegrees(): Int {
  val fromSideData = child("SIDE_DATA")?.get("rotation")?.toDoubleOrNull()?.let { -it }
  val fromTag = this["TAG:rotate"]?.toDoubleOrNull()
  val degrees = fromSideData ?: fromTag ?: return 0
  return ((degrees.roundToInt() % FULL_TURN) + FULL_TURN) % FULL_TURN
}

private fun ratio(value: String?): Float? {
  val text = value ?: return null
  val parts = text.split('/', ':')
  if (parts.size != 2) return text.toFloatOrNull()?.takeIf { it > 0f }
  val numerator = parts[0].toFloatOrNull() ?: return null
  val denominator = parts[1].toFloatOrNull() ?: return null
  if (numerator <= 0f || denominator <= 0f) return null
  return numerator / denominator
}

private const val FULL_TURN = 360
private const val HEX = "0x"
private const val EIGHT_BIT = 8

private const val UNTAGGED = "[0][0][0][0]"

private val DEEP_FORMATS = listOf("12" to 12, "10" to 10)
