package dev.jordond.filmstrip.player.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import dev.jordond.filmstrip.media3.internal.failure.causeMessages
import dev.jordond.filmstrip.media3.internal.failure.wasReclaimed
import dev.jordond.filmstrip.player.PlaybackError

internal class Media3Interruptions(
  private val context: Context,
  onInterrupted: () -> Unit,
) {
  val receiver: BroadcastReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(
        context: Context?,
        intent: Intent?,
      ) {
        if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onInterrupted()
      }
    }

  init {
    val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
      context.registerReceiver(receiver, filter)
    }
  }

  fun dispose() {
    runCatching { context.unregisterReceiver(receiver) }
  }
}

internal fun isInterruption(reason: Int): Boolean =
  when (reason) {
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
    Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE,
    -> true
    else -> false
  }

internal fun reachedEndOfMedia(reason: Int): Boolean = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM

internal fun PlaybackException.toPlaybackError(): PlaybackError {
  val reason = causeMessages().joinToString(": ").ifEmpty { errorCodeName }
  val code = if (wasReclaimed()) PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED else errorCode
  return playbackErrorFor(code, reason)
}

internal fun playbackErrorFor(
  code: Int,
  reason: String,
): PlaybackError =
  when (code) {
    in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> {
      PlaybackError.SourceUnreadable(reason)
    }
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    -> {
      PlaybackError.UnsupportedFormat(reason)
    }
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    -> {
      PlaybackError.DecoderUnavailable(reason)
    }
    in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> {
      PlaybackError.SourceNotExportable(reason)
    }
    else -> {
      PlaybackError.Underlying(code, reason)
    }
  }
