package dev.jordond.filmstrip.player

import android.os.Build
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.contract.ClipParityBackend
import dev.jordond.filmstrip.player.contract.HdrParityBackend
import dev.jordond.filmstrip.player.contract.HdrSolidParityContractTest
import dev.jordond.filmstrip.player.internal.HdrPreviewReadback
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.player.internal.hdrReadbackLimit
import dev.jordond.filmstrip.test.tenBitFrameCodesAt
import java.io.File
import kotlin.time.Duration

internal class AndroidHdrSolidParityMediaTest : HdrSolidParityContractTest(AndroidHdrParity)

internal object AndroidHdrParity : HdrParityBackend, ClipParityBackend by AndroidClipParity {
  private val exports = mutableMapOf<Composition, File>()

  override suspend fun hdrFixture(transfer: HdrTransfer): MediaSource =
    androidFixture(
      when (transfer) {
        HdrTransfer.Pq -> "android_export_hdr.mp4"
        HdrTransfer.Hlg -> "android_export_hdr_hlg.mp4"
      },
    )

  override fun hdrReadback(engine: PlayerEngine): HdrPreviewReadback = (engine as Media3PlayerEngine).hdrReadback

  override suspend fun encodesHdr(): Boolean = hdrReadbackLimit(Build.VERSION.SDK_INT) == null && super.encodesHdr()

  override suspend fun exportHdrCodes(
    composition: Composition,
    position: Duration,
    x: Double,
    y: Double,
  ): IntArray {
    val file = exports.getOrPut(composition) { export(composition, HdrMode.KeepHdr) }
    return tenBitFrameCodesAt(file, position).codesAt(x.toFloat(), y.toFloat())
  }
}
