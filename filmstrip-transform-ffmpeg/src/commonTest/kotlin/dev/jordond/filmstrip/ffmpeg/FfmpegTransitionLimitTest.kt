package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.ffmpeg.internal.ffmpegTransitionLimit
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import io.kotest.matchers.nulls.shouldBeNull
import kotlin.test.Test

class FfmpegTransitionLimitTest {
  private val moving =
    TransitionEdge.entries.flatMap { edge -> listOf(TransitionKind.Slide(edge), TransitionKind.Push(edge)) }
  private val wipes = TransitionEdge.entries.map { TransitionKind.Wipe(it) }

  private fun ask(
    kind: TransitionKind,
    shape: TransitionShape,
    drawsPicture: Boolean = true,
  ) = TransitionAsk(kind, shape, drawsPicture, overlapsSound = true, hdrTransfer = null)

  @Test
  fun `a slide and a push from every edge are not refused on any shape`() {
    moving.forEach { kind ->
      TransitionShape.entries.forEach { shape -> ffmpegTransitionLimit(ask(kind, shape)).shouldBeNull() }
    }
  }

  @Test
  fun `a slide and a push that draw no picture are not refused`() {
    moving.forEach { kind -> ffmpegTransitionLimit(ask(kind, TransitionShape.BetweenVideos, false)).shouldBeNull() }
  }

  @Test
  fun `a kept HDR slide and push are not refused`() {
    moving.forEach { kind ->
      TransitionShape.entries.forEach { shape ->
        ffmpegTransitionLimit(
          TransitionAsk(kind, shape, true, overlapsSound = true, hdrTransfer = HdrTransfer.Pq),
        ).shouldBeNull()
      }
    }
  }

  @Test
  fun `a wipe from every edge is not refused on any shape`() {
    wipes.forEach { kind ->
      TransitionShape.entries.forEach { shape -> ffmpegTransitionLimit(ask(kind, shape)).shouldBeNull() }
    }
  }

  @Test
  fun `a dissolve and a fade through are not refused`() {
    TransitionShape.entries.forEach { shape ->
      ffmpegTransitionLimit(ask(TransitionKind.Dissolve, shape)).shouldBeNull()
      ffmpegTransitionLimit(ask(TransitionKind.FadeThrough(), shape)).shouldBeNull()
    }
  }
}
