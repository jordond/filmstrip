package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.KeyedMutexes
import dev.jordond.filmstrip.media.MediaBytesFile
import dev.jordond.filmstrip.media.UNHELD_DERIVED_FILE_BYTES_KEPT
import dev.jordond.filmstrip.media.remux.MalformedRemux
import dev.jordond.filmstrip.media.remux.remuxToMp4
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * What a download of an http or https source for the Apple remux is held to.
 *
 * @property maxBytes The most bytes a download may hold, which is its own Content-Length when the server gives one.
 * @property idle How long the server may send nothing before the download is given up.
 * @property total How long the whole download may take, however steadily the server sends.
 */
@InternalFilmstripApi
public class RemoteLimits(
  public val maxBytes: Long,
  public val idle: Duration,
  public val total: Duration,
) {
  public companion object {
    /**
     * The limits a source is read under unless a caller names others.
     *
     * A download may hold 16 GiB, take 6 hours, and the server may send nothing for 30 seconds.
     */
    public val Standard: RemoteLimits = RemoteLimits(16L * 1024 * 1024 * 1024, 30.seconds, 6.hours)
  }
}

private sealed interface Seen {
  class Plain : Seen {
    private val since = TimeSource.Monotonic.markNow()

    fun isStale(): Boolean = since.elapsedNow() >= PLAIN_RECHECK
  }

  class Remuxed(
    val validator: String?,
  ) : Seen
}

private val PLAIN_RECHECK = 10.minutes

private enum class Sniffed { Remux, Plain, Unknown }

@OptIn(ExperimentalAtomicApi::class)
internal object RemoteRemux {
  private val locks = KeyedMutexes()
  private val seen = AtomicReference<Map<String, Seen>>(emptyMap())

  suspend fun urlFor(
    url: NSURL,
    described: String,
    leases: SourceLeases,
    root: String,
    isIos: Boolean,
    limits: RemoteLimits,
    revalidate: Boolean,
  ): NSURL {
    val key = "url:${url.absoluteString}"
    return locks.withLock(key) {
      when (val known = seen.load()[key]?.takeUnless { it is Seen.Plain && it.isStale() }) {
        is Seen.Plain -> {
          url
        }
        is Seen.Remuxed -> {
          val validator = if (revalidate) newerValidator(url, known.validator, limits) else known.validator
          NSURL.fileURLWithPath(remuxed(url, key, validator, described, leases, root, limits))
        }
        null -> {
          if (opensAsIs(url)) {
            remember(key, Seen.Plain())
            url
          } else {
            when (sniff(url, isIos, limits)) {
              Sniffed.Remux -> {
                NSURL.fileURLWithPath(remuxed(url, key, validatorOf(url, limits), described, leases, root, limits))
              }
              Sniffed.Plain -> {
                remember(key, Seen.Plain())
                url
              }
              Sniffed.Unknown -> {
                url
              }
            }
          }
        }
      }
    }
  }

  private fun remember(
    key: String,
    value: Seen,
  ) {
    while (true) {
      val before = seen.load()
      val kept = before.filterValues { !(it is Seen.Plain && it.isStale()) }
      if (seen.compareAndSet(before, kept + (key to value))) return
    }
  }

  private suspend fun opensAsIs(url: NSURL): Boolean =
    withContext(Dispatchers.IO) {
      val asset = AVURLAsset(uRL = url, options = null)
      asset.tracksWithMediaType(AVMediaTypeVideo).isNotEmpty() ||
        asset.tracksWithMediaType(AVMediaTypeAudio).isNotEmpty()
    }

  private suspend fun sniff(
    url: NSURL,
    isIos: Boolean,
    limits: RemoteLimits,
  ): Sniffed {
    val head = ByteArrayCollector(REMUX_SNIFF_BYTES)
    val reply =
      try {
        httpRequest(
          HttpRequest(
            url,
            firstBytes = REMUX_SNIFF_BYTES,
            idle = limits.idle,
            total = limits.total,
            limit = limits.maxBytes,
          ),
        ) {
          head.add(it)
        }
      } catch (_: HttpFailure) {
        return Sniffed.Unknown
      }
    return when {
      reply.status !in OK_STATUSES -> Sniffed.Unknown
      remuxedOnApple(head.bytes(), isIos) -> Sniffed.Remux
      else -> Sniffed.Plain
    }
  }

