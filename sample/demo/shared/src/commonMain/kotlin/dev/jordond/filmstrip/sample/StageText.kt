package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.player.PlaybackError

internal fun SampleAppState.compositionFrameLabel(): String? {
  preview.previewOutput?.let { return "${it.width} x ${it.height}" }
  if (edit.frameMode == FrameMode.Fixed) return "${edit.frameSize.width} x ${edit.frameSize.height}"
  val height = edit.scaleHeight.takeIf { edit.scaleEnabled } ?: info?.video?.displaySize?.height ?: return null
  return "${(height * edit.outputAspect(sourceAspect)).toInt()} x $height"
}

internal fun PlaybackError.stageSentence(): String =
  when (this) {
    is PlaybackError.BackendMissing -> "This build has no preview backend. $SEE_DIAGNOSTICS"
    is PlaybackError.DecoderUnavailable -> "This device has no decoder free for this clip. $SEE_DIAGNOSTICS"
    is PlaybackError.SourceNotExportable -> "This clip can't be previewed or exported."
    is PlaybackError.SourceUnreadable -> "The preview can't read this clip. $SEE_DIAGNOSTICS"
    is PlaybackError.Underlying -> "The preview stopped on a platform error. $SEE_DIAGNOSTICS"
    is PlaybackError.UnsupportedFormat -> "This device can't play this clip's format. $SEE_DIAGNOSTICS"
    is PlaybackError.VersionMismatch -> "This build mixes filmstrip versions. $SEE_DIAGNOSTICS"
    else -> "The preview stopped. $SEE_DIAGNOSTICS"
  }

private const val SEE_DIAGNOSTICS = "Diagnostics has the details."
