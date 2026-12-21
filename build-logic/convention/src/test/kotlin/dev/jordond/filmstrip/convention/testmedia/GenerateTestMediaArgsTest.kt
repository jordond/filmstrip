package dev.jordond.filmstrip.convention.testmedia

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.gradle.testfixtures.ProjectBuilder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith

class GenerateTestMediaArgsTest {
  private val task =
    ProjectBuilder
      .builder()
      .withProjectDir(Files.createTempDirectory("generate").toFile())
      .build()
      .tasks
      .register("generate", GenerateTestMediaTask::class.java)
      .get()

  private val sdr = spec("sdr")

  private val hdr = sdr.copy(name = "hdr", bitrateKbps = 6_000, transfer = FixtureTransfer.Pq)

  private val rotated = sdr.copy(name = "rotated", rotationDegrees = 90)

  @Test
  fun `every spec carries the noise seed preset and bitrate`() {
    listOf(sdr, hdr, rotated).forEach { spec ->
      val args = task.ffmpegArgs(spec, "out.mp4")

      args.single { it.contains("noise=") } shouldContain "all_seed=20260819"
      args.shouldContainRun("-preset", "medium", "-b:v", "${spec.bitrateKbps}k")
      args.last() shouldBe "out.mp4"
    }
  }

  @Test
  fun `only an mp4 spec moves its index to the front`() {
    val matroska = sdr.copy(name = "matroska", container = FixtureContainer.Matroska)

    task.ffmpegArgs(sdr, "out.mp4").shouldContainRun("-movflags", "+faststart")
    task.ffmpegArgs(matroska, "out.mkv").none { it == "-movflags" } shouldBe true
    matroska.fileName shouldBe "matroska.mkv"
  }

  @Test
  fun `a transport stream spec is written under its own extension with no mp4 flags`() {
    val stream = sdr.copy(name = "stream", container = FixtureContainer.MpegTs)

    task.ffmpegArgs(stream, "out.ts").none { it == "-movflags" } shouldBe true
    stream.fileName shouldBe "stream.ts"
  }

  @Test
  fun `a webm spec writes vp9 and opus with no x264 preset or mp4 flags`() {
    val webm =
      sdr.copy(
        name = "webm",
        container = FixtureContainer.WebM,
        pixelAspect = "2:1",
        videoCodec = FixtureVideoCodec.Vp9,
        audioTracks = listOf(AudioTrackSpec(codec = FixtureAudioCodec.Opus)),
      )
    val args = task.ffmpegArgs(webm, "out.webm")

    args.shouldContainRun("-c:v", "libvpx-vp9", "-pix_fmt", "yuv420p")
    args.shouldContainRun("-c:a:0", "libopus")
    args.none { it == "-preset" || it == "-movflags" || it == "libx264" || it == "aac" } shouldBe true
    args.single { it.contains("setsar=") } shouldContain "setsar=2/1"
    webm.fileName shouldBe "webm.webm"
  }

  @Test
  fun `an Aac only spec keeps the single global audio encoder`() {
    task.ffmpegArgs(sdr, "out.mp4").shouldContainRun("-c:a", "aac", "-b:a", "128k", "-ar", "48000")
  }

  @Test
  fun `a codec per track picks each encoder and gives a lossless one no bitrate`() {
    val tracks =
      listOf(
        AudioTrackSpec(codec = FixtureAudioCodec.Vorbis),
        AudioTrackSpec(toneHz = 660),
        AudioTrackSpec(toneHz = 990, codec = FixtureAudioCodec.Flac),
      )
    val args = task.ffmpegArgs(sdr.copy(name = "mixed", audioTracks = tracks), "out.mkv")

    args.shouldContainRun("-c:a:0", "libvorbis", "-b:a:0", "128k")
    args.shouldContainRun("-c:a:1", "aac", "-b:a:1", "128k")
    args.shouldContainRun("-c:a:2", "flac", "-ar")
    args.none { it == "-b:a:2" || it == "-c:a" } shouldBe true
  }