  private suspend fun validatorOf(
    url: NSURL,
    limits: RemoteLimits,
  ): String? {
    val reply =
      try {
        httpRequest(
          HttpRequest(url, method = "HEAD", idle = limits.idle, total = limits.total, limit = limits.maxBytes),
        )
      } catch (_: HttpFailure) {
        return null
      }
    return if (reply.status in OK_STATUSES) validatorOf(reply) else null
  }

  private suspend fun newerValidator(
    url: NSURL,
    known: String?,
    limits: RemoteLimits,
  ): String? = if (known == null) null else validatorOf(url, limits) ?: known

  private suspend fun remuxed(
    url: NSURL,
    key: String,
    validator: String?,
    described: String,
    leases: SourceLeases,
    root: String,
    limits: RemoteLimits,
  ): String =
    try {
      val lease =
        MediaBytesFile.leaseDerivedFileFromScratch(
          root,
          derivedKeyOf(key, validator),
          EXTENSION,
          key,
          UNHELD_DERIVED_FILE_BYTES_KEPT,
        ) { sink, scratch ->
          val directory = scratch.parent.toString()
          val request =
            HttpRequest(
              url,
              idle = limits.idle,
              total = limits.total,
              limit = limits.maxBytes,
              admit = { length -> spaceFailure(directory, length * 2, "download and remux") },
            )
          SystemFileSystem.sink(scratch).buffered().use { file ->
            val reply =
              httpRequest(request) {
                file.write(it)
                true
              }
            if (reply.status !in OK_STATUSES) throw HttpFailure("The server answered ${reply.status}.")
          }
          SystemFileSystem.metadataOrNull(scratch)?.size?.let { downloaded ->
            spaceFailure(directory, downloaded, "remux")?.let { throw it }
          }
          remuxToMp4({ SystemFileSystem.source(scratch).buffered() }, sink)
        }
      leases.hold(lease)
      remember(key, Seen.Remuxed(validator))
      lease.path
    } catch (failure: HttpFailure) {
      throw SourceRemuxFailure(described, failure.message)
    } catch (failure: InsufficientSpace) {
      throw SourceRemuxFailure(described, failure.message)
    } catch (failure: MalformedRemux) {
      throw SourceRemuxFailure(described, failure.reason)
    } catch (failure: IOException) {
      throw SourceRemuxFailure(described, unwritable(failure))
    }

  fun preparedUrl(
    url: NSURL,
    described: String,
    leases: SourceLeases,
    root: String,
  ): NSURL {
    val key = "url:${url.absoluteString}"
    return when (val known = seen.load()[key]) {
      null, is Seen.Plain -> {
        url
      }
      is Seen.Remuxed -> {
        val lease =
          MediaBytesFile.leaseExistingDerivedFile(root, derivedKeyOf(key, known.validator), EXTENSION)
            ?: throw SourceRemuxFailure(described, "The remuxed copy is gone, so the source has to be read again.")
        leases.hold(lease)
        NSURL.fileURLWithPath(lease.path)
      }
    }
  }

  private fun derivedKeyOf(
    key: String,
    validator: String?,
  ): String = if (validator == null) key else "$key#$validator"

  private fun validatorOf(reply: HttpReply): String? =
    reply.etag ?: reply.contentLength.takeIf { it >= 0 }?.let { "length:$it" }

  private const val EXTENSION = "mp4"
  private val OK_STATUSES = 200..299
}

internal class InsufficientSpace(
  override val message: String,
) : Exception(message)

@OptIn(ExperimentalForeignApi::class)
private fun spaceFailure(
  directory: String,
  needed: Long,
  doing: String,
): InsufficientSpace? {
  val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(directory, error = null)
  val free = (attributes?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: return null
  return if (free >= needed) {
    null
  } else {
    InsufficientSpace("The $doing needs $needed bytes of free space and the disk has $free.")
  }
}

private class ByteArrayCollector(
  private val size: Int,
) {
  private var held = ByteArray(0)

  fun add(bytes: ByteArray): Boolean {
    held += bytes.copyOf(minOf(bytes.size, size - held.size))
    return held.size < size
  }

  fun bytes(): ByteArray = held
}
