package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.GradleException
import java.io.File
import java.security.MessageDigest

data class TestMediaEntry(
  val fileName: String,
  val sha256: String,
  val bytes: Long,
) {
  val extension: String get() = fileName.substringAfterLast('.')
}

object TestMediaManifest {
  const val BUCKET: String = "filmstrip-media"

  const val HOST: String = "https://filmstrip-media.jordond.dev"

  const val FILE_NAME: String = "test-fixtures.txt"

  private const val PREFIX = "test-fixtures"

  private const val BUILD_HEADER = "# ffmpeg "

  private const val VERSION_PREFIX = "ffmpeg version "

  private const val COMMENT = '#'

  private const val FIELDS = 3

  private const val HEX_MASK = 0xFF

  private const val HEX_RADIX = 16

  private const val PAD = 2

  private val X264_SEI = Regex("""x264 - (core .+?) - H\.264""")

  private val X265_SEI = Regex("""x265 \(build \d+\) - (.+?) - H\.265""")

  fun keyFor(entry: TestMediaEntry): String = "$PREFIX/${entry.sha256}.${entry.extension}"

  fun urlFor(entry: TestMediaEntry): String = "$HOST/${keyFor(entry)}"

  fun read(file: File): List<TestMediaEntry> {
    if (!file.isFile) {
      throw GradleException(
        "no fixture manifest at ${file.absolutePath}. Roll the clips with the module's " +
          "generate task, then publish them.",
      )
    }

    return file
      .readLines()
      .map { it.substringBefore(COMMENT).trim() }
      .filter { it.isNotEmpty() }
      .map { line ->
        val fields = line.split(" ").filter { it.isNotEmpty() }
        if (fields.size != FIELDS) {
          throw GradleException("${file.name} has a row that is not `name sha256 bytes`: $line")
        }
        TestMediaEntry(fileName = fields[0], sha256 = fields[1], bytes = fields[2].toLong())
      }
  }

  fun buildOf(
    versionLine: String,
    x264Stream: String,
    x265Stream: String,
    architecture: String,
  ): String {
    val line = versionLine.trim()
    val ffmpeg = if (line.startsWith(VERSION_PREFIX)) line.removePrefix(VERSION_PREFIX).substringBefore(' ') else line
    val encoders = "libx264 ${encoderIn(x264Stream, X264_SEI)} libx265 ${encoderIn(x265Stream, X265_SEI)}"
    return "$ffmpeg $encoders arch $architecture"
  }

  private fun encoderIn(
    stream: String,
    sei: Regex,
  ): String =
    sei.find(stream)?.groupValues?.get(1)
      ?: throw GradleException("a probe encode wrote no SEI matching ${sei.pattern}, so its encoder has no identity")

  fun buildHeader(build: String): String = "$BUILD_HEADER$build"

  fun readBuild(file: File): String? {
    if (!file.isFile) return null
    return file
      .readLines()
      .firstOrNull { it.startsWith(BUILD_HEADER) }
      ?.removePrefix(BUILD_HEADER)
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
  }

  fun write(
    file: File,
    entries: List<TestMediaEntry>,
    build: String?,
  ) {
    val text =
      buildString {
        appendLine("$COMMENT filmstrip test fixtures, served from $HOST/$PREFIX")
        appendLine("$COMMENT Written by the module's publish task. Commit it with the clips it names.")
        build?.let { appendLine(buildHeader(it)) }
        appendLine("$COMMENT name sha256 bytes")
        entries.sortedBy { it.fileName }.forEach {
          appendLine("${it.fileName} ${it.sha256} ${it.bytes}")
        }
      }

    file.parentFile?.mkdirs()
    file.writeText(text)
  }

  fun digestOf(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
      val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
      while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        digest.update(buffer, 0, read)
      }
    }

    return digest.digest().joinToString("") { byte ->
      (byte.toInt() and HEX_MASK).toString(HEX_RADIX).padStart(PAD, '0')
    }
  }
}
