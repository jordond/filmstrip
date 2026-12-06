package dev.jordond.filmstrip.media3.internal.transition

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media.MediaProber
import dev.jordond.filmstrip.media3.internal.Media3Driver
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class TransitionLimitTest {
  private val driver =
    Media3Driver(prober = MediaProber { error("no probe") }, components = ComponentRegistry.Builder().build())

  private val kinds = listOf(TransitionKind.Dissolve, TransitionKind.FadeThrough())

  private val edged =
    TransitionEdge.entries.flatMap { edge ->
      listOf(TransitionKind.Wipe(edge), TransitionKind.Slide(edge), TransitionKind.Push(edge))
    }

  private fun ask(
    shape: TransitionShape,
    kind: TransitionKind = TransitionKind.Dissolve,
    drawsPicture: Boolean = true,
    overlapsSound: Boolean = false,
    hdr: Boolean = false,
  ) = TransitionAsk(kind, shape, drawsPicture, overlapsSound, hdr)

  @Test
  fun `two videos are refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.BetweenVideos)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a video beside a still is refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.WithStill)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a clip beside a solid that did not fold is refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.WithStill, kind = TransitionKind.FadeThrough())) shouldBe
      MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `the refusal stays when both sides sound`() {
    driver.transitionLimit(ask(TransitionShape.BetweenVideos, overlapsSound = true)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a fade through a colour is not refused`() {
    driver.transitionLimit(ask(TransitionShape.WithColour, kind = TransitionKind.FadeThrough())).shouldBeNull()
  }

  @Test
  fun `a transition on an audio track is not refused`() {
    TransitionShape.entries.forEach { shape ->
      driver.transitionLimit(ask(shape, drawsPicture = false, overlapsSound = true)).shouldBeNull()
    }
  }

  @Test
  fun `a last clips transition out beside the fill is not refused`() {
    kinds.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind)).shouldBeNull()
    }
  }

  @Test
  fun `a kept HDR grade over a colour is not refused`() {
    kinds.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind, hdr = true)).shouldBeNull()
    }
  }

  @Test
  fun `two videos on a kept HDR grade are refused for the one video input`() {
    driver.transitionLimit(ask(TransitionShape.BetweenVideos, hdr = true)) shouldBe MEDIA3_ONE_VIDEO_INPUT
    driver.transitionLimit(ask(TransitionShape.WithStill, hdr = true)) shouldBe MEDIA3_ONE_VIDEO_INPUT
  }

  @Test
  fun `a wipe a slide and a push beside a colour are not refused`() {
    edged.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind)).shouldBeNull()
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind, hdr = true)).shouldBeNull()
    }
  }

  @Test
  fun `a wipe a slide and a push beside a clip keep the one video input`() {
    edged.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.BetweenVideos, kind = kind)) shouldBe MEDIA3_ONE_VIDEO_INPUT
      driver.transitionLimit(ask(TransitionShape.WithStill, kind = kind)) shouldBe MEDIA3_ONE_VIDEO_INPUT
    }
  }

  @Test
  fun `a wipe a slide and a push that draw no picture are not refused`() {
    edged.forEach { kind ->
      driver.transitionLimit(ask(TransitionShape.WithColour, kind = kind, drawsPicture = false)).shouldBeNull()
    }
  }
}
