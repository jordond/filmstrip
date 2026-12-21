package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.MediaBytesFile
import dev.jordond.filmstrip.media.MediaBytesFileFailure
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.describe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform

/**
 * Where bytes a caller handed over are written so AVFoundation can open them as a file.
 *
 * `AVURLAsset` names a URL and nothing else, so an in-memory source has to become a file before it can be probed or
 * lowered. This roots [MediaBytesFile] in the temporary directory.
 */
@InternalFilmstripApi
public object AppleScratch {
  /**
   * Why a buffer written under the name [extension] holds no track AVFoundation can read.
   *
   * It says what was tried and nothing more, because a corrupt file reads the same as a container the platform doesn't
   * open.
   */
  public fun unreadableUnder(extension: String): String =
    "AVFoundation found no track it can read in these bytes, written to a file named .$extension."

  /**
   * The URL of the file holding [source]'s bytes.
   *
   * @param root The directory the file lands under.
   * @throws MediaBytesFileFailure when the directory or the file could not be written.
   */
  public fun urlFor(
    source: MediaSource.Bytes,
    root: String = defaultRoot,
  ): NSURL = NSURL.fileURLWithPath(MediaBytesFile.fileFor(root, source))

  /**
   * The URL AVFoundation can open for [source], which is the source itself unless it is a container AVFoundation can't
   * read.
   *
   * A Matroska or WebM source, and a transport stream when [isIos], is remuxed to an MP4 once per process and the URL
   * names that file. An http or https source AVFoundation finds no track in is downloaded first. Every other source is
   * opened as it is, and an in-memory one is written to a file as [urlFor] does. A source that is a still or a solid
   * has no URL.
   *
   * @param leases Holds the claim on a remuxed file, which keeps it on disk until the consumer closes them.
   * @param root The directory the files land under.
   * @param isIos Whether the transport stream rule for iOS applies, which is the platform's own unless a test says so.
   * @param remote What a download of an http or https source is held to.
   * @param revalidate Whether a remuxed download is asked of the server again when the server says it has changed.
   * @return The URL, or null when a URI is not a URL or the source has none.
   * @throws SourceRemuxFailure when the remux refused the source or found it damaged.
   * @throws MediaBytesFileFailure when the directory or the file could not be written.
   */
  public suspend fun openableUrl(
    source: MediaSource,
    leases: SourceLeases,
    root: String = defaultRoot,
    isIos: Boolean = runsOnIos(),
    remote: RemoteLimits = RemoteLimits.Standard,
    revalidate: Boolean = false,
  ): NSURL? =
    withContext(Dispatchers.IO) {
      AppleDecoders.registerSupplemental()
      openable(source, leases, root, isIos, remote, revalidate)?.also { leases.opened(source, it) }
    }

  /**
   * The URL [openableUrl] settled on for [source], found by looking at what is on disk.
   *
   * A source [leases] already opened is the URL it was opened as, so a consumer reads the file it holds a claim on. For
   * any other source a remuxed one is the file an earlier [openableUrl] built, found with a stat and a read of the
   * file head, and a claim is added to [leases] for it. A source nobody holds a file for that needs a remux is refused
   * and a remote one nobody has opened is returned as it is. Nothing downloads, remuxes or waits, so a caller that
   * can't suspend uses it.
   *
   * @param leases Holds the claim on the remuxed file.
   * @param root The directory the files land under.
   * @param isIos Whether the transport stream rule for iOS applies, which is the platform's own unless a test says so.
   * @return The URL, or null when a URI is not a URL or the source has none.
   * @throws SourceRemuxFailure when the source needs a remux and its file is not there.
   * @throws MediaBytesFileFailure when an in-memory source could not be written.
   */
  public fun preparedUrl(
    source: MediaSource,
    leases: SourceLeases,
    root: String = defaultRoot,
    isIos: Boolean = runsOnIos(),
  ): NSURL? {
    leases.openedAs(source)?.let { return it }
    AppleDecoders.registerSupplemental()
    return when (source) {
      is MediaSource.Path -> {
        NSURL.fileURLWithPath(preparedPath(source.path, source.describe(), leases, root, isIos))
      }
      is MediaSource.Uri -> {
        val url = NSURL.URLWithString(source.uri)
        val path = url?.takeIf { it.isFileURL() }?.path
        when {
          url == null -> null
          path != null -> NSURL.fileURLWithPath(preparedPath(path, source.describe(), leases, root, isIos))
          url.scheme in REMOTE_SCHEMES -> RemoteRemux.preparedUrl(url, source.describe(), leases, root)
          else -> url
        }
      }
      is MediaSource.Bytes -> {
        val bytes = source.unsafeBytes()
        if (remuxedOnApple(bytes.copyOf(minOf(bytes.size, REMUX_SNIFF_BYTES)), isIos)) {
          NSURL.fileURLWithPath(existingRemux(leases, root, bytesKeyOf(source), source.describe()))
        } else {
          urlFor(source, root)
        }
      }
      is MediaSource.Image, is MediaSource.Solid -> {
        null
      }
    }
  }

