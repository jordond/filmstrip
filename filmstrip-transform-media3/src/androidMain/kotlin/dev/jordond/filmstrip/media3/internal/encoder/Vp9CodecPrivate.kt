package dev.jordond.filmstrip.media3.internal.encoder

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Codec

internal class Vp9InitData(
  private val delegate: Codec,
  private val requested: Format,
) : Codec by delegate {
  override fun getOutputFormat(): Format? {
    val written = delegate.outputFormat ?: return null
    if (written.sampleMimeType != MimeTypes.VIDEO_VP9 || written.initializationData.isNotEmpty()) return written
    val sized = written.buildUpon().setWidth(requested.width).setHeight(requested.height)
    val config = vp9CodecPrivateOf(requested) ?: return written
    return sized.setInitializationData(listOf(config)).build()
  }
}

internal fun vp9Described(
  created: Codec,
  requested: Format,
  writesVpcC: Boolean = true,
): Codec =
  if (writesVpcC && requested.sampleMimeType == MimeTypes.VIDEO_VP9) Vp9InitData(created, requested) else created

internal class Vp9Config(
  val profile: Int,
  val level: Int,
  val bitDepth: Int,
  val chroma: Int,
)

internal fun vp9ConfigOf(format: Format): Vp9Config? {
  val config = format.initializationData.firstOrNull()?.takeIf { it.isNotEmpty() }
  return when {
    config == null -> configAt(null, null, formatDepthOf(format), null)
    format.carriesVpcC() -> vpcCConfigOf(config)
    else -> matroskaConfigOf(config, formatDepthOf(format))
  }
}

internal fun vp9CodecPrivateOf(
  format: Format,
  probedRate: Float? = null,
): ByteArray? {
  val config = vp9ConfigOf(format) ?: return null
  val color = format.colorInfo
  val full = if (color?.colorRange == C.COLOR_RANGE_FULL) 1 else 0
  val packed = (config.bitDepth shl BIT_DEPTH_SHIFT) or (config.chroma shl CHROMA_SHIFT) or full
  return byteArrayOf(
    VERSION,
    0,
    0,
    0,
    config.profile.toByte(),
    levelFor(format, config, probedRate).toByte(),
    packed.toByte(),
    primariesOf(color).toByte(),
    transferOf(color).toByte(),
    matrixOf(color).toByte(),
    0,
    0,
  )
}

internal fun vp9MatroskaPrivateOf(
  format: Format,
  probedRate: Float? = null,
): ByteArray? {
  val config = vp9ConfigOf(format) ?: return null
  return byteArrayOf(
    MATROSKA_PROFILE_ID.toByte(),
    1,
    config.profile.toByte(),
    MATROSKA_LEVEL_ID.toByte(),
    1,
    levelFor(format, config, probedRate).toByte(),
    MATROSKA_BIT_DEPTH_ID.toByte(),
    1,
    config.bitDepth.toByte(),
    MATROSKA_CHROMA_ID.toByte(),
    1,
    config.chroma.toByte(),
  )
}

internal fun Format.carriesVpcC(): Boolean =
  initializationData.firstOrNull()?.let { it.size >= VPCC_HEADER.size && it.take(VPCC_HEADER.size) == VPCC_HEADER } ==
    true

private fun formatDepthOf(format: Format): Int? = format.colorInfo?.lumaBitdepth?.takeIf { it != Format.NO_VALUE }

private fun levelFor(
  format: Format,
  config: Vp9Config,
  probedRate: Float?,
): Int {
  val rate = format.frameRate.takeIf { it > 0f } ?: probedRate?.takeIf { it > 0f }
  return if (rate == null && config.level > 0) config.level else vp9LevelOf(format.width, format.height, rate ?: 0f)
}

private fun vpcCConfigOf(config: ByteArray): Vp9Config? {
  if (config.size < VPCC_PREFIX) return null
  val packed = config[VPCC_PACKED_AT].toInt() and 0xFF
  return Vp9Config(
    profile = config[VPCC_PROFILE_AT].toInt(),
    level = config[VPCC_LEVEL_AT].toInt() and 0xFF,
    bitDepth = packed ushr BIT_DEPTH_SHIFT,
    chroma = (packed ushr CHROMA_SHIFT) and CHROMA_MASK,
  ).takeIf { it.profile in PROFILES && it.bitDepth in BIT_DEPTHS && it.chroma in CHROMAS }
}

private fun matroskaConfigOf(
  codecPrivate: ByteArray,
  formatDepth: Int?,
): Vp9Config? {
  val fields = matroskaFieldsOf(codecPrivate) ?: return null
  return configAt(
    fields[MATROSKA_PROFILE_ID],
    fields[MATROSKA_CHROMA_ID],
    fields[MATROSKA_BIT_DEPTH_ID] ?: formatDepth,
    fields[MATROSKA_LEVEL_ID],
  )
}