  @Test
  fun `a VP9 spec encodes with libvpx and no x264 or preset`() {
    val args = task.ffmpegArgs(sdr.copy(name = "vp9", videoCodec = FixtureVideoCodec.Vp9), "out.mp4")

    args.shouldContainRun("-c:v", "libvpx-vp9")
    args.shouldContainRun("-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709")
    args.none { it == "-preset" || it == "-x264-params" } shouldBe true
  }

  @Test
  fun `an HEVC spec tags hvc1 in an mp4 only`() {
    val hevc = sdr.copy(name = "hevc", videoCodec = FixtureVideoCodec.Hevc)

    task.ffmpegArgs(hevc, "out.mp4").shouldContainRun("-c:v", "libx265")
    task.ffmpegArgs(hevc, "out.mp4").contains("hvc1") shouldBe true
    task.ffmpegArgs(hevc.copy(container = FixtureContainer.Matroska), "out.mkv").contains("hvc1") shouldBe false
  }

  @Test
  fun `a WebM spec is written under its extension and refuses a codec WebM cannot hold`() {
    val webm = sdr.copy(name = "web", container = FixtureContainer.WebM, videoCodec = FixtureVideoCodec.Vp9)

    webm.fileName shouldBe "web.webm"
    assertFailsWith<IllegalArgumentException> { sdr.copy(name = "bad", container = FixtureContainer.WebM) }
  }

  @Test
  fun `a click spec carries silence with one click in place of the tone`() {
    val args = task.ffmpegArgs(sdr.copy(name = "click", clickSeconds = 0.25), "out.mp4")

    args.shouldContainRun("-i", "aevalsrc=exprs=if(eq(n\\,12000)\\,0.5\\,0):sample_rate=48000:duration=1.0")
    args.none { it.startsWith("sine=") } shouldBe true
  }

  @Test
  fun `a single audio track is left to ffmpeg's own stream selection`() {
    val args = task.ffmpegArgs(sdr, "out.mp4")

    args.none { it == "-map" || it.startsWith("-disposition") || it.startsWith("-metadata:s") } shouldBe true
    args.count { it.startsWith("sine=") } shouldBe 1
  }

  @Test
  fun `several audio tracks each get a tone a language and a default flag`() {
    val tracks =
      listOf(
        AudioTrackSpec(toneHz = 440, language = "eng"),
        AudioTrackSpec(toneHz = 660, language = "fra", isDefault = true),
        AudioTrackSpec(toneHz = 990),
      )
    val args = task.ffmpegArgs(sdr.copy(name = "several", audioTracks = tracks), "out.mp4")

    args.filter { it.startsWith("sine=") }.map { it.substringAfter("frequency=").substringBefore(":") } shouldBe
      listOf("440", "660", "990")
    args.shouldContainRun("-map", "0:v", "-map", "1:a", "-map", "2:a", "-map", "3:a")
    args.shouldContainRun("-metadata:s:a:0", "language=eng", "-disposition:a:0", "0")
    args.shouldContainRun("-metadata:s:a:1", "language=fra", "-disposition:a:1", "default")
    args.shouldContainRun("-disposition:a:2", "0")
    args.none { it == "-metadata:s:a:2" } shouldBe true
  }

  @Test
  fun `a spec with track ids writes one per stream with the video first`() {
    val args = task.ffmpegArgs(SharedFixtures.ThreeAudioGapped, "out.mp4")

    args.shouldContainRun(
      "-streamid",
      "0:1",
      "-streamid",
      "1:5",
      "-streamid",
      "2:9",
      "-streamid",
      "3:12",
      "-use_stream_ids_as_track_ids",
      "1",
    )
  }

  @Test
  fun `a spec with no track ids leaves the numbering to ffmpeg`() {
    val args = task.ffmpegArgs(SharedFixtures.ThreeAudio, "out.mp4")

    args.none { it == "-streamid" || it == "-use_stream_ids_as_track_ids" } shouldBe true
  }

  @Test
  fun `track ids are set on every track of an mp4 or on none`() {
    val gapped = SharedFixtures.ThreeAudioGapped

    assertFailsWith<IllegalArgumentException> { gapped.copy(videoTrackId = null) }
    assertFailsWith<IllegalArgumentException> { gapped.copy(container = FixtureContainer.Matroska) }
    assertFailsWith<IllegalArgumentException> { gapped.copy(videoTrackId = 5) }
  }