  private fun preparedPath(
    path: String,
    described: String,
    leases: SourceLeases,
    root: String,
    isIos: Boolean,
  ): String = if (remuxedOnApple(headOf(path), isIos)) existingRemux(leases, root, fileKeyOf(path), described) else path

  private fun existingRemux(
    leases: SourceLeases,
    root: String,
    key: String,
    described: String,
  ): String {
    val lease =
      MediaBytesFile.leaseExistingDerivedFile(root, key, REMUXED_EXTENSION)
        ?: throw SourceRemuxFailure(described, "The source needs a remux and none was made for it.")
    leases.hold(lease)
    return lease.path
  }

  private suspend fun openable(
    source: MediaSource,
    leases: SourceLeases,
    root: String,
    isIos: Boolean,
    remote: RemoteLimits,
    revalidate: Boolean,
  ): NSURL? =
    when (source) {
      is MediaSource.Path -> {
        NSURL.fileURLWithPath(openablePath(source.path, source.describe(), leases, root, isIos))
      }
      is MediaSource.Uri -> {
        val url = NSURL.URLWithString(source.uri)
        val path = url?.takeIf { it.isFileURL() }?.path
        when {
          url == null -> {
            null
          }
          path != null -> {
            NSURL.fileURLWithPath(openablePath(path, source.describe(), leases, root, isIos))
          }
          url.scheme in REMOTE_SCHEMES -> {
            RemoteRemux.urlFor(
              url,
              source.describe(),
              leases,
              root,
              isIos,
              remote,
              revalidate,
            )
          }
          else -> {
            url
          }
        }
      }
      is MediaSource.Bytes -> {
        val bytes = source.unsafeBytes()
        if (remuxedOnApple(bytes.copyOf(minOf(bytes.size, REMUX_SNIFF_BYTES)), isIos)) {
          NSURL.fileURLWithPath(
            remuxedFileFor(root, bytesKeyOf(source), null, source.describe(), leases) { bufferOf(bytes) },
          )
        } else {
          urlFor(source, root)
        }
      }
      is MediaSource.Image, is MediaSource.Solid -> {
        null
      }
    }

  private suspend fun openablePath(
    path: String,
    described: String,
    leases: SourceLeases,
    root: String,
    isIos: Boolean,
  ): String =
    if (remuxedOnApple(headOf(path), isIos)) {
      remuxedFileFor(root, fileKeyOf(path), "file:$path", described, leases) {
        SystemFileSystem.source(Path(path)).buffered()
      }
    } else {
      path
    }

  @OptIn(ExperimentalForeignApi::class)
  private fun fileKeyOf(path: String): String {
    val attributes = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val size = attributes?.get(NSFileSize)
    val modified = (attributes?.get(NSFileModificationDate) as? NSDate)?.timeIntervalSince1970
    return "file:$path:$size:$modified"
  }

  /**
   * The directory a buffer lands under unless a caller names another, which is the temporary directory.
   */
  public val defaultRoot: String get() = NSTemporaryDirectory()
}

private val REMOTE_SCHEMES = setOf("http", "https")

@OptIn(ExperimentalNativeApi::class)
private fun runsOnIos(): Boolean = Platform.osFamily == OsFamily.IOS
