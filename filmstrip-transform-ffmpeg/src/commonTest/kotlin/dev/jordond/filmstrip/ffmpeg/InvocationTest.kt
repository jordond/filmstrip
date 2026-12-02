package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.export.AudioFormat
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.VideoQuality
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoderNamed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegEncoders
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.encode.keyFrameIntervalOf
import dev.jordond.filmstrip.transform.internal.encode.resolveAudioBitrate
import dev.jordond.filmstrip.transform.internal.encode.resolveVideoBitrate
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What reaches the command line, for the parts the planner is meant to have settled already.
 */
class InvocationTest {
  // The name comes off the capability the planner picked, so a build where the device resolved a
  // hardware encoder runs that one rather than a default derived from the codec alone.
  @Test
  fun `runs the encoder the plan resolved rather than one derived from the codec`() {
    argumentsFor(VideoCodec.H264, "libx264").encoderName() shouldBe "libx264"
    argumentsFor(VideoCodec.Hevc, "hevc_videotoolbox").encoderName() shouldBe "hevc_videotoolbox"
  }

  // Every device this backend builds names an encoder for the codecs it reports, so a plan with a
  // video track and no name means a hand-built device. Falling through to libx264 would encode
  // H264 into a file the caller asked for something else in and never say so.
  @Test
  fun `a plan that names no encoder is refused rather than encoded as H264`() {
    assertFailsWith<IllegalStateException> { argumentsFor(VideoCodec.Vp9, null) }
  }

  // ffmpeg only ever names libx264, libx265, hevc_videotoolbox and the like for video, and aac or
  // alac for audio, so an audio codec reaching here that is neither means the plan resolved to
  // something this backend cannot encode. Falling through to aac would write the wrong codec into
  // the file without saying so.
  @Test
  fun `a plan with an unencodable audio codec is refused rather than encoded as aac`() {
    assertFailsWith<IllegalStateException> { audioArgumentsFor(AudioCodec.Vorbis) }
  }

  @Test
  fun `encodes opus with libopus`() {
    audioArgumentsFor(AudioCodec.Opus).after("-c:a") shouldBe "libopus"
  }

  // The sink is named .mp4 in every case, so only the plan can pick the muxer.
  @Test
  fun `names the muxer the plan resolved and moves the moov atom only where there is one`() {
    val mp4 = audioArgumentsFor(AudioCodec.Aac)
    mp4.after("-f") shouldBe "mp4"
    mp4.after("-movflags") shouldBe "+faststart"

    val mov = audioArgumentsFor(AudioCodec.Aac, container = Container.Mov)
    mov.after("-f") shouldBe "mov"
    mov.after("-movflags") shouldBe "+faststart"

    val webm = audioArgumentsFor(AudioCodec.Opus, container = Container.WebM)
    webm.after("-f") shouldBe "webm"
    webm.shouldNotContain("-movflags")
  }

  @Test
  fun `encodes audio at the plan's audio bitrate`() {
    val stereo = AudioFormat(sampleRate = 48_000, channelCount = 2)
    for (asked in listOf(Bitrate.kbps(96), Bitrate.kbps(256))) {
      val planned = resolveAudioBitrate(ExportSpec(audioBitrate = asked), AudioCodec.Aac, stereo, null)

      audioArgumentsFor(AudioCodec.Aac, planned).after("-b:a") shouldBe planned?.bitsPerSecond.toString()
    }
  }

  @Test
  fun `hands alac no audio bitrate`() {
    audioArgumentsFor(AudioCodec.Alac).shouldNotContain("-b:a")
  }

  // -preset belongs to x264 and x265. VideoToolbox warns that the AVOption went unused and encodes
  // anyway, which is a line of noise in every export's stderr for an option that does nothing.
  @Test
  fun `passes a preset only to the encoders that have one`() {
    argumentsFor(VideoCodec.H264, "libx264") shouldContain "-preset"
    argumentsFor(VideoCodec.Hevc, "hevc_videotoolbox").shouldNotContain("-preset")
  }

  @Test
  fun `tags HEVC as hvc1 whichever encoder writes it`() {
    argumentsFor(VideoCodec.Hevc, "libx265").after("-tag:v") shouldBe "hvc1"
    argumentsFor(VideoCodec.Hevc, "hevc_videotoolbox").after("-tag:v") shouldBe "hvc1"
    argumentsFor(VideoCodec.H264, "libx264").shouldNotContain("-tag:v")
  }

  // yuv420p is what every SDR export writes today, whichever encoder runs it, and a grade reaching
  // an encoder with no HDR profile of its own has nowhere else to fall back to.
  @Test
  fun `writes plain yuv420p when there is no grade to carry`() {
    argumentsFor(VideoCodec.Hevc, "hevc_videotoolbox").after("-pix_fmt") shouldBe "yuv420p"
    argumentsFor(VideoCodec.H264, "libx264", HdrTransfer.Pq).after("-pix_fmt") shouldBe "yuv420p"
  }

