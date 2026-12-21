package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

abstract class GenerateTestMediaTask
  @Inject
  constructor(
    private val exec: ExecOperations,
  ) : DefaultTask() {
    @get:Input
    abstract val specs: ListProperty<FixtureSpec>

    @get:Input
    abstract val build: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:OutputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun generate() {
      val outputDir = outputDirectory.get().asFile
      outputDir.mkdirs()

      val rows = mutableListOf<String>()

      specs.get().forEach { spec ->
        val target = outputDir.resolve(spec.fileName)
        target.delete()
        rows += "${encode(spec, target)} ${TestMediaManifest.digestOf(target)}"
      }

      val text =
        buildString {
          appendLine("# filmstrip test fixtures")
          appendLine(TestMediaManifest.buildHeader(build.get()))
          appendLine("# name width height fps frames duration bitrateBps sampleRate channels bytes sha256")
          rows.forEach { appendLine(it) }
        }

      manifest
        .get()
        .asFile
        .also { it.parentFile.mkdirs() }
        .writeText(text)
      outputDir.resolve("fixtures.txt").writeText(text)
    }

    private fun encode(
      spec: FixtureSpec,
      target: File,
    ): String {
      exec.exec {
        commandLine(ffmpegArgs(spec, target.absolutePath))
      }
      if (spec.rotationDegrees != 0) rotate(spec, target)
      return verify(spec, target.absolutePath)
    }

    internal fun ffmpegArgs(
      spec: FixtureSpec,
      target: String,
    ): List<String> =
      buildList {
        addAll(FFMPEG)
        addAll(
          listOf(
            "-f",
            "lavfi",
            "-i",
            "testsrc=size=${spec.width}x${spec.height}:rate=${spec.rateText}:duration=${spec.durationSeconds}",
          ),
        )
        spec.audioTracks.forEach { track ->
          addAll(
            listOf(
              "-f",
              "lavfi",
              "-i",
              spec.clickSeconds?.let { clickSource(spec, it) }
                ?: "sine=frequency=${track.toneHz}:sample_rate=${spec.sampleRate}:duration=${spec.durationSeconds}",
            ),
          )
        }
        val filters =
          buildList {
            if (spec.hue != 0) add("hue=h=${spec.hue}")
            spec.pixelAspect?.let { add("setsar=${it.replace(':', '/')}") }
            add("noise=alls=14:allf=t+u:all_seed=20260819")
            spec.patch?.let { patch ->
              add(
                "drawbox=x=(iw-${patch.size})/2:y=(ih-${patch.size})/2:" +
                  "w=${patch.size}:h=${patch.size}:color=${patch.hex}:t=fill",
              )
            }
          }
        addAll(listOf("-filter:v", filters.joinToString(",")))
        addAll(spec.transfer?.let { hdrVideoArgs(it) } ?: videoArgs(spec))
        if (spec.videoCodec == FixtureVideoCodec.H264 || spec.videoCodec == FixtureVideoCodec.Hevc) {
          addAll(listOf("-preset", "medium"))
        }
        addAll(
          listOf(
            "-b:v",
            "${spec.bitrateKbps}k",
          ),
        )
        if (spec.videoCodec != FixtureVideoCodec.Av1) {
          addAll(
            listOf(
              "-maxrate",
              "${(spec.bitrateKbps * 3) / 2}k",
              "-bufsize",
              "${spec.bitrateKbps * 2}k",
            ),
          )
        }
        addAll(
          listOf(
            "-g",
            spec.keyFrameFrames.toString(),
            "-keyint_min",
            spec.keyFrameFrames.toString(),
          ),
        )
        addAll(audioCodecArgs(spec))
        addAll(
          listOf(
            "-ar",
            spec.sampleRate.toString(),
            "-ac",
            spec.channelCount.toString(),
            "-shortest",
          ),
        )
        if (spec.container == FixtureContainer.Mp4) addAll(listOf("-movflags", "+faststart"))
        addAll(audioTrackArgs(spec))
        addAll(trackIdArgs(spec))
        addAll(DETERMINISTIC_ARGS)
        add(target)
      }

    internal fun audioCodecArgs(spec: FixtureSpec): List<String> =
      if (spec.audioTracks.all { it.codec == FixtureAudioCodec.Aac }) {
        listOf("-c:a", "aac", "-b:a", "128k")
      } else {
        buildList {
          spec.audioTracks.forEachIndexed { index, track ->
            addAll(listOf("-c:a:$index", track.codec.encoder))
            if (track.codec.lossy) addAll(listOf("-b:a:$index", "128k"))
          }
        }
      }

    internal fun audioTrackArgs(spec: FixtureSpec): List<String> =
      buildList {
        if (spec.audioTracks.size == 1 && spec.audioTracks.single().language == null) return@buildList
        addAll(listOf("-map", "0:v"))
        spec.audioTracks.indices.forEach { addAll(listOf("-map", "${it + 1}:a")) }
        spec.audioTracks.forEachIndexed { index, track ->
          track.language?.let { addAll(listOf("-metadata:s:a:$index", "language=$it")) }
          addAll(listOf("-disposition:a:$index", if (track.isDefault) "default" else "0"))
        }
      }

    internal fun trackIdArgs(spec: FixtureSpec): List<String> =
      buildList {
        val ids = spec.trackIds ?: return@buildList
        ids.forEachIndexed { stream, id -> addAll(listOf("-streamid", "$stream:$id")) }
        addAll(listOf("-use_stream_ids_as_track_ids", "1"))
      }

    internal fun clickSource(
      spec: FixtureSpec,
      seconds: Double,
    ): String {
      val sample = Math.round(seconds * spec.sampleRate)
      return "aevalsrc=exprs=if(eq(n\\,$sample)\\,$CLICK_LEVEL\\,0):sample_rate=${spec.sampleRate}:" +
        "duration=${spec.durationSeconds}"
    }

    private fun videoArgs(spec: FixtureSpec): List<String> =
      when (spec.videoCodec) {
        FixtureVideoCodec.H264 -> {
          listOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-x264-params", "threads=1:lookahead-threads=1:asm=0")
        }
        FixtureVideoCodec.Hevc -> {
          listOf("-c:v", "libx265", "-pix_fmt", "yuv420p", "-x265-params", "pools=1:frame-threads=1:info=0") +
            if (spec.container == FixtureContainer.Mp4) listOf("-tag:v", "hvc1") else emptyList()
        }
        FixtureVideoCodec.Mpeg4 -> {
          listOf("-c:v", "mpeg4", "-pix_fmt", "yuv420p")
        }
        FixtureVideoCodec.Av1 -> {
          listOf("-c:v", "libsvtav1", "-pix_fmt", "yuv420p", "-preset", "8", "-svtav1-params", "lp=1")
        }
        FixtureVideoCodec.Vp9 -> {
          listOf(
            "-c:v",
            "libvpx-vp9",
            "-pix_fmt",
            "yuv420p",
            "-colorspace",
            "bt709",
            "-color_primaries",
            "bt709",
            "-color_trc",
            "bt709",
            "-deadline",
            "good",
            "-cpu-used",
            "4",
            "-row-mt",
            "0",
          )
        }
      }

    private fun rotate(
      spec: FixtureSpec,
      target: File,
    ) {
      val rotated = target.resolveSibling("${spec.name}-rotating.${spec.container.extension}")
      rotated.delete()
      exec.exec {
        commandLine(rotateArgs(spec, target.absolutePath, rotated.absolutePath))
      }
      if (!target.delete() || !rotated.renameTo(target)) {
        throw GradleException("could not replace ${spec.fileName} with its rotated copy")
      }
    }

    internal fun rotateArgs(
      spec: FixtureSpec,
      source: String,
      target: String,
    ): List<String> =
      FFMPEG +
        listOf(
          "-display_rotation",
          spec.rotationDegrees.toString(),
          "-i",
          source,
          "-c",
          "copy",
        ) +
        (if (spec.container == FixtureContainer.Mp4) listOf("-movflags", "+faststart") else emptyList()) +
        DETERMINISTIC_ARGS +
        target

    private fun hdrVideoArgs(transfer: FixtureTransfer): List<String> {
      val x265 =
        buildList {
          add("colorprim=bt2020")
          add("transfer=${transfer.tag}")
          add("colormatrix=bt2020nc")
          if (transfer == FixtureTransfer.Pq) add("hdr10=1")
          add("repeat-headers=1")
          add("pools=1")
          add("frame-threads=1")
          add("info=0")
        }

      return listOf(
        "-c:v",
        "libx265",
        "-pix_fmt",
        "yuv420p10le",
        "-color_primaries",
        "bt2020",
        "-color_trc",
        transfer.tag,
        "-colorspace",
        "bt2020nc",
        "-x265-params",
        x265.joinToString(":"),
        "-tag:v",
        "hvc1",
      )
    }

    private fun verify(
      spec: FixtureSpec,
      target: String,
    ): String {
      val probe =
        exec.capture(
          listOf(
            "ffprobe",
            "-v",
            "error",
            "-count_frames",
            "-show_entries",
            "stream=id,codec_type,width,height,avg_frame_rate,nb_read_frames,bit_rate,sample_rate,channels," +
              "pix_fmt,color_transfer,color_primaries,sample_aspect_ratio:stream_tags=language:stream_disposition=default",
            "-show_entries",
            "stream_side_data=rotation",
            "-show_entries",
            "format=duration,size",
            "-of",
            "default=noprint_wrappers=1",
            target,
          ),
        )

      val fields =
        probe
          .lineSequence()
          .mapNotNull { line -> line.split("=", limit = 2).takeIf { it.size == 2 } }
          .groupBy({ it[0].trim() }, { it[1].trim() })

      fun single(
        key: String,
        index: Int = 0,
      ): String = fields[key]?.getOrNull(index) ?: error("ffprobe reported no $key for ${spec.fileName}")

      val width = single("width").toInt()
      val height = single("height").toInt()
      val frameRate = single("avg_frame_rate").split("/").let { it[0].toDouble() / it[1].toDouble() }
      val sampleRate = single("sample_rate").toInt()
      val channels = single("channels").toInt()
      val duration = single("duration").toDouble()
      val bytes = single("size").toLong()
      val frames = single("nb_read_frames").toInt()
      val videoBitrate = fields["bit_rate"]?.firstOrNull()?.toLongOrNull() ?: 0L

      val drift =
        buildList {
          if (width != spec.width || height != spec.height) add("size ${width}x$height != ${spec.width}x${spec.height}")
          if (kotlin.math.abs(frameRate - spec.framesPerSecond) > 0.01) add("fps $frameRate != ${spec.rateText}")
          if (sampleRate != spec.sampleRate) add("sampleRate $sampleRate != ${spec.sampleRate}")
          if (channels != spec.channelCount) add("channels $channels != ${spec.channelCount}")
          if (kotlin.math.abs(duration - spec.durationSeconds) >
            0.25
          ) {
            add("duration $duration != ${spec.durationSeconds}")
          }
          val streams = fields["DISPOSITION:default"].orEmpty().size
          val audioCount = fields["codec_type"].orEmpty().takeLast(streams).count { it == "audio" }
          if (audioCount != spec.audioTracks.size) add("audio tracks $audioCount != ${spec.audioTracks.size}")
          if (spec.audioTracks.size > 1) {
            val languages = fields["TAG:language"].orEmpty().takeLast(spec.audioTracks.size)
            val defaults = fields["DISPOSITION:default"].orEmpty().takeLast(spec.audioTracks.size)
            val askedLanguages = spec.audioTracks.map { it.language ?: "und" }
            val askedDefaults = spec.audioTracks.map { if (it.isDefault) "1" else "0" }
            if (languages != askedLanguages) add("languages $languages != $askedLanguages")
            if (defaults != askedDefaults) add("defaults $defaults != $askedDefaults")
          }
          spec.trackIds?.let { asked ->
            val written = fields["id"].orEmpty().map { it.removePrefix("0x").toIntOrNull(radix = 16) }
            if (written != asked) add("track ids $written != $asked")
          }
          if (spec.rotationDegrees != 0) {
            val rotation = fields["rotation"]?.firstOrNull()?.toIntOrNull()
            if (rotation != spec.rotationDegrees) add("rotation $rotation != ${spec.rotationDegrees}")
          }
          spec.pixelAspect?.let { asked ->
            val written = single("sample_aspect_ratio")
            if (written != asked) add("sample_aspect_ratio $written != $asked")
          }
          spec.transfer?.let { asked ->
            val pixelFormat = single("pix_fmt")
            val transfer = single("color_transfer")
            val primaries = single("color_primaries")
            if (pixelFormat != "yuv420p10le") add("pix_fmt $pixelFormat is not ten bit")
            if (transfer != asked.tag) add("color_trc $transfer is not ${asked.tag}")
            if (primaries != "bt2020") add("color_primaries $primaries is not BT.2020")
          }
        }

      if (drift.isNotEmpty()) {
        throw GradleException("${spec.fileName} does not match its spec: ${drift.joinToString("; ")}")
      }

      return listOf(
        spec.name,
        width,
        height,
        frameRate.toInt(),
        frames,
        duration,
        videoBitrate,
        sampleRate,
        channels,
        bytes,
      ).joinToString(" ")
    }
  }

internal fun ExecOperations.capture(command: List<String>): String {
  val stdout = ByteArrayOutputStream()
  exec {
    commandLine(command)
    standardOutput = stdout
  }
  return stdout.toString(Charsets.UTF_8)
}

internal fun encoderProbeArgs(
  encoder: String,
  pixelFormat: String,
  format: String,
  executable: String = "ffmpeg",
): List<String> =
  listOf(executable) +
    FFMPEG.drop(1) +
    listOf(
      "-f",
      "lavfi",
      "-i",
      "color=black:size=64x64:rate=1",
      "-frames:v",
      "1",
      "-c:v",
      encoder,
      "-pix_fmt",
      pixelFormat,
      "-f",
      format,
      "-",
    )

private val FFMPEG =
  listOf("ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-nostdin", "-cpuflags", "0", "-filter_threads", "1")

internal val DETERMINISTIC_ARGS: List<String> =
  listOf(
    "-threads",
    "1",
    "-fflags",
    "+bitexact",
    "-flags:v",
    "+bitexact",
    "-flags:a",
    "+bitexact",
    "-map_metadata",
    "-1",
  )

private const val CLICK_LEVEL = 0.5
