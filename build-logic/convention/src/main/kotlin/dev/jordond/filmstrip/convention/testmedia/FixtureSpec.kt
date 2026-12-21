package dev.jordond.filmstrip.convention.testmedia

import java.io.Serializable

data class FixtureSpec(
  val name: String,
  val width: Int,
  val height: Int,
  val frameRate: Int,
  val durationSeconds: Double,
  val sampleRate: Int,
  val channelCount: Int,
  val bitrateKbps: Int,
  val audioTracks: List<AudioTrackSpec> = listOf(AudioTrackSpec()),
  val hue: Int = 0,
  val transfer: FixtureTransfer? = null,
  val rotationDegrees: Int = 0,
  val patch: FixturePatch? = null,
  val clickSeconds: Double? = null,
  val container: FixtureContainer = FixtureContainer.Mp4,
  val videoTrackId: Int? = null,
  val frameRateDenominator: Int = 1,
  val pixelAspect: String? = null,
  val videoCodec: FixtureVideoCodec = FixtureVideoCodec.H264,
) : Serializable {
  val fileName: String get() = "$name.${container.extension}"

  val rateText: String get() = if (frameRateDenominator == 1) "$frameRate" else "$frameRate/$frameRateDenominator"

  val framesPerSecond: Double get() = frameRate.toDouble() / frameRateDenominator

  val keyFrameFrames: Int get() = Math.ceil(framesPerSecond).toInt()

  val trackIds: List<Int>? get() = videoTrackId?.let { video -> listOf(video) + audioTracks.mapNotNull { it.trackId } }

  init {
    require(audioTracks.isNotEmpty()) { "$name has no audio track" }
    require(clickSeconds == null || audioTracks.size == 1) { "$name clicks on more than one audio track" }
    val ids = listOf(videoTrackId) + audioTracks.map { it.trackId }
    require(ids.all { it == null } || ids.none { it == null }) { "$name sets a track id on some tracks only" }
    require(videoTrackId == null || container == FixtureContainer.Mp4) { "$name sets track ids outside an MP4" }
    require(transfer == null || videoCodec == FixtureVideoCodec.H264) { "$name sets a transfer on a codec of its own" }
    require(
      container != FixtureContainer.WebM || videoCodec == FixtureVideoCodec.Vp9,
    ) { "$name puts non VP9 in a WebM" }
    require(ids.filterNotNull().let { set -> set.all { it > 0 } && set.distinct().size == set.size }) {
      "$name needs distinct track ids above zero"
    }
  }

  companion object {
    private const val serialVersionUID: Long = 1L
  }
}

data class AudioTrackSpec(
  val toneHz: Int = 440,
  val language: String? = null,
  val isDefault: Boolean = false,
  val trackId: Int? = null,
  val codec: FixtureAudioCodec = FixtureAudioCodec.Aac,
) : Serializable {
  companion object {
    private const val serialVersionUID: Long = 1L
  }
}

enum class FixtureContainer(
  val extension: String,
) {
  Mp4("mp4"),
  Matroska("mkv"),
  MpegTs("ts"),
  WebM("webm"),
}

enum class FixtureVideoCodec {
  H264,
  Hevc,
  Vp9,
  Mpeg4,
  Av1,
}

enum class FixtureAudioCodec(
  val encoder: String,
  val lossy: Boolean,
) {
  Aac("aac", lossy = true),
  Opus("libopus", lossy = true),
  Flac("flac", lossy = false),
  Vorbis("libvorbis", lossy = true),
  Mp3("libmp3lame", lossy = true),
  Ac3("ac3", lossy = true),
  Eac3("eac3", lossy = true),
  PcmS16("pcm_s16le", lossy = false),
  PcmF32("pcm_f32le", lossy = false),
}

enum class FixtureTransfer(
  val tag: String,
) {
  Pq("smpte2084"),
  Hlg("arib-std-b67"),
}

data class FixturePatch(
  val red: Int,
  val green: Int,
  val blue: Int,
  val size: Int = 160,
) : Serializable {
  val hex: String get() = "0x%02X%02X%02X".format(red, green, blue)

  companion object {
    private const val serialVersionUID: Long = 1L

    val Graded = FixturePatch(red = 240, green = 150, blue = 90)
  }
}