  // The pixel format and profile come off the encoder table this backend already keeps, so a test
  // pinning a copy of them here would drift silently the day that table changes.
  @Test
  fun `writes the encoder's own 10-bit pixel format and profile for an HDR encode`() {
    val encoder = checkNotNull(ffmpegEncoderNamed("libx265"))
    val arguments = argumentsFor(VideoCodec.Hevc, "libx265", HdrTransfer.Pq)

    arguments.after("-pix_fmt") shouldBe encoder.hdrPixelFormat
    arguments.after("-profile:v") shouldBe encoder.hdrProfile
  }

  @Test
  fun `tags PQ as smpte2084 and never HLG's tag`() {
    val arguments = argumentsFor(VideoCodec.Hevc, "libx265", HdrTransfer.Pq)

    arguments.after("-color_trc") shouldBe "smpte2084"
    arguments.shouldNotContain("arib-std-b67")
    arguments.after("-color_primaries") shouldBe "bt2020"
    arguments.after("-colorspace") shouldBe "bt2020nc"
  }

  @Test
  fun `tags HLG as arib-std-b67 rather than assuming PQ`() {
    val arguments = argumentsFor(VideoCodec.Hevc, "libx265", HdrTransfer.Hlg)

    arguments.after("-color_trc") shouldBe "arib-std-b67"
    arguments.shouldNotContain("smpte2084")
  }

  // An SDR export's tags come from its frames, which the graph's own last node sets, so only a kept
  // grade names its colour on the command line.
  @Test
  fun `names color tags only for a kept grade`() {
    argumentsFor(VideoCodec.H264, "libx264").shouldNotContain("-color_primaries")
    argumentsFor(VideoCodec.Hevc, "libx265", HdrTransfer.Pq).after("-color_primaries") shouldBe "bt2020"
  }

  // AudioSpec.AudioOnly lowers to a plan with no videoLabel, which is what audioArgumentsFor
  // already builds. This is the shape that reaches the command line: -vn instead of a video map,
  // and no -c:v at all since there is no encoder to name for a track that is not written.
  @Test
  fun `an audio-only plan writes -vn rather than mapping a video stream`() {
    val arguments = audioArgumentsFor(AudioCodec.Aac)

    arguments shouldContain "-vn"
    arguments.shouldNotContain("-c:v")
    arguments.after("-map") shouldBe "[a]"
  }

  // Every encoder, VP9 included, runs at the rate the plan settled on, with the peak and buffer scaled off it.
  @Test
  fun `rate controls every encoder from the plan's bitrate`() {
    val encoders =
      listOf(VideoCodec.H264 to "libx264", VideoCodec.H264 to "libopenh264", VideoCodec.Vp9 to "libvpx-vp9")
    for ((codec, encoder) in encoders) {
      val arguments = argumentsFor(codec, encoder)
      val bits = PLANNED_BITRATE.bitsPerSecond

      withClue(encoder) {
        arguments.after("-b:v") shouldBe bits.toString()
        arguments.after("-maxrate") shouldBe (bits * 3 / 2).toString()
        arguments.after("-bufsize") shouldBe (bits * 2).toString()
        arguments.shouldNotContain("-crf")
      }
    }
  }

  @Test
  fun `every encoder is held to the plan's key frame spacing`() {
    val spacing = keyFrameIntervalOf(ExportSpec(keyFrameInterval = 500.milliseconds), FrameRate.of(30))
    val encoders =
      listOf(
        VideoCodec.H264 to "libx264",
        VideoCodec.H264 to "h264_videotoolbox",
        VideoCodec.H264 to "libopenh264",
        VideoCodec.Hevc to "libx265",
        VideoCodec.Vp9 to "libvpx-vp9",
      )

    for ((codec, encoder) in encoders) {
      val arguments = argumentsFor(codec, encoder, keyFrameSpacing = spacing)

      withClue(encoder) {
        arguments.after("-g") shouldBe spacing.toString()
        arguments.after("-keyint_min") shouldBe spacing.toString()
      }
    }
  }

  @Test
  fun `x264 and x265 start no key frame of their own at a scene cut`() {
    val x264 = argumentsFor(VideoCodec.H264, "libx264", keyFrameSpacing = 15)
    val x265 = argumentsFor(VideoCodec.Hevc, "libx265", keyFrameSpacing = 15)
    val hardware = argumentsFor(VideoCodec.H264, "h264_videotoolbox", keyFrameSpacing = 15)

    x264.after("-sc_threshold") shouldBe "0"
    x265.after("-x265-params").split(":") shouldContain "scenecut=0"
    hardware.shouldNotContain("-sc_threshold")
  }

