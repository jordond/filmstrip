package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.AudioTrackInfo
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.TrackCodec
import dev.jordond.filmstrip.media.TrackHeader
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.audioLanguageOf
import dev.jordond.filmstrip.media.audioTrackIdOf
import dev.jordond.filmstrip.media.containerExtensionOf
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media.probeSolid
import dev.jordond.filmstrip.media.trackCodecOf
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.estimatedDataRate
import platform.AVFoundation.exportable
import platform.AVFoundation.languageCode
import platform.AVFoundation.minFrameDuration
import platform.AVFoundation.naturalSize
import platform.AVFoundation.nominalFrameRate
import platform.AVFoundation.playable
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreFoundation.CFBooleanGetTypeID
import platform.CoreFoundation.CFBooleanGetValue
import platform.CoreFoundation.CFDictionaryGetTypeID
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFNumberGetTypeID
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCompare
import platform.CoreFoundation.CFStringGetTypeID
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFCompareEqualTo
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreMedia.CMAudioFormatDescriptionGetStreamBasicDescription
import platform.CoreMedia.CMFormatDescriptionGetExtension
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.CMFormatDescriptionRef
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.kCMFormatDescriptionExtension_BitsPerComponent
import platform.CoreMedia.kCMFormatDescriptionExtension_ContainsAlphaChannel
import platform.CoreMedia.kCMFormatDescriptionExtension_Depth
import platform.CoreMedia.kCMFormatDescriptionExtension_VerbatimISOSampleEntry
import platform.CoreMedia.kCMFormatDescriptionExtension_VerbatimSampleDescription
import platform.CoreVideo.kCVImageBufferColorPrimariesKey
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_2020
import platform.CoreVideo.kCVImageBufferColorPrimaries_ITU_R_709_2
import platform.CoreVideo.kCVImageBufferColorPrimaries_SMPTE_C
import platform.CoreVideo.kCVImageBufferPixelAspectRatioHorizontalSpacingKey
import platform.CoreVideo.kCVImageBufferPixelAspectRatioKey
import platform.CoreVideo.kCVImageBufferPixelAspectRatioVerticalSpacingKey
import platform.CoreVideo.kCVImageBufferTransferFunctionKey
import platform.CoreVideo.kCVImageBufferTransferFunction_ITU_R_2100_HLG
import platform.CoreVideo.kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ
import platform.CoreVideo.kCVImageBufferYCbCrMatrixKey
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_2020
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_601_4
import platform.CoreVideo.kCVImageBufferYCbCrMatrix_ITU_R_709_2
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
internal actual class PlatformProber internal constructor(
  private val bytesRoot: String,
) {
  actual constructor() : this(AppleScratch.defaultRoot)

  actual suspend fun read(source: MediaSource): SourceRead = SourceLeases().use { read(source, it) }

  private suspend fun read(
    source: MediaSource,
    leases: SourceLeases,
  ): SourceRead =
    withContext(Dispatchers.Default) {
      AppleDecoders.registerSupplemental()
      val url =
        when (val arm = source) {
          is MediaSource.Image -> {
            return@withContext probeImage(arm).toSourceRead()
          }
          is MediaSource.Solid -> {
            return@withContext probeSolid(arm).toSourceRead()
          }
          is MediaSource.Path, is MediaSource.Uri, is MediaSource.Bytes -> {
            try {
              AppleScratch.openableUrl(arm, leases, bytesRoot, revalidate = true)
            } catch (failure: MediaBytesFileFailure) {
              return@withContext SourceRead.Failed(FilmstripError.SourceUnreadable(failure.source, failure.message))
            } catch (failure: SourceRemuxFailure) {
              return@withContext SourceRead.Failed(FilmstripError.SourceUnreadable(failure.source, failure.message))
            }
          }
        } ?: return@withContext SourceRead.Failed(
          FilmstripError.SourceUnreadable(source.describe(), "The source is not a valid URL."),
        )

      withContext(Dispatchers.IO) { sampleTableOverrunAt(url) }?.let { missing ->
        return@withContext SourceRead.Failed(truncatedSource(source.describe(), missing))
      }

      val asset = AVURLAsset(uRL = url, options = null)
      val videoTrack = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull() as? AVAssetTrack
      val audioTracks = asset.tracksWithMediaType(AVMediaTypeAudio).filterIsInstance<AVAssetTrack>()

      if (videoTrack == null && audioTracks.isEmpty()) {
        return@withContext SourceRead.Failed(
          FilmstripError.SourceUnreadable(
            source.describe(),
            if (source is MediaSource.Bytes) {
              AppleScratch.unreadableUnder(containerExtensionOf(source.unsafeBytes(), source.hint))
            } else {
              "The asset has no readable video or audio track."
            },
          ),
        )
      }

      val info =
        MediaInfo(
          duration = withContext(Dispatchers.IO) { movieDurationAt(url) } ?: CMTimeGetSeconds(asset.duration).seconds,
          video = videoTrack?.toInfo(),
          audioTracks = audioTracks.toInfo(withContext(Dispatchers.IO) { trackHeadersAt(url) }),
          isExportable = asset.exportable,
        )

      when {
        videoTrack != null && !videoTrack.playable -> {
          noVideoDecoder(info, videoTrack.readFormat().codec.name)
        }
        videoTrack != null && !withContext(Dispatchers.IO) { asset.decodesFirstFrame(videoTrack) } -> {
          SourceRead.Failed(undecodableSource(source.describe()))
        }
        else -> {
          SourceRead.Read(info)
        }
      }
    }

  private fun List<AVAssetTrack>.toInfo(headers: List<TrackHeader>?): List<AudioTrackInfo> {
    val isMovie = any { it.isMovieTrack() }
    return mapIndexed { ordinal, track ->
      val id = audioTrackIdOf(isMovie, track.trackID.toLong(), ordinal)
      AudioTrackInfo(
        id = id,
        codec = track.readFormat().codec,
        sampleRate = track.streamDescription { description -> description.mSampleRate.roundToInt() } ?: 0,
        channelCount = track.streamDescription { description -> description.mChannelsPerFrame.toInt() } ?: 0,
        bitrate =
          track.estimatedDataRate
            .takeIf { rate -> rate > 0f }
            ?.let { rate -> Bitrate(rate.toLong()) },
        language = audioLanguageOf(track.languageCode),
        isDefault = headers?.firstOrNull { it.id == id.value }?.isEnabled ?: false,
      )
    }
  }

  private fun AVAssetTrack.isMovieTrack(): Boolean {
    val format = copyFormatDescription() ?: return false
    return try {
      MOVIE_SAMPLE_ENTRIES.any { key -> CMFormatDescriptionGetExtension(format, key) != null }
    } finally {
      CFRelease(format)
    }
  }

  private fun AVAssetTrack.toInfo(): VideoTrackInfo {
    val rotation = rotationDegrees()
    val coded =
      naturalSize.useContents {
        Size(width = width.roundToInt(), height = height.roundToInt())
      }

    val format = readFormat()

    return VideoTrackInfo(
      codedSize = coded,
      displaySize = displaySizeOf(coded, rotation, format.pixelAspectRatio),
      rotationDegrees = rotation,
      pixelAspectRatio = format.pixelAspectRatio,
      frameRate = frameRate()?.let { frameRateOf(it.toDouble()) },
      codec = format.codec,
      bitDepth = format.bitDepth,
      colorSpace = format.colorSpace,
      hdrTransfer = format.hdrTransfer,
      bitrate = estimatedDataRate.takeIf { it > 0f }?.let { Bitrate(it.toLong()) },
      hasAlpha = format.hasAlpha,
    )
  }

  private fun AVAssetTrack.frameRate(): Float? {
    val nominal = nominalFrameRate
    if (nominal > 0f) return nominal
    val seconds = CMTimeGetSeconds(minFrameDuration)
    return if (seconds > 0.0) (1.0 / seconds).toFloat() else null
  }

  private fun AVAssetTrack.rotationDegrees(): Int =
    preferredTransform.useContents {
      val degrees = atan2(b, a) * DEGREES_PER_RADIAN
      val normalised = ((degrees.roundToInt() % FULL_TURN) + FULL_TURN) % FULL_TURN
      QUARTER_TURNS.minByOrNull { abs(it - normalised) } ?: 0
    }

  private class TrackFormat(
    val codec: TrackCodec,
    val bitDepth: Int?,
    val colorSpace: ColorSpace,
    val hdrTransfer: HdrTransfer?,
    val pixelAspectRatio: Float,
    val hasAlpha: Boolean,
  )

  private fun AVAssetTrack.readFormat(): TrackFormat {
    val format = copyFormatDescription() ?: return UNKNOWN_FORMAT

    try {
      return TrackFormat(
        codec = format.codec(),
        bitDepth = format.bitsPerComponent(),
        colorSpace = format.colorSpace(),
        hdrTransfer = format.hdrTransfer(),
        pixelAspectRatio = format.pixelAspectRatio(),
        hasAlpha = format.carriesAlpha(),
      )
    } finally {
      CFRelease(format)
    }
  }

  private fun CMFormatDescriptionRef.codec(): TrackCodec {
    val code = CMFormatDescriptionGetMediaSubType(this)
    val name =
      buildString {
        for (shift in FOUR_CC_SHIFTS) {
          append(((code shr shift) and BYTE_MASK).toInt().toChar())
        }
      }

    return trackCodecOf(name.trim())
  }

  private fun CMFormatDescriptionRef.carriesAlpha(): Boolean {
    val flagged = CMFormatDescriptionGetExtension(this, kCMFormatDescriptionExtension_ContainsAlphaChannel)
    if (flagged != null && CFGetTypeID(flagged) == CFBooleanGetTypeID() && CFBooleanGetValue(flagged.reinterpret())) {
      return true
    }

    val subType = CMFormatDescriptionGetMediaSubType(this)
    if (subType != PRORES_4444 && subType != PRORES_4444_XQ) return false
    val depth = CMFormatDescriptionGetExtension(this, kCMFormatDescriptionExtension_Depth) ?: return false
    if (CFGetTypeID(depth) != CFNumberGetTypeID()) return false

    return memScoped {
      val bits = alloc<IntVar>()
      CFNumberGetValue(depth.reinterpret(), kCFNumberIntType, bits.ptr) && bits.value == PRORES_ALPHA_DEPTH
    }
  }

  private fun CMFormatDescriptionRef.bitsPerComponent(): Int? {
    val value = CMFormatDescriptionGetExtension(this, kCMFormatDescriptionExtension_BitsPerComponent) ?: return null
    if (CFGetTypeID(value) != CFNumberGetTypeID()) return null

    return memScoped {
      val bits = alloc<IntVar>()
      if (CFNumberGetValue(value.reinterpret(), kCFNumberIntType, bits.ptr)) bits.value else null
    }
  }

  private fun CMFormatDescriptionRef.colorSpace(): ColorSpace {
    val matrix = CMFormatDescriptionGetExtension(this, kCVImageBufferYCbCrMatrixKey)
    if (matrix != null) {
      return when {
        matrix.matches(kCVImageBufferYCbCrMatrix_ITU_R_709_2) -> ColorSpace.Bt709
        matrix.matches(kCVImageBufferYCbCrMatrix_ITU_R_601_4) -> ColorSpace.Bt601
        matrix.matches(kCVImageBufferYCbCrMatrix_ITU_R_2020) -> ColorSpace.Bt2020
        else -> ColorSpace.Unknown
      }
    }

    val primaries = CMFormatDescriptionGetExtension(this, kCVImageBufferColorPrimariesKey)
    return when {
      primaries.matches(kCVImageBufferColorPrimaries_ITU_R_709_2) -> ColorSpace.Bt709
      primaries.matches(kCVImageBufferColorPrimaries_SMPTE_C) -> ColorSpace.Bt601
      primaries.matches(kCVImageBufferColorPrimaries_ITU_R_2020) -> ColorSpace.Bt2020
      else -> ColorSpace.Unknown
    }
  }

  private fun CMFormatDescriptionRef.hdrTransfer(): HdrTransfer? {
    val transfer = CMFormatDescriptionGetExtension(this, kCVImageBufferTransferFunctionKey)
    return when {
      transfer.matches(kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ) -> HdrTransfer.Pq
      transfer.matches(kCVImageBufferTransferFunction_ITU_R_2100_HLG) -> HdrTransfer.Hlg
      else -> null
    }
  }

  private fun COpaquePointer?.matches(constant: CFStringRef?): Boolean {
    if (this == null || constant == null) return false
    if (CFGetTypeID(this) != CFStringGetTypeID()) return false

    return CFStringCompare(reinterpret(), constant, 0uL) == kCFCompareEqualTo
  }

  private fun CMFormatDescriptionRef.pixelAspectRatio(): Float {
    val ratio = CMFormatDescriptionGetExtension(this, kCVImageBufferPixelAspectRatioKey) ?: return SQUARE
    if (CFGetTypeID(ratio) != CFDictionaryGetTypeID()) return SQUARE

    val dictionary: CFDictionaryRef = ratio.reinterpret()
    val horizontal = dictionary.intValue(kCVImageBufferPixelAspectRatioHorizontalSpacingKey) ?: return SQUARE
    val vertical =
      dictionary.intValue(kCVImageBufferPixelAspectRatioVerticalSpacingKey)?.takeIf { it != 0 } ?: return SQUARE

    return horizontal.toFloat() / vertical
  }

  private fun <T> AVAssetTrack.streamDescription(field: (AudioStreamBasicDescription) -> T): T? {
    val format = copyFormatDescription() ?: return null

    return try {
      CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointed?.let(field)
    } finally {
      CFRelease(format)
    }
  }

  private companion object {
    val UNKNOWN_FORMAT =
      TrackFormat(
        codec = trackCodecOf(""),
        bitDepth = null,
        colorSpace = ColorSpace.Unknown,
        hdrTransfer = null,
        pixelAspectRatio = SQUARE,
        hasAlpha = false,
      )

    const val SQUARE = 1f
    const val PRORES_4444 = 0x61703468u
    const val PRORES_4444_XQ = 0x61703478u
    const val PRORES_ALPHA_DEPTH = 32
    val MOVIE_SAMPLE_ENTRIES =
      listOf(
        kCMFormatDescriptionExtension_VerbatimISOSampleEntry,
        kCMFormatDescriptionExtension_VerbatimSampleDescription,
      )
    val FOUR_CC_SHIFTS = intArrayOf(24, 16, 8, 0)
    const val BYTE_MASK = 0xFFu

    const val DEFAULT_BIT_DEPTH = 8
    const val FULL_TURN = 360
    const val DEGREES_PER_RADIAN = 180.0 / kotlin.math.PI
    val QUARTER_TURNS = listOf(0, 90, 180, 270, 360)
  }
}
