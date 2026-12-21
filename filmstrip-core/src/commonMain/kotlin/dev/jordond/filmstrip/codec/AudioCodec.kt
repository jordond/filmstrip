package dev.jordond.filmstrip.codec

import dev.jordond.filmstrip.edit.AudioSpec

/**
 * An audio codec filmstrip can produce, whether by encoding to it or by copying it across from a
 * source untouched.
 */
public enum class AudioCodec {
  /**
   * Let filmstrip choose.
   */
  Auto,

  /**
   * AAC.
   */
  Aac,

  /**
   * Apple Lossless.
   */
  Alac,

  /**
   * Opus. MP4 and WebM carry it, MOV does not.
   * It is the audio an export into WebM writes when none is asked for.
   */
  Opus,

  /**
   * MP3. MP4 and MOV carry it, WebM does not.
   * It is stereo at most, so a surround source is mixed down.
   */
  Mp3,

  /**
   * FLAC. MP4 carries it, MOV and WebM do not.
   * It is lossless and takes no bitrate.
   */
  Flac,

  /**
   * Vorbis. WebM carries it, MP4 and MOV do not.
   * An export that writes it writes WebM.
   */
  Vorbis,

  /**
   * Write no audio track. To keep a silent track instead, see [AudioSpec].
   */
  None,
}
