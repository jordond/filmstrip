package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo

internal fun fixture(name: String): String {
  val directory =
    withClue("$FIXTURES is unset") {
      (NSProcessInfo.processInfo.environment[FIXTURES] as? String).shouldNotBeNull()
    }
  val path = "$directory/$name"
  withClue("$FIXTURES is set but $path is missing") {
    NSFileManager.defaultManager.fileExistsAtPath(path).shouldBeTrue()
  }
  return path
}

internal fun hdrFixture(transfer: HdrTransfer): String = fixture(hdrFixtureName(transfer))

internal fun hdrFixtureName(transfer: HdrTransfer): String =
  when (transfer) {
    HdrTransfer.Pq -> HDR_FIXTURE
    HdrTransfer.Hlg -> HLG_FIXTURE
  }

internal const val HDR_FIXTURE = "apple_export_hdr.mp4"
internal const val HLG_FIXTURE = "apple_export_hdr_hlg.mp4"

private const val FIXTURES = "FILMSTRIP_FIXTURES"
