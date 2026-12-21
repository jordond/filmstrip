package dev.jordond.filmstrip.edit

import dev.jordond.filmstrip.codec.Bitrate
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.still.StillSpec
import io.kotest.matchers.shouldBe
import kotlin.math.nextDown
import kotlin.math.nextUp
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class ScalarDomainTest {
  private val source = MediaSource.ofPath("/fixtures/clip.mp4")

  @Test
  fun `a clip's speed is held to the range when built`() {
    val inside = listOf(CLIP_SPEED_RANGE.start, 1.0, 1.7, CLIP_SPEED_RANGE.endInclusive)
    inside.map { Clip(source, speed = ClipSpeed.Constant(it)).speed } shouldBe inside.map { ClipSpeed.Constant(it) }

    val outside =
      listOf(
        CLIP_SPEED_RANGE.start.nextDown(),
        CLIP_SPEED_RANGE.endInclusive.nextUp(),
        0.0,
        -1.0,
        Double.NaN,
        Double.POSITIVE_INFINITY,
      )
    outside.forEach { speed ->
      assertFailsWith<IllegalArgumentException> { Clip(source, speed = ClipSpeed.Constant(speed)) }
    }
    assertFailsWith<IllegalArgumentException> { Clip(source).withSpeed(64.0) }
  }

  @Test
  fun `a clip's fades are zero or longer`() {
    Clip(source, fadeIn = Duration.ZERO, fadeOut = 2.seconds).fadeOut shouldBe 2.seconds

    assertFailsWith<IllegalArgumentException> { Clip(source, fadeIn = (-1).nanoseconds) }
    assertFailsWith<IllegalArgumentException> { Clip(source, fadeOut = (-1).seconds) }
  }

  @Test
  fun `a track starts at zero or later and its fades are zero or longer`() {
    Track(emptyList(), start = Duration.ZERO).start shouldBe Duration.ZERO
    Track(emptyList(), start = 3.seconds).start shouldBe 3.seconds

    assertFailsWith<IllegalArgumentException> { Track(emptyList(), start = (-1).nanoseconds) }
    assertFailsWith<IllegalArgumentException> { Track(emptyList()).withStart((-2).seconds) }
    assertFailsWith<IllegalArgumentException> { Track(emptyList(), fadeIn = (-1).seconds) }
    assertFailsWith<IllegalArgumentException> { Track(emptyList(), fadeOut = (-1).seconds) }
  }

  @Test
  fun `a gain is finite and zero or more wherever it is set`() {
    val usable = listOf(0f, 0.5f, 1f, 4f)
    usable.map { AudioLevel.Volume(it).gain } shouldBe usable
    usable.map { AudioSpec.Volume(it).gain } shouldBe usable
    usable.map { EnvelopePoint(Duration.ZERO, it).gain } shouldBe usable

    val unusable = listOf(-0.01f, -1f, Float.NaN, Float.POSITIVE_INFINITY)
    unusable.forEach { gain ->
      assertFailsWith<IllegalArgumentException> { AudioLevel.Volume(gain) }
      assertFailsWith<IllegalArgumentException> { AudioSpec.Volume(gain) }
      assertFailsWith<IllegalArgumentException> { EnvelopePoint(Duration.ZERO, gain) }
    }
  }

  @Test
  fun `an envelope point sits at zero or later`() {
    EnvelopePoint(250.milliseconds, 1f, EnvelopeAnchor.End).at shouldBe 250.milliseconds

    assertFailsWith<IllegalArgumentException> { EnvelopePoint((-1).nanoseconds, 1f) }
  }

  @Test
  fun `a solid is held for longer than zero`() {
    MediaSource.Solid(ArgbColor(0), 1.nanoseconds).duration shouldBe 1.nanoseconds
    MediaSource.Solid(ArgbColor(0), 2.seconds).duration shouldBe 2.seconds

    assertFailsWith<IllegalArgumentException> { MediaSource.Solid(ArgbColor(0), Duration.ZERO) }
    assertFailsWith<IllegalArgumentException> { MediaSource.Solid(ArgbColor(0), (-1).seconds) }
  }

  @Test
  fun `an output frame has positive sides`() {
    OutputFrame.Fixed(Size(1, 1)).size shouldBe Size(1, 1)
    OutputFrame.Aspect(AspectRatio(9, 16)).aspect shouldBe AspectRatio(9, 16)

    listOf(Size(0, 720), Size(1280, 0), Size(-2, 720)).forEach { size ->
      assertFailsWith<IllegalArgumentException> { OutputFrame.Fixed(size) }
    }
    listOf(AspectRatio(0, 1), AspectRatio(16, -9)).forEach { aspect ->
      assertFailsWith<IllegalArgumentException> { OutputFrame.Aspect(aspect) }
    }
  }

  @Test
  fun `an export spec has a positive height and rate and key frame interval`() {
    val spec = ExportSpec(heightPx = 1, frameRate = FrameRate.of(24), keyFrameInterval = 1.nanoseconds)
    spec.heightPx shouldBe 1
    spec.frameRate shouldBe FrameRate.of(24)
    ExportSpec().withHeightPx(null).heightPx shouldBe null

    listOf(0, -1).forEach { bad ->
      assertFailsWith<IllegalArgumentException> { ExportSpec(heightPx = bad) }
      assertFailsWith<IllegalArgumentException> { ExportSpec(frameRate = FrameRate.of(bad)) }
      assertFailsWith<IllegalArgumentException> { ExportSpec().withHeightPx(bad) }
    }
    assertFailsWith<IllegalArgumentException> { ExportSpec(keyFrameInterval = Duration.ZERO) }
    assertFailsWith<IllegalArgumentException> { ExportSpec(keyFrameInterval = (-1).seconds) }
  }

  @Test
  fun `an export spec's audio bitrate is positive`() {
    ExportSpec(audioBitrate = Bitrate(1)).audioBitrate shouldBe Bitrate(1)
    ExportSpec().withAudioBitrate(null).audioBitrate shouldBe null

    listOf(0L, -1L).forEach { bad ->
      assertFailsWith<IllegalArgumentException> { ExportSpec(audioBitrate = Bitrate(bad)) }
      assertFailsWith<IllegalArgumentException> { ExportSpec().withAudioBitrate(Bitrate(bad)) }
    }
  }

  @Test
  fun `a still spec's height is positive`() {
    StillSpec(heightPx = 1).heightPx shouldBe 1
    StillSpec(heightPx = 480).heightPx shouldBe 480

    assertFailsWith<IllegalArgumentException> { StillSpec(heightPx = 0) }
    assertFailsWith<IllegalArgumentException> { StillSpec().withHeightPx(-1) }
  }
}