private fun configAt(
  profile: Int?,
  chroma: Int?,
  depth: Int?,
  level: Int?,
): Vp9Config? {
  val bitDepth = depth ?: EIGHT_BIT
  val deep = bitDepth > EIGHT_BIT
  val known = chroma ?: if (profile == null || profile == PROFILE_ZERO || profile == PROFILE_TWO) CHROMA_420 else null
  if (known == null) return null
  val implied =
    if (known == CHROMA_420 || known == CHROMA_420_VERTICAL) {
      if (deep) PROFILE_TWO else PROFILE_ZERO
    } else {
      if (deep) PROFILE_THREE else PROFILE_ONE
    }
  return Vp9Config(profile ?: implied, level ?: 0, bitDepth, known)
    .takeIf { it.profile in PROFILES && it.bitDepth in BIT_DEPTHS && it.chroma in CHROMAS }
}

private fun matroskaFieldsOf(codecPrivate: ByteArray): Map<Int, Int>? {
  val fields = mutableMapOf<Int, Int>()
  var at = 0
  while (at < codecPrivate.size) {
    if (at + 2 > codecPrivate.size) return null
    val length = codecPrivate[at + 1].toInt() and 0xFF
    if (at + 2 + length > codecPrivate.size) return null
    if (length == 1) fields[codecPrivate[at].toInt() and 0xFF] = codecPrivate[at + 2].toInt() and 0xFF
    at += 2 + length
  }
  return fields
}

private class Vp9Level(
  val level: Int,
  val sampleRate: Long,
  val pictureSize: Long,
  val dimension: Int,
)

private val VP9_LEVELS =
  listOf(
    Vp9Level(10, 829_440, 36_864, 512),
    Vp9Level(11, 2_764_800, 73_728, 768),
    Vp9Level(20, 4_608_000, 122_880, 960),
    Vp9Level(21, 9_216_000, 245_760, 1_344),
    Vp9Level(30, 20_736_000, 552_960, 2_048),
    Vp9Level(31, 36_864_000, 983_040, 2_752),
    Vp9Level(40, 83_558_400, 2_228_224, 4_160),
    Vp9Level(41, 160_432_128, 2_228_224, 4_160),
    Vp9Level(50, 311_951_360, 8_912_896, 8_384),
    Vp9Level(51, 588_251_136, 8_912_896, 8_384),
    Vp9Level(52, 1_176_502_272, 8_912_896, 8_384),
    Vp9Level(60, 1_176_502_272, 35_651_584, 16_832),
    Vp9Level(61, 2_353_004_544, 35_651_584, 16_832),
    Vp9Level(62, 4_706_009_088, 35_651_584, 16_832),
  )

private fun vp9LevelOf(
  width: Int,
  height: Int,
  rate: Float,
): Int {
  val picture = width.toLong() * height
  val samples = picture * rate
  return (
    VP9_LEVELS.firstOrNull {
      picture <= it.pictureSize && maxOf(width, height) <= it.dimension && samples <= it.sampleRate
    } ?: VP9_LEVELS.last()
  ).level
}

private fun primariesOf(color: ColorInfo?): Int =
  when (color?.colorSpace) {
    C.COLOR_SPACE_BT709 -> 1
    C.COLOR_SPACE_BT601 -> 6
    C.COLOR_SPACE_BT2020 -> 9
    else -> UNSPECIFIED
  }

private fun matrixOf(color: ColorInfo?): Int = primariesOf(color)

private fun transferOf(color: ColorInfo?): Int =
  when (color?.colorTransfer) {
    C.COLOR_TRANSFER_SDR -> 1
    C.COLOR_TRANSFER_SRGB -> 13
    C.COLOR_TRANSFER_LINEAR -> 8
    C.COLOR_TRANSFER_ST2084 -> 16
    C.COLOR_TRANSFER_HLG -> 18
    else -> UNSPECIFIED
  }

private const val VERSION: Byte = 1
private const val MATROSKA_PROFILE_ID = 1
private const val MATROSKA_LEVEL_ID = 2
private const val MATROSKA_BIT_DEPTH_ID = 3
private const val MATROSKA_CHROMA_ID = 4
private const val VPCC_PROFILE_AT = 4
private const val VPCC_LEVEL_AT = 5
private const val VPCC_PACKED_AT = 6
private const val VPCC_PREFIX = 7
private const val CHROMA_MASK = 7
private val VPCC_HEADER = listOf<Byte>(1, 0, 0, 0)
private const val EIGHT_BIT = 8
private const val PROFILE_ZERO = 0
private const val PROFILE_ONE = 1
private const val PROFILE_TWO = 2
private const val PROFILE_THREE = 3
private val PROFILES = 0..3
private val BIT_DEPTHS = listOf(8, 10, 12)
private val CHROMAS = 0..4
private const val CHROMA_420_VERTICAL = 0
private const val CHROMA_420 = 1
private const val BIT_DEPTH_SHIFT = 4
private const val CHROMA_SHIFT = 1
private const val UNSPECIFIED = 2
