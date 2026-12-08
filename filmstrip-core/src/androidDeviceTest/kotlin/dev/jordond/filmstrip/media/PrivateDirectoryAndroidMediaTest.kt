package dev.jordond.filmstrip.media

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.io.files.Path
import java.io.File
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test

class PrivateDirectoryAndroidMediaTest {
  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val root = File(context.cacheDir, "private-directory-device-test-${System.nanoTime()}")

  @AfterTest
  fun removeRoot() {
    root.deleteRecursively()
  }

  private fun modeOf(directory: File): Int = Os.stat(directory.path).st_mode and PERMISSION_BITS

  @Test
  fun everyMissingDirectoryOnTheWayIsMadeForTheOwnerOnly() {
    val directory = File(root, "first/second")

    ensurePrivateDirectory(Path(directory.path))

    modeOf(directory) shouldBe OsConstants.S_IRWXU
    modeOf(directory.parentFile!!) shouldBe OsConstants.S_IRWXU
  }

  @Test
  fun aSecondCallAcceptsTheDirectoryItMade() {
    val directory = File(root, "again")
    ensurePrivateDirectory(Path(directory.path))

    ensurePrivateDirectory(Path(directory.path))

    modeOf(directory) shouldBe OsConstants.S_IRWXU
  }

  @Test
  fun aDirectoryOthersCanReachIsRefused() {
    val directory = File(root, "loosened")
    ensurePrivateDirectory(Path(directory.path))
    Os.chmod(directory.path, LOOSENED_MODE)

    val failure = shouldThrow<IOException> { ensurePrivateDirectory(Path(directory.path)) }

    failure.message shouldContain "can be reached by other users"
  }

  @Test
  fun theMediaDirectoryOfAFileIsOwnerOnly() {
    val file = File(MediaBytesFile.fileFor(root.path, byteArrayOf(0x01, 0x02, 0x03), "mp4"))

    modeOf(file.parentFile!!) shouldBe OsConstants.S_IRWXU
    modeOf(file.parentFile!!.parentFile!!) shouldBe OsConstants.S_IRWXU
  }

  private companion object {
    const val PERMISSION_BITS = 511
    const val LOOSENED_MODE = 493
  }
}
