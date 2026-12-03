package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.ShortClipBackend
import dev.jordond.filmstrip.player.contract.ShortClipEverySlotContractTest
import dev.jordond.filmstrip.player.contract.ShortClipOffGridContractTest
import dev.jordond.filmstrip.player.contract.ShortClipSeamContractTest
import dev.jordond.filmstrip.player.contract.ShortClipSlotContractTest
import dev.jordond.filmstrip.player.contract.ShortClipTieContractTest
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import kotlin.test.fail

internal object JvmShortClips : ShortClipBackend, ClipParityBackend by JvmClipParity {
  override val readsEveryWindow: Boolean get() = true

  override suspend fun writtenFrameCount(composition: Composition): Long {
    val path = jvmExportedFile(composition)
    val process =
      ProcessBuilder(
        hostFfmpeg,
        "-hide_banner",
        "-loglevel",
        "error",
        "-nostdin",
        "-i",
        path,
        "-map",
        "0:v:0",
        "-c",
        "copy",
        "-f",
        "framecrc",
        "pipe:1",
      ).redirectErrorStream(true).start()
    val lines =
      process.inputStream
        .readAllBytes()
        .decodeToString()
        .lines()
    if (process.waitFor() != 0) fail("counting the frames of $path failed: $lines")
    return lines.count { it.isNotBlank() && !it.startsWith("#") }.toLong()
  }

  private val copies = mutableMapOf<FrameRate, MediaSource>()

  override suspend fun sourceAt(rate: FrameRate): MediaSource =
    copies.getOrPut(rate) {
      val moving = JvmClipParity.movingSourceAt(rate).shouldBeInstanceOf<MediaSource.Path>()
      MediaSource.ofPath(
        File(moving.path)
          .copyTo(
            File.createTempFile("filmstrip-jvm-copy", ".mp4").also {
              it.deleteOnExit()
            },
            overwrite = true,
          ).path,
      )
    }
}

class JvmShortClipSlotMediaTest : ShortClipSlotContractTest(JvmShortClips)

class JvmShortClipEverySlotMediaTest : ShortClipEverySlotContractTest(JvmShortClips)

class JvmShortClipTieMediaTest : ShortClipTieContractTest(JvmShortClips)

class JvmShortClipOffGridMediaTest : ShortClipOffGridContractTest(JvmShortClips)

class JvmShortClipSeamMediaTest : ShortClipSeamContractTest(JvmShortClips)
