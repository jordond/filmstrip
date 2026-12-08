package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.createPrivateDirectory
import dev.jordond.filmstrip.ffmpeg.internal.process.createPrivateFile
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.io.files.Path
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test

class ScratchPrivateTest {
  private val root = Files.createTempDirectory("filmstrip-private-test")

  @AfterTest
  fun cleanUp() {
    root.toFile().deleteRecursively()
  }

  @Test
  fun `a directory is owner only`() {
    val directory = createPrivateDirectory(Path(root.toString()))

    PosixFilePermissions.toString(
      Files.getPosixFilePermissions(
        java.nio.file.Paths
          .get(directory.toString()),
      ),
    ) shouldBe
      "rwx------"
  }

  @Test
  fun `a file is owner only`() {
    val file = createPrivateFile(Path(root.toString()), "filmstrip-export-", "mp4")

    file.toString().endsWith(".mp4") shouldBe true
    PosixFilePermissions.toString(
      Files.getPosixFilePermissions(
        java.nio.file.Paths
          .get(file.toString()),
      ),
    ) shouldBe
      "rw-------"
  }

  @Test
  fun `every call makes a new directory beside a pre made one`() {
    val planted = Files.createDirectory(root.resolve("filmstrip-planted"))
    val link = Files.createSymbolicLink(root.resolve("filmstrip-link"), root.resolve("elsewhere"))

    val made = List(CALLS) { Scratch.create(Path(root.toString())) }.map { it.reserve("x") }

    made.toSet() shouldHaveSize CALLS
    made.forEach {
      it.startsWith(planted.toString()) shouldBe false
      it.startsWith(link.toString()) shouldBe false
      Files.isSymbolicLink(
        java.nio.file.Paths
          .get(it)
          .parent,
      ) shouldBe false
    }
    Files.exists(root.resolve("elsewhere")) shouldBe false
    planted.toFile().list()?.size shouldBe 0
    made.first() shouldNotBe made.last()
  }

  private companion object {
    const val CALLS = 5
  }
}