  // openh264 defaults to constrained baseline. It has no preset and no scene cut switch, and letting it skip frames
  // to hold the bitrate would drop frames the edit placed.
  @Test
  fun `openh264 encodes high profile 8-bit and is given nothing it does not take`() {
    val arguments = argumentsFor(VideoCodec.H264, "libopenh264", keyFrameSpacing = 15)

    arguments.encoderName() shouldBe "libopenh264"
    arguments.after("-profile:v") shouldBe "high"
    arguments.after("-pix_fmt") shouldBe "yuv420p"
    arguments.shouldNotContain("-preset")
    arguments.shouldNotContain("-sc_threshold")
    arguments.shouldNotContain("-allow_skip_frames")
  }

  @Test
  fun `openh264 is the last H264 encoder tried and has no HDR profile`() {
    val row = VideoCodec.H264.ffmpegEncoders()

    row.last().name shouldBe "libopenh264"
    row.last().hdrPixelFormat shouldBe null
    row.last().isHardwareAccelerated shouldBe false
  }

  @Test
  fun `only an encoder with a profile of its own is given one for an SDR encode`() {
    argumentsFor(VideoCodec.H264, "libx264").shouldNotContain("-profile:v")
    argumentsFor(VideoCodec.Hevc, "hevc_videotoolbox").shouldNotContain("-profile:v")
  }

  @Test
  fun `a plan with no key frame spacing leaves the encoder's own`() {
    val arguments = argumentsFor(VideoCodec.H264, "libx264")

    arguments.shouldNotContain("-g")
    arguments.shouldNotContain("-keyint_min")
    arguments.shouldNotContain("-sc_threshold")
  }

  @Test
  fun `a transcode with no bitrate is refused rather than left to the encoder's default`() {
    assertFailsWith<IllegalStateException> { argumentsFor(VideoCodec.H264, "libx264", bitrate = null) }
  }

  // The video map is optional because ffmpeg refuses one that matches no stream. The audio map names the one stream the
  // clip plays, so a source's other audio tracks stay out of the file.
  @Test
  fun `a copy maps the video and the chosen audio stream and copies them rather than naming an encoder`() {
    val arguments = copyArguments(audioTrack = 1)

    arguments.allAfter("-map") shouldBe listOf("0:v?", "0:a:1")
    arguments.after("-c") shouldBe "copy"
  }

  @Test
  fun `a copy of a source with no audio maps only the video`() {
    copyArguments(audioTrack = null).allAfter("-map") shouldBe listOf("0:v?")
  }

  @Test
  fun `a copy runs no filter graph`() {
    copyArguments().shouldNotContain("-filter_complex")
  }

  @Test
  fun `a copy names no codec of its own`() {
    val arguments = copyArguments()

    arguments.shouldNotContain("-c:v")
    arguments.shouldNotContain("-c:a")
  }

  // A node names its file by placeholder, because where the bytes land is not known until the
  // backend has a scratch directory. The path is escaped on the way in, since a directory is free
  // to carry a character the graph's own punctuation uses.
  @Test
  fun `swaps a sidecar's placeholder for the escaped path it was written to`() {
    val sidecar = Sidecar(CUBE.encodeToByteArray(), "cube")
    val arguments =
      Invocation(
        inputs = listOf(InputSpec(InputSource.OfPath("/fixtures/a.mp4"))),
        filterGraph = "[0:v]lut3d=file=${sidecar.placeholder}[v]",
        videoLabel = "v",
        audioLabel = null,
        output =
          OutputFormat(
            size = Size(1280, 720),
            videoCodec = VideoCodec.H264,
            audioCodec = AudioCodec.None,
            bitrate = PLANNED_BITRATE,
            frameRate = FrameRate.of(30),
            audioFormat = null,
            keyFrameSpacing = null,
            audioBitrate = null,
            container = Container.Mp4,
          ),
        videoEncoder = "libx264",
        duration = 2.seconds,
        sidecars = listOf(sidecar),
      ).arguments(TOOLCHAIN, FfmpegConfig(), listOf("/fixtures/a.mp4"), listOf(SIDECAR_PATH), "/out.mp4")

    arguments.after("-filter_complex") shouldBe "[0:v]lut3d=file=/scratch/grade\\\\:1/asset0.cube[v]"
  }

  // Ahead of -i, which is the seek the demuxer performs. After -i ffmpeg decodes its way to the
  // cut and throws the frames away, which is the whole cost a snapped trim exists to avoid.
  @Test
  fun `a windowed copy seeks and bounds ahead of the input rather than after it`() {
    val arguments = copyArguments(startSeconds = 4.5, durationSeconds = 2.75)

    arguments.after("-ss") shouldBe "4.500000"
    arguments.after("-t") shouldBe "2.750000"
    arguments.indexOf("-ss") shouldBeLessThan arguments.indexOf("-i")
    arguments.indexOf("-t") shouldBeLessThan arguments.indexOf("-i")
  }

