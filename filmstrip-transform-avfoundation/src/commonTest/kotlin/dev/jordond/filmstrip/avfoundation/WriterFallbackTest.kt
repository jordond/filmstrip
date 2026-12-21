package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.avfoundation.internal.writer.refusesFallbackEncode
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import kotlin.test.Test

class WriterFallbackTest {
  @Test
  fun `a graded copy the writer cannot describe is refused rather than re-encoded`() {
    refusesFallbackEncode(ExportPath.Copy, canCopy = false, transfer = HdrTransfer.Pq).shouldBeTrue()
    refusesFallbackEncode(ExportPath.Copy, canCopy = false, transfer = HdrTransfer.Hlg).shouldBeTrue()
  }

  @Test
  fun `an sdr copy the writer cannot describe falls back to an encode`() {
    refusesFallbackEncode(ExportPath.Copy, canCopy = false, transfer = null).shouldBeFalse()
  }

  @Test
  fun `a copy the writer can describe is never refused`() {
    refusesFallbackEncode(ExportPath.Copy, canCopy = true, transfer = HdrTransfer.Pq).shouldBeFalse()
  }

  @Test
  fun `a graded encode is not a fallback and is left alone`() {
    refusesFallbackEncode(ExportPath.Transcode, canCopy = false, transfer = HdrTransfer.Pq).shouldBeFalse()
  }
}
