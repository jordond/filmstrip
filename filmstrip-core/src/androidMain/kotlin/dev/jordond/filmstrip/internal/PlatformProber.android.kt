package dev.jordond.filmstrip.internal

import android.content.res.AssetFileDescriptor
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.jordond.filmstrip.FilmstripContext
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.failureDetail
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.VideoTrackInfo
import dev.jordond.filmstrip.media.describe
import dev.jordond.filmstrip.media.displaySizeOf
import dev.jordond.filmstrip.media.hevcAlphaSets
import dev.jordond.filmstrip.media.movieDurationOf
import dev.jordond.filmstrip.media.probeSolid
import dev.jordond.filmstrip.media.trackCodecOf
import dev.jordond.filmstrip.media.trackHeadersOf
import dev.jordond.filmstrip.media.webmAlphaModeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.time.Duration.Companion.milliseconds

internal actual class PlatformProber actual constructor() {
  actual suspend fun read(source: MediaSource): SourceRead =
    when (val arm = source) {
      is MediaSource.Image -> {
        probeImage(arm).toSourceRead()
      }
      is MediaSource.Solid -> {
        probeSolid(arm).toSourceRead()
      }
      is MediaSource.Path -> {
        source.readContainer { setDataSource(arm.path) }
      }
      is MediaSource.Uri -> {
        val android = FilmstripContext.get()
        if (android == null) {
          SourceRead.Failed(
            FilmstripError.ContextMissing(FilmstripContext.MISSING_CONTEXT),
          )
        } else {
          source.readContainer { setDataSource(android, Uri.parse(arm.uri)) }
        }
      }
      is MediaSource.Bytes -> {
        when (val cached = arm.cached()) {
          is Cached.Failed -> SourceRead.Failed(cached.error)
          is Cached.Written -> read(MediaSource.Path(cached.file.path))
        }
      }
    }

  private suspend fun MediaSource.readContainer(open: MediaMetadataRetriever.() -> Unit): SourceRead =
    withContext(Dispatchers.IO) {
      val retriever = MediaMetadataRetriever()
      try {
        val headers = movieHeaders()
        headers.overrun?.let { missing -> return@withContext SourceRead.Failed(truncatedSource(describe(), missing)) }
        retriever.open()
        val tracks = tracks()
        val info = retriever.readInfo((tracks as? TrackRead.Read)?.tracks, headers)
        when {
          info.video == null && tracks is TrackRead.Read && headers.tracks.orEmpty().any { it.isVideo } -> {
            noVideoDecoder(info, null)
          }
          info.video == null && info.audioTracks.isEmpty() -> {
            val reason = (tracks as? TrackRead.Failed)?.reason
            SourceRead.Failed(unreadable(reason?.let { "$NO_READABLE_TRACK $it" } ?: NO_READABLE_TRACK))
          }
          info.video != null && (tracks as? TrackRead.Read)?.firstSample == FirstSample.NoDecoder -> {
            noVideoDecoder(info, info.video.codec.name)
          }
          info.video != null && (tracks as? TrackRead.Read)?.firstSample == FirstSample.Damaged -> {
            SourceRead.Failed(undecodableSource(describe()))
          }
          else -> {
            SourceRead.Read(info)
          }
        }
      } catch (error: IllegalArgumentException) {
        SourceRead.Failed(unreadable(error.failureDetail()))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: RuntimeException) {
        SourceRead.Failed(unreadable(error.failureDetail()))
      } finally {
        retriever.release()
      }
    }

  private fun MediaSource.tracks(): TrackRead {
    val extractor = MediaExtractor()
    return try {
      when (val arm = this) {
        is MediaSource.Path -> {
          extractor.setDataSource(arm.path)
        }
        is MediaSource.Uri -> {
          val context = FilmstripContext.get() ?: return TrackRead.Skipped
          extractor.setDataSource(context, Uri.parse(arm.uri), null)
        }
        is MediaSource.Bytes, is MediaSource.Image, is MediaSource.Solid -> {
          return TrackRead.Skipped
        }
      }
      val tracks = extractor.readTracks()
      val first =
        if (tracks.video != null && tracks.videoIndex != null) {
          extractor.firstSampleOf(tracks.videoIndex, tracks.video)
        } else {
          FirstSample.Decodes
        }
      TrackRead.Read(tracks, firstSample = first)
    } catch (unreadable: IOException) {
      TrackRead.Failed(unreadable.toString())
    } catch (unopened: RuntimeException) {
      TrackRead.Failed(unopened.failureDetail())
    } finally {
      extractor.release()
    }
  }

  private suspend fun MediaSource.movieHeaders(): MovieHeaders =
    headersOrNone {
      when (val arm = this) {
        is MediaSource.Path -> {
          FileInputStream(arm.path).channel.use { it.movieHeaders(start = 0, length = it.size()) }
        }
        is MediaSource.Uri -> {
          val android = FilmstripContext.get() ?: return MovieHeaders.None
          val asset =
            android.contentResolver.openAssetFileDescriptor(Uri.parse(arm.uri), "r") ?: return MovieHeaders.None
          ParcelFileDescriptor.AutoCloseInputStream(asset.parcelFileDescriptor).channel.use {
            val length = asset.declaredLength.takeIf { it != AssetFileDescriptor.UNKNOWN_LENGTH }
            it.movieHeaders(asset.startOffset, length ?: (it.size() - asset.startOffset))
          }
        }
        is MediaSource.Bytes, is MediaSource.Image, is MediaSource.Solid -> {
          MovieHeaders.None
        }
      }
    }

  private suspend fun FileChannel.movieHeaders(
    start: Long,
    length: Long,
  ): MovieHeaders =
    MovieHeaders(
      duration = movieDurationOf(length) { at, count -> readAt(start + at, count) },
      tracks = trackHeadersOf(length) { at, count -> readAt(start + at, count) },
      overrun = sampleTableOverrunOf(length) { at, count -> readAt(start + at, count) },
      alpha = webmAlphaModeOf(length) { at, count -> readAt(start + at, count) },
    )

  private fun FileChannel.readAt(
    start: Long,
    count: Int,
  ): ByteArray {
    val buffer = ByteBuffer.allocate(count)
    while (buffer.hasRemaining()) {
      if (read(buffer, start + buffer.position()) < 0) break
    }
    return buffer.array().copyOf(buffer.position())
  }

  private fun MediaExtractor.readTracks(): SourceTracks {
    var video: MediaFormat? = null
    var videoIndex: Int? = null
    val audio = mutableListOf<MediaFormat>()

    for (index in 0 until trackCount) {
      val format = getTrackFormat(index)
      when (format.string(MediaFormat.KEY_MIME)?.substringBefore('/')) {
        "video" -> {
          if (video == null) {
            video = format
            videoIndex = index
          }
        }
        "audio" -> {
          audio += format
        }
      }
    }

    return SourceTracks(video = video, videoIndex = videoIndex, audio = audio)
  }

  private fun MediaMetadataRetriever.readInfo(
    tracks: SourceTracks?,
    headers: MovieHeaders,
  ): MediaInfo {
    val video = tracks?.video
    val hasVideo = extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
    val hasAudio = extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
    val rotation = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0
    val coded =
      Size(
        width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: 0,
        height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: 0,
      )
    val pixelAspect =
      headers.tracks
        ?.firstOrNull { it.isVideo }
        ?.pixelAspect
        ?.ratio ?: video?.pixelAspectRatio() ?: SQUARE
    val signal = headers.tracks?.firstNotNullOfOrNull { it.signal }

    return MediaInfo(
      duration = headers.duration ?: (long(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0L).milliseconds,
      video =
        if (!hasVideo) {
          null
        } else {
          VideoTrackInfo(
            codedSize = coded,
            displaySize = displaySizeOf(coded, rotation, pixelAspect),
            rotationDegrees = rotation,
            pixelAspectRatio = pixelAspect,
            frameRate =
              headers.tracks?.firstOrNull { it.isVideo }?.frameRate
                ?: video?.int(MediaFormat.KEY_FRAME_RATE)?.let { frameRateOf(it.toDouble()) },
            codec = trackCodecOf(video?.string(MediaFormat.KEY_MIME).orEmpty()),
            bitDepth = video?.bitDepth(),
            colorSpace = video?.colorSpace() ?: signal?.colorSpace() ?: retrieverColorSpace(),
            hdrTransfer = video?.hdrTransfer() ?: signal?.hdrTransfer() ?: retrieverHdrTransfer(),
            bitrate =
              video?.int(MediaFormat.KEY_BIT_RATE)?.toLong()?.let(::Bitrate)
                ?: long(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.let(::Bitrate),
            hasAlpha = (headers.alpha ?: video?.layeredAlpha())?.let(::alphaDecoderOf) != null,
          )
        },
      audioTracks = if (hasAudio) audioTracksOf(tracks?.audio.orEmpty(), headers) else emptyList(),
      isExportable = true,
    )
  }

  private fun MediaFormat.layeredAlpha(): CodecKind? {
    if (!string(MediaFormat.KEY_MIME).equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) return null
    val sets = getByteBuffer(CODEC_SETS)?.bytes() ?: return null
    return CodecKind.Hevc.takeIf { hevcAlphaSets(sets) != null }
  }

  private fun CodestreamSignal.colorSpace(): ColorSpace? {
    val named =
      when (primaries) {
        PRIMARIES_BT709 -> ColorSpace.Bt709 to setOf(MATRIX_BT709)
        PRIMARIES_BT601_PAL -> ColorSpace.Bt601 to setOf(MATRIX_BT601_PAL, MATRIX_BT601_NTSC)
        PRIMARIES_BT601_NTSC -> ColorSpace.Bt601 to setOf(MATRIX_BT601_NTSC)
        PRIMARIES_BT2020 -> ColorSpace.Bt2020 to setOf(MATRIX_BT2020_NCL, MATRIX_BT2020_CL)
        else -> return null
      }
    val matrix = matrix
    val agrees = matrix == null || matrix == MATRIX_UNSPECIFIED || matrix in named.second
    return if (agrees) named.first else ColorSpace.Unknown
  }

  private fun CodestreamSignal.hdrTransfer(): HdrTransfer? =
    when (transfer) {
      TRANSFER_PQ -> HdrTransfer.Pq
      TRANSFER_HLG -> HdrTransfer.Hlg
      else -> null
    }

  private fun MediaMetadataRetriever.retrieverHdrTransfer(): HdrTransfer? =
    when (int(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)) {
      COLOR_TRANSFER_HLG -> HdrTransfer.Hlg
      COLOR_TRANSFER_ST2084 -> HdrTransfer.Pq
      else -> null
    }

  private sealed interface TrackRead {
    class Read(
      val tracks: SourceTracks,
      val firstSample: FirstSample,
    ) : TrackRead

    class Failed(
      val reason: String?,
    ) : TrackRead

    data object Skipped : TrackRead
  }

  private class SourceTracks(
    val video: MediaFormat?,
    val videoIndex: Int?,
    val audio: List<MediaFormat>,
  )

  private fun MediaFormat.bitDepth(): Int? {
    int(BITS_PER_SAMPLE)?.takeIf { it in PLAUSIBLE_DEPTHS }?.let { return it }
    val profile = int(MediaFormat.KEY_PROFILE) ?: return null

    return when (string(MediaFormat.KEY_MIME)) {
      MediaFormat.MIMETYPE_VIDEO_HEVC -> HEVC_DEPTHS[profile]
      MediaFormat.MIMETYPE_VIDEO_AV1 -> AV1_DEPTHS[profile]
      MediaFormat.MIMETYPE_VIDEO_VP9 -> VP9_DEPTHS[profile]
      MediaFormat.MIMETYPE_VIDEO_AVC -> if (profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10) 10 else 8
      else -> null
    }
  }

  private fun MediaFormat.colorSpace(): ColorSpace? =
    when (int(COLOR_STANDARD)) {
      COLOR_STANDARD_BT709 -> ColorSpace.Bt709
      COLOR_STANDARD_BT601_PAL, COLOR_STANDARD_BT601_NTSC -> ColorSpace.Bt601
      COLOR_STANDARD_BT2020 -> ColorSpace.Bt2020
      else -> null
    }

  private fun MediaFormat.hdrTransfer(): HdrTransfer? =
    when (int(COLOR_TRANSFER)) {
      COLOR_TRANSFER_HLG -> HdrTransfer.Hlg
      COLOR_TRANSFER_ST2084 -> HdrTransfer.Pq
      else -> null
    }

  private fun MediaFormat.pixelAspectRatio(): Float? = sampleAspectRatio() ?: displayPixelAspect()

  private fun MediaFormat.sampleAspectRatio(): Float? {
    val width = int(SAR_WIDTH) ?: return null
    val height = int(SAR_HEIGHT)?.takeIf { it != 0 } ?: return null
    return width.toFloat() / height
  }

  private fun MediaFormat.displayPixelAspect(): Float? =
    pixelAspectOfDisplay(
      width = int(MediaFormat.KEY_WIDTH) ?: return null,
      height = int(MediaFormat.KEY_HEIGHT) ?: return null,
      displayWidth = int(DISPLAY_WIDTH) ?: return null,
      displayHeight = int(DISPLAY_HEIGHT) ?: return null,
    )

  private fun MediaMetadataRetriever.retrieverColorSpace(): ColorSpace =
    when (int(MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD)) {
      COLOR_STANDARD_BT709 -> ColorSpace.Bt709
      COLOR_STANDARD_BT601_PAL, COLOR_STANDARD_BT601_NTSC -> ColorSpace.Bt601
      COLOR_STANDARD_BT2020 -> ColorSpace.Bt2020
      else -> ColorSpace.Unknown
    }

  private fun MediaFormat.int(key: String): Int? = if (containsKey(key)) getInteger(key) else null

  private fun MediaFormat.string(key: String): String? = if (containsKey(key)) getString(key) else null

  private fun MediaMetadataRetriever.int(key: Int): Int? = extractMetadata(key)?.toIntOrNull()

  private fun MediaMetadataRetriever.long(key: Int): Long? = extractMetadata(key)?.toLongOrNull()

  private fun MediaSource.unreadable(detail: String?): FilmstripError.SourceUnreadable =
    FilmstripError.SourceUnreadable(
      source = describe(),
      message = detail ?: "The source could not be opened.",
    )

  private companion object {
    const val COLOR_STANDARD = "color-standard"
    const val COLOR_TRANSFER = "color-transfer"
    const val COLOR_TRANSFER_HLG = 7
    const val COLOR_TRANSFER_ST2084 = 6
    const val COLOR_STANDARD_BT709 = 1
    const val COLOR_STANDARD_BT601_PAL = 2
    const val COLOR_STANDARD_BT601_NTSC = 4
    const val COLOR_STANDARD_BT2020 = 6

    const val PRIMARIES_BT709 = 1
    const val PRIMARIES_BT601_PAL = 5
    const val PRIMARIES_BT601_NTSC = 6
    const val PRIMARIES_BT2020 = 9
    const val MATRIX_BT709 = 1
    const val MATRIX_UNSPECIFIED = 2
    const val MATRIX_BT601_PAL = 5
    const val MATRIX_BT601_NTSC = 6
    const val MATRIX_BT2020_NCL = 9
    const val MATRIX_BT2020_CL = 10
    const val TRANSFER_PQ = 16
    const val TRANSFER_HLG = 18

    const val DISPLAY_WIDTH = "display-width"
    const val DISPLAY_HEIGHT = "display-height"
    const val SAR_WIDTH = "sar-width"
    const val SAR_HEIGHT = "sar-height"

    const val BITS_PER_SAMPLE = "bits-per-sample"

    const val SQUARE = 1f

    val PLAUSIBLE_DEPTHS = setOf(8, 10, 12)

    val HEVC_DEPTHS =
      mapOf(
        MediaCodecInfo.CodecProfileLevel.HEVCProfileMain to 8,
        MediaCodecInfo.CodecProfileLevel.HEVCProfileMainStill to 8,
        MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 to 10,
        MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 to 10,
        MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus to 10,
      )

    val AV1_DEPTHS =
      mapOf(
        MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8 to 8,
        MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 to 10,
        MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 to 10,
        MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus to 10,
      )

    val VP9_DEPTHS =
      mapOf(
        MediaCodecInfo.CodecProfileLevel.VP9Profile0 to 8,
        MediaCodecInfo.CodecProfileLevel.VP9Profile1 to 8,
        MediaCodecInfo.CodecProfileLevel.VP9Profile2 to 10,
        MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR to 10,
        MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus to 10,
        MediaCodecInfo.CodecProfileLevel.VP9Profile3 to 12,
        MediaCodecInfo.CodecProfileLevel.VP9Profile3HDR to 12,
        MediaCodecInfo.CodecProfileLevel.VP9Profile3HDR10Plus to 12,
      )
  }
}

internal inline fun headersOrNone(read: () -> MovieHeaders): MovieHeaders =
  try {
    read()
  } catch (unreadable: IOException) {
    MovieHeaders.None
  } catch (refused: SecurityException) {
    MovieHeaders.None
  }
