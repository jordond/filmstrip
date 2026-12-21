package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

abstract class DownloadTestMediaTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val manifest: RegularFileProperty

  @get:OutputDirectory
  abstract val outputDirectory: DirectoryProperty

  @get:Internal
  abstract val cacheDirectory: DirectoryProperty

  @get:Internal
  abstract val baseUrl: Property<String>

  @get:Internal
  abstract val retryBackoffMillis: Property<Long>

  init {
    retryBackoffMillis.convention(RETRY_BACKOFF_MILLIS)
  }

  @TaskAction
  fun download() {
    val entries = TestMediaManifest.read(manifest.get().asFile)
    val outputDir = outputDirectory.get().asFile
    val cacheDir = cacheDirectory.get().asFile
    Files.createDirectories(outputDir.toPath())
    Files.createDirectories(cacheDir.toPath())

    entries.forEach { entry ->
      val cached = cacheDir.resolve("${entry.sha256}.${entry.extension}")
      if (!cached.holds(entry)) {
        runCatching { fetch(entry, cached) }.onFailure { error ->
          if (!cached.holds(entry)) throw error
          logger.info("fetching ${entry.fileName} failed, using the copy another build cached", error)
        }
      }

      val target = outputDir.resolve(entry.fileName)
      if (target.holds(entry)) return@forEach
      target.replaceWith { partial -> Files.copy(cached.toPath(), partial) }
    }
  }

  private fun fetch(
    entry: TestMediaEntry,
    target: File,
  ) {
    val url = "${baseUrl.get()}/${TestMediaManifest.keyFor(entry)}"

    logger.lifecycle("fetching ${entry.fileName}")
    target.replaceWith { partial ->
      downloadWithRetry(entry.fileName, url, partial)

      val digest = TestMediaManifest.digestOf(partial.toFile())
      if (digest != entry.sha256) {
        throw GradleException(
          "${entry.fileName} at $url hashes to $digest, and ${TestMediaManifest.FILE_NAME} says " +
            "${entry.sha256}. Either the object was replaced or the manifest is stale.",
        )
      }
    }
  }

  private fun downloadWithRetry(
    fileName: String,
    url: String,
    partial: Path,
  ) {
    for (attempt in 1..FETCH_ATTEMPTS) {
      val failure =
        try {
          download(url, partial)
          return
        } catch (error: TransientFetchFailure) {
          error
        } catch (error: IOException) {
          error
        }

      if (attempt == FETCH_ATTEMPTS) {
        throw GradleException("could not fetch $fileName from $url after $FETCH_ATTEMPTS attempts", failure)
      }
      val backoff = retryBackoffMillis.get() shl (attempt - 1)
      logger.lifecycle(
        "fetching $fileName failed on attempt $attempt of $FETCH_ATTEMPTS (${failure.message}), retrying in ${backoff}ms",
      )
      Thread.sleep(backoff)
    }
  }

  private fun download(
    url: String,
    partial: Path,
  ) {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
    connection.readTimeout = READ_TIMEOUT_MILLIS
    try {
      val status = connection.responseCode
      when {
        status in 200..299 -> {
          connection.inputStream.use { stream -> Files.copy(stream, partial, StandardCopyOption.REPLACE_EXISTING) }
        }
        status >= 500 || status == 429 -> {
          throw TransientFetchFailure("HTTP $status")
        }
        else -> {
          throw GradleException("could not fetch $url, the server answered HTTP $status")
        }
      }
    } finally {
      connection.disconnect()
    }
  }

  private class TransientFetchFailure(
    message: String,
  ) : Exception(message)

  private companion object {
    const val FETCH_ATTEMPTS = 4
    const val RETRY_BACKOFF_MILLIS = 1_000L
    const val CONNECT_TIMEOUT_MILLIS = 15_000
    const val READ_TIMEOUT_MILLIS = 60_000
  }
}

private fun File.holds(entry: TestMediaEntry): Boolean = isFile && TestMediaManifest.digestOf(this) == entry.sha256

private fun File.replaceWith(write: (Path) -> Unit) {
  val partial = toPath().resolveSibling("$name.${UUID.randomUUID()}.part")
  try {
    write(partial)
    Files.move(partial, toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
  } finally {
    Files.deleteIfExists(partial)
  }
}