  @Test
  fun `every pass runs on one thread with bitexact output and no metadata`() {
    val passes =
      listOf(sdr, hdr, rotated).map { task.ffmpegArgs(it, "out.mp4") } +
        listOf(task.rotateArgs(rotated, "in", "out.mp4"))

    passes.forEach { args ->
      args.shouldContainRun("-cpuflags", "0")
      args.shouldContainRun("-filter_threads", "1")
      args.shouldContainRun("-threads", "1")
      args.shouldContainRun("-fflags", "+bitexact")
      args.shouldContainRun("-flags:v", "+bitexact")
      args.shouldContainRun("-flags:a", "+bitexact")
      args.shouldContainRun("-map_metadata", "-1")
      args.last() shouldBe "out.mp4"
    }
  }

  @Test
  fun `an sdr spec encodes eight bit avc on one thread with no assembly`() {
    val args = task.ffmpegArgs(sdr, "out.mp4")

    args.shouldContainRun("-c:v", "libx264", "-pix_fmt", "yuv420p")
    args.shouldContainRun("-x264-params", "threads=1:lookahead-threads=1:asm=0")
  }

  @Test
  fun `an hdr spec encodes ten bit hevc on one pool thread`() {
    val args = task.ffmpegArgs(hdr, "out.mp4")

    args.shouldContainRun("-c:v", "libx265", "-pix_fmt", "yuv420p10le")
    val x265 = args[args.indexOf("-x265-params") + 1].split(":")
    x265.shouldContainRun("pools=1", "frame-threads=1")
  }

  @Test
  fun `an hdr spec leaves the host details out of the x265 sei`() {
    FixtureTransfer.entries.forEach { transfer ->
      val args = task.ffmpegArgs(hdr.copy(transfer = transfer), "out.mp4")

      args[args.indexOf("-x265-params") + 1].split(":") shouldContain "info=0"
    }
  }

  @Test
  fun `an encoder probe writes one frame to stdout on the c paths`() {
    val args = encoderProbeArgs("libx265", "yuv420p10le", "hevc")

    args.shouldContainRun("-cpuflags", "0")
    args.shouldContainRun("-frames:v", "1", "-c:v", "libx265", "-pix_fmt", "yuv420p10le", "-f", "hevc", "-")
    args.last() shouldBe "-"
  }

  @Test
  fun `the rotate pass copies the streams under a display matrix`() {
    task
      .rotateArgs(
        rotated,
        "in.mp4",
        "out.mp4",
      ).shouldContainRun("-display_rotation", "90", "-i", "in.mp4", "-c", "copy")
  }

  @Test
  fun `an mpeg4 and an av1 spec take their own encoder and no x264 preset`() {
    val mpeg4 = task.ffmpegArgs(sdr.copy(videoCodec = FixtureVideoCodec.Mpeg4), "out.mkv")
    val av1 = task.ffmpegArgs(sdr.copy(videoCodec = FixtureVideoCodec.Av1), "out.mkv")

    mpeg4.shouldContainRun("-c:v", "mpeg4")
    av1.shouldContainRun("-c:v", "libsvtav1")
    mpeg4.contains("medium") shouldBe false
    av1.contains("-maxrate") shouldBe false
    mpeg4.contains("-maxrate") shouldBe true
    av1.contains("medium") shouldBe false
  }

  @Test
  fun `each audio codec names its encoder per track`() {
    val args = task.audioCodecArgs(SharedFixtures.AudioCodecsMatroska)

    args.shouldContainRun("-c:a:0", "pcm_s16le", "-c:a:1", "pcm_f32le", "-c:a:2", "libmp3lame")
    args.shouldContainRun("-c:a:3", "ac3", "-b:a:3", "128k", "-c:a:4", "eac3")
  }

  @Test
  fun `the rotate pass of a matroska spec writes no mp4 flags`() {
    val args = task.rotateArgs(SharedFixtures.RotatedMatroska, "in.mkv", "out.mkv")

    args.shouldContainRun("-display_rotation", "90", "-i", "in.mkv", "-c", "copy")
    args.contains("-movflags") shouldBe false
  }
}