  @Test
  fun `an untrimmed copy carries no window at all`() {
    copyArguments().shouldNotContain("-ss")
    copyArguments().shouldNotContain("-t")
  }

  @Test
  fun `a copy still reports progress and moves the moov atom to the front`() {
    val arguments = copyArguments()

    arguments.after("-progress") shouldBe "pipe:1"
    arguments.after("-movflags") shouldBe "+faststart"
  }

  private fun List<String>.encoderName(): String = after("-c:v")

  private fun List<String>.after(flag: String): String = this[indexOf(flag) + 1]

  private fun List<String>.allAfter(flag: String): List<String> =
    withIndex().filter { it.value == flag }.map { this[it.index + 1] }

  private fun copyArguments(
    startSeconds: Double? = null,
    durationSeconds: Double? = null,
    audioTrack: Int? = 0,
  ): List<String> =
    Invocation(
      inputs =
        listOf(
          InputSpec(
            source = InputSource.OfPath("/fixtures/a.mp4"),
            durationSeconds = durationSeconds,
            startSeconds = startSeconds,
          ),
        ),
      filterGraph = "",
      videoLabel = null,
      audioLabel = null,
      output =
        OutputFormat(
          size = Size(1280, 720),
          videoCodec = VideoCodec.H264,
          audioCodec = AudioCodec.Aac,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = null,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      videoEncoder = null,
      duration = 2.seconds,
      copy = true,
      copyAudioTrack = audioTrack,
    ).arguments(TOOLCHAIN, FfmpegConfig(), listOf("/fixtures/a.mp4"), emptyList(), "/out.mp4")

  private fun audioArgumentsFor(
    codec: AudioCodec,
    audioBitrate: Bitrate? = null,
    container: Container = Container.Mp4,
  ): List<String> =
    Invocation(
      inputs = listOf(InputSpec(InputSource.OfPath("/fixtures/a.mp4"))),
      filterGraph = "[0:a]anull[a]",
      videoLabel = null,
      audioLabel = "a",
      output =
        OutputFormat(
          size = Size(1280, 720),
          videoCodec = VideoCodec.Auto,
          audioCodec = codec,
          bitrate = null,
          frameRate = FrameRate.of(30),
          audioFormat = AudioFormat(sampleRate = 48_000, channelCount = 2),
          keyFrameSpacing = null,
          audioBitrate = audioBitrate,
          container = container,
        ),
      videoEncoder = null,
      duration = 2.seconds,
    ).arguments(TOOLCHAIN, FfmpegConfig(), listOf("/fixtures/a.mp4"), emptyList(), "/out.mp4")

  private fun argumentsFor(
    codec: VideoCodec,
    encoder: String?,
    hdrTransfer: HdrTransfer? = null,
    bitrate: Bitrate? = PLANNED_BITRATE,
    size: Size = Size(1280, 720),
    keyFrameSpacing: Int? = null,
  ): List<String> =
    Invocation(
      inputs = listOf(InputSpec(InputSource.OfPath("/fixtures/a.mp4"))),
      filterGraph = "[0:v]null[v]",
      videoLabel = "v",
      audioLabel = null,
      output =
        OutputFormat(
          size = size,
          videoCodec = codec,
          audioCodec = AudioCodec.None,
          bitrate = bitrate,
          frameRate = FrameRate.of(30),
          audioFormat = null,
          keyFrameSpacing = keyFrameSpacing,
          audioBitrate = null,
          container = Container.Mp4,
        ),
      videoEncoder = encoder,
      duration = 2.seconds,
      hdrTransfer = hdrTransfer,
    ).arguments(TOOLCHAIN, FfmpegConfig(), listOf("/fixtures/a.mp4"), emptyList(), "/out.mp4")

  private companion object {
    const val CUBE = "LUT_3D_SIZE 2"

    val PLANNED_BITRATE = resolveVideoBitrate(VideoQuality.High, VideoCodec.H264, Size(1280, 720), FrameRate.of(30))

    // A colon in the directory, because that is the character a filter graph reads as the end of an
    // argument.
    const val SIDECAR_PATH = "/scratch/grade:1/asset0.cube"

    val TOOLCHAIN =
      Toolchain(
        ffmpeg = "ffmpeg",
        ffprobe = "ffprobe",
        version = FfmpegVersion(banner = "ffmpeg version 9.0.1", major = 9, minor = 0),
        filters = emptySet(),
        encoders = setOf("libx264", "libx265"),
      )
  }
}
