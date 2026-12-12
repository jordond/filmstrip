package dev.jordond.filmstrip.diagnostics

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * Something a component learned while running that no return value carries.
 *
 * The ffmpeg version banner and the command line filmstrip spawned are both here: neither belongs
 * in a [dev.jordond.filmstrip.export.Verdict] or an [dev.jordond.filmstrip.export.ExportStatus],
 * and both are the first thing a bug report is asked for.
 *
 * Only filmstrip builds one. A test makes its own with `testDiagnosticEvent` from `filmstrip-testing`.
 *
 * @property source Which component emitted it, matching a [BackendInfo.name] where a backend did.
 * @property name A stable key for what the event is, one of the names on the companion such as
 *   [TOOLCHAIN] or [INVOCATION]. Switch on this rather than on anything in [detail].
 * @property detail The event's payload, keyed by the names on [Detail].
 */
@Poko
public class DiagnosticEvent
  @InternalFilmstripApi
  constructor(
    public val source: String,
    public val name: String,
    public val detail: Map<String, String>,
  ) {
    public companion object {
      public const val TOOLCHAIN: String = "toolchain"

      public const val INVOCATION: String = "invocation"

      public const val PREVIEW: String = "preview"

      public const val FAILURE: String = "failure"

      public const val RECOVERY: String = "recovery"
    }

    public object Detail {
      public const val COMMAND: String = "command"

      public const val FFMPEG: String = "ffmpeg"

      public const val FFPROBE: String = "ffprobe"

      public const val VERSION: String = "version"

      public const val BANNER: String = "banner"

      public const val FOUND: String = "found"

      public const val REASON: String = "reason"

      public const val STAGE: String = "stage"

      public const val ERROR: String = "error"

      public const val MESSAGE: String = "message"

      public const val SOURCES: String = "sources"

      public const val ERROR_CODE: String = "errorCode"

      public const val ERROR_NAME: String = "errorName"

      public const val ERROR_DOMAIN: String = "errorDomain"

      public const val CODEC_NAME: String = "codecName"

      public const val CODEC_ROLE: String = "codecRole"

      public const val CODEC_FORMAT: String = "codecFormat"

      public const val INPUT_MIME: String = "inputMime"

      public const val INPUT_CODECS: String = "inputCodecs"

      public const val INPUT_SIZE: String = "inputSize"

      public const val INPUT_FRAME_RATE: String = "inputFrameRate"

      public const val CAUSES: String = "causes"

      public const val ROOT_FRAMES: String = "rootFrames"
    }
  }

/**
 * Receives every [DiagnosticEvent] the components emit.
 *
 * Register one with `FilmstripBuilder.addDiagnosticListener`. Events arrive on whichever thread the
 * work is running on, so an implementation that touches shared state does its own synchronising.
 */
public fun interface DiagnosticListener {
  /**
   * Called once per event.
   */
  public fun onEvent(event: DiagnosticEvent)
}
