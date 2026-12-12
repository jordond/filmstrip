package dev.jordond.filmstrip.media3.internal

import androidx.media3.transformer.ExportException
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.CodecRole
import dev.jordond.filmstrip.diagnostics.PlatformFailure
import dev.jordond.filmstrip.diagnostics.causeChainOf
import dev.jordond.filmstrip.diagnostics.rootFramesOf
import dev.jordond.filmstrip.media3.internal.failure.MEDIA3_BACKEND
import dev.jordond.filmstrip.media3.internal.failure.Media3LoweringFailure
import dev.jordond.filmstrip.media3.internal.failure.causeMessages
import dev.jordond.filmstrip.media3.internal.failure.wasReclaimed

internal fun ExportException.toFilmstripError(
  codec: VideoCodec,
  sources: String,
  sink: String,
): FilmstripError {
  val seen = java.util.IdentityHashMap<Throwable, Unit>()
  generateSequence<Throwable>(this) { it.cause }
    .takeWhile { seen.put(it, Unit) == null }
    .filterIsInstance<Media3LoweringFailure>()
    .firstOrNull()
    ?.let { return it.error }
  val detail = causeMessages().joinToString(": ").ifEmpty { "media3 reported error code $errorCode." }
  if (wasReclaimed()) return FilmstripError.InterruptedByBackgrounding(detail)

  return when (errorCode) {
    ExportException.ERROR_CODE_IO_FILE_NOT_FOUND,
    ExportException.ERROR_CODE_IO_NO_PERMISSION,
    ExportException.ERROR_CODE_IO_UNSPECIFIED,
    ExportException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    ExportException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    ExportException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    ExportException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    ExportException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    ExportException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
    -> FilmstripError.SourceUnreadable(sources, detail)
    ExportException.ERROR_CODE_DECODER_INIT_FAILED,
    ExportException.ERROR_CODE_DECODING_FAILED,
    ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    -> FilmstripError.DecoderRejectedInput(codecInfo?.configurationFormat ?: "unknown", detail)
    ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
    ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED,
    -> FilmstripError.NoEncoder(codec, detail)
    ExportException.ERROR_CODE_MUXING_FAILED,
    ExportException.ERROR_CODE_MUXING_APPEND,
    -> FilmstripError.SinkUnwritable(sink, detail)
    else -> FilmstripError.Underlying(errorCode, detail)
  }
}

internal fun ExportException.platformFailure(): PlatformFailure =
  PlatformFailure(
    backend = MEDIA3_BACKEND,
    code = errorCode,
    codeName = errorCodeName,
    codecName = codecInfo?.name,
    codecRole = codecInfo?.let { if (it.isDecoder) CodecRole.Decoder else CodecRole.Encoder },
    codecFormat = codecInfo?.configurationFormat,
    causes = causeChainOf(this),
    rootFrames = rootFramesOf(this),
  )
