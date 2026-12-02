package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.internal.HdrPreviewReadback
import dev.jordond.filmstrip.test.encodesHdr
import kotlin.time.Duration

internal interface HdrParityBackend : ClipParityBackend {
  suspend fun hdrFixture(transfer: HdrTransfer): MediaSource

  fun hdrReadback(engine: PlayerEngine): HdrPreviewReadback

  suspend fun exportHdrCodes(
    composition: Composition,
    position: Duration,
    x: Double,
    y: Double,
  ): IntArray

  suspend fun encodesHdr(): Boolean = filmstrip.encodesHdr()

  val hdrCodeTolerance: Int get() = HDR_CODE_TOLERANCE
}

internal const val HDR_CODE_TOLERANCE = 4
