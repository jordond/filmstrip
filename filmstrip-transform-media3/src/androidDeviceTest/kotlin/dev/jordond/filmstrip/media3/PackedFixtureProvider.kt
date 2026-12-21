package dev.jordond.filmstrip.media3

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class PackedFixtureProvider : ContentProvider() {
  override fun onCreate(): Boolean = true

  override fun openAssetFile(
    uri: Uri,
    mode: String,
  ): AssetFileDescriptor {
    val name = requireNotNull(uri.lastPathSegment) { "No fixture named in $uri" }
    val fixture = fixtureBytes(name)
    val packed = File(requireNotNull(context).cacheDir, "packed-$name")
    if (!packed.exists()) {
      val partial = File.createTempFile("${packed.name}.", ".partial", packed.parentFile)
      try {
        partial.writeBytes(ByteArray(PADDING) + fixture)
        if (!partial.renameTo(packed)) throw IOException("could not move $partial over $packed")
      } finally {
        partial.delete()
      }
    }
    val descriptor = ParcelFileDescriptor.open(packed, ParcelFileDescriptor.MODE_READ_ONLY)
    return AssetFileDescriptor(descriptor, PADDING.toLong(), fixture.size.toLong())
  }

  override fun getType(uri: Uri): String = "video/mp4"

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    selectionArgs: Array<out String>?,
    sortOrder: String?,
  ): Cursor? = null

  override fun insert(
    uri: Uri,
    values: ContentValues?,
  ): Uri? = null

  override fun delete(
    uri: Uri,
    selection: String?,
    selectionArgs: Array<out String>?,
  ): Int = 0

  override fun update(
    uri: Uri,
    values: ContentValues?,
    selection: String?,
    selectionArgs: Array<out String>?,
  ): Int = 0

  private fun fixtureBytes(name: String): ByteArray =
    javaClass.classLoader
      ?.getResourceAsStream(name)
      ?.use { it.readBytes() }
      ?: throw FileNotFoundException("the fixture $name is not among the test APK's resources")

  companion object {
    private const val AUTHORITY = "dev.jordond.filmstrip.media3.test.packed"
    private const val PADDING = 4096

    fun uriOf(name: String): String = "content://$AUTHORITY/$name"
  }
}
