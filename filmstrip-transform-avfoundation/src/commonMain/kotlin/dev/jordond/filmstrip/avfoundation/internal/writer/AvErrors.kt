package dev.jordond.filmstrip.avfoundation.internal.writer

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.CodecRole
import platform.AVFoundation.AVErrorContentIsNotAuthorized
import platform.AVFoundation.AVErrorContentIsProtected
import platform.AVFoundation.AVErrorDecodeFailed
import platform.AVFoundation.AVErrorDecoderNotFound
import platform.AVFoundation.AVErrorDecoderTemporarilyUnavailable
import platform.AVFoundation.AVErrorDiskFull
import platform.AVFoundation.AVErrorEncoderNotFound
import platform.AVFoundation.AVErrorEncoderTemporarilyUnavailable
import platform.AVFoundation.AVErrorFileFailedToParse
import platform.AVFoundation.AVErrorFileFormatNotRecognized
import platform.AVFoundation.AVErrorInvalidCompositionTrackSegmentDuration
import platform.AVFoundation.AVErrorInvalidCompositionTrackSegmentSourceDuration
import platform.AVFoundation.AVErrorInvalidCompositionTrackSegmentSourceStartTime
import platform.AVFoundation.AVErrorInvalidSourceMedia
import platform.AVFoundation.AVErrorInvalidVideoComposition
import platform.AVFoundation.AVErrorMaximumFileSizeReached
import platform.AVFoundation.AVErrorOperationNotSupportedForAsset
import platform.AVFoundation.AVErrorSessionHardwareCostOverage
import platform.AVFoundation.AVErrorUndecodableMediaData
import platform.AVFoundation.AVErrorUnsupportedOutputSettings
import platform.Foundation.NSError
import platform.Foundation.NSFileWriteNoPermissionError
import platform.Foundation.NSFileWriteOutOfSpaceError

internal enum class FailingSide(
  val codecRole: CodecRole,
) {
  Reader(CodecRole.Decoder),
  Writer(CodecRole.Encoder),
}

internal fun NSError.toFilmstripError(
  codec: VideoCodec,
  side: FailingSide,
  source: String,
  sink: String,
): FilmstripError {
  val detail = localizedDescription.ifBlank { "AVFoundation reported error $code in $domain." }

  return when (code) {
    AVErrorOperationNotSupportedForAsset,
    AVErrorContentIsProtected,
    AVErrorContentIsNotAuthorized,
    -> {
      FilmstripError.SourceNotExportable(detail)
    }
    AVErrorDecodeFailed,
    AVErrorDecoderNotFound,
    AVErrorUndecodableMediaData,
    AVErrorInvalidSourceMedia,
    AVErrorFileFormatNotRecognized,
    AVErrorFileFailedToParse,
    -> {
      FilmstripError.DecoderRejectedInput(source, detail)
    }
    AVErrorInvalidVideoComposition,
    AVErrorInvalidCompositionTrackSegmentDuration,
    AVErrorInvalidCompositionTrackSegmentSourceStartTime,
    AVErrorInvalidCompositionTrackSegmentSourceDuration,
    -> {
      FilmstripError.Underlying(code.toInt(), "$detail $SPANS_HINT")
    }
    AVErrorEncoderNotFound,
    AVErrorUnsupportedOutputSettings,
    -> {
      FilmstripError.NoEncoder(codec, detail)
    }
    AVErrorDecoderTemporarilyUnavailable,
    AVErrorEncoderTemporarilyUnavailable,
    AVErrorSessionHardwareCostOverage,
    -> {
      FilmstripError.InterruptedByBackgrounding(detail)
    }
    AVErrorDiskFull,
    AVErrorMaximumFileSizeReached,
    NSFileWriteOutOfSpaceError,
    -> {
      FilmstripError.InsufficientStorage(requiredBytes = null, message = detail)
    }
    NSFileWriteNoPermissionError -> {
      FilmstripError.SinkUnwritable(sink, detail)
    }
    else -> {
      when (side) {
        FailingSide.Reader -> FilmstripError.SourceUnreadable(source, detail)
        FailingSide.Writer -> FilmstripError.Underlying(code.toInt(), detail)
      }
    }
  }
}

private const val SPANS_HINT =
  "The video composition's instructions have to tile the whole timeline with no gap and no " +
    "overlap, and AVFoundation does not say which one is wrong."
