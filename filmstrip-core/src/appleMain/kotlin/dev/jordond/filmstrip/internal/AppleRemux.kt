package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.MediaBytesFile
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.UNHELD_DERIVED_FILE_BYTES_KEPT
import dev.jordond.filmstrip.media.isTransportStream
import dev.jordond.filmstrip.media.remux.MalformedRemux
import dev.jordond.filmstrip.media.remux.remuxToMp4
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

internal const val REMUX_SNIFF_BYTES = 4096
internal const val REMUXED_EXTENSION = "mp4"
private val EBML_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())

/**
 * Why a source AVFoundation can't open as it is could not be remuxed to an MP4 it can.
 *
 * @property source The source as an error message names it.
 * @property message What the remux found wrong with it.
 */
@InternalFilmstripApi
public class SourceRemuxFailure(
  public val source: String,
  override val message: String,
) : Exception(message)

internal fun remuxedOnApple(
  head: ByteArray,
  isIos: Boolean,
): Boolean =
  (head.size >= EBML_MAGIC.size && EBML_MAGIC.indices.all { head[it] == EBML_MAGIC[it] }) ||
    (isIos && isTransportStream(head))

internal fun headOf(path: String): ByteArray =
  try {
    SystemFileSystem.source(Path(path)).buffered().use { source ->
      val head = ByteArray(REMUX_SNIFF_BYTES)
      val read = source.readAtMostTo(head)
      if (read <= 0) ByteArray(0) else head.copyOf(read)
    }
  } catch (_: IOException) {
    ByteArray(0)
  }

internal suspend fun remuxedFileFor(
  root: String,
  key: String,
  family: String?,
  described: String,
  leases: SourceLeases,
  open: () -> Source,
): String =
  try {
    MediaBytesFile
      .leaseDerivedFile(
        root,
        key,
        REMUXED_EXTENSION,
        family,
        UNHELD_DERIVED_FILE_BYTES_KEPT,
      ) { sink -> remuxToMp4(open, sink) }
      .let { lease ->
        leases.hold(lease)
        lease.path
      }
  } catch (failure: MalformedRemux) {
    throw SourceRemuxFailure(described, failure.reason)
  } catch (failure: IOException) {
    throw SourceRemuxFailure(described, unwritable(failure))
  }

internal fun unwritable(failure: IOException): String =
  "The remuxed copy could not be written: ${failure.message ?: "the file system gave no reason"}."

internal fun bytesKeyOf(source: MediaSource.Bytes): String =
  "bytes:" +
    (source.memoizedDigest ?: MediaBytesFile.digestOf(source.unsafeBytes()).also { source.memoizedDigest = it })

internal fun bufferOf(bytes: ByteArray): Source = Buffer().also { it.write(bytes) }
