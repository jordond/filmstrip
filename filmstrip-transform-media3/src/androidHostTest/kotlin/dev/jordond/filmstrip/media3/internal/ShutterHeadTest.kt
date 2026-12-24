package dev.jordond.filmstrip.media3.internal

import android.net.Uri
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media3.internal.preview.HELD_WITHOUT_REFERENCE
import dev.jordond.filmstrip.media3.internal.preview.MEDIA3_DROPS_IN_A_ROW
import dev.jordond.filmstrip.media3.internal.preview.Media3Preview
import dev.jordond.filmstrip.media3.internal.preview.toMedia3Preview
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.transform.internal.FootageAlpha
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.shutterReference
import dev.jordond.filmstrip.transform.internal.shutterScale
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ShutterHeadTest {
  @BeforeTest
  fun stubAndroid() {
    mockkStatic(Uri::class)
    every { Uri.fromFile(any()) } returns mockk(relaxed = true)
    every { Uri.parse(any()) } returns mockk(relaxed = true)
  }

  @AfterTest
  fun releaseAndroid() {
    unmockkAll()
  }

  @Test
  fun `a clip with a shutter is blurred ahead of everything else it draws`() {
    val clip = resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER)

    val effects = previewOf(clip).spans.single().effects

    effects.indexOfFirst { it is ShutterHead } shouldBe 0
  }

  @Test
  fun `a clip with no shutter stays sharp`() {
    val preview = previewOf(resolvedClip(30, 1.seconds))

    preview.spans
      .single()
      .effects
      .filterIsInstance<ShutterHead>()
      .shouldBeEmpty()
    preview.shutterReferencesOf(slot(10)).shouldBeEmpty()
  }

  @Test
  fun `a clip whose frames could not be read stays sharp`() {
    val clip = resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER)

    clip.shutterHead(shown = null, startsAt = Duration.ZERO, toleranceUs = 1).shouldBeNull()
  }

  @Test
  fun `a seek draws the frame the motion is measured from first`() {
    val preview = previewOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER))

    preview.shutterReferencesOf(slot(10)) shouldContainExactly listOf(slot(9))
    preview.shutterReferencesOf(slot(0)).shouldBeEmpty()
  }

  @Test
  fun `a seek to a held slot draws the source frame before the held one`() {
    val preview = previewOf(resolvedClip(15, 1.seconds, shutter = FULL_SHUTTER), sourceRate = 15)

    preview.shutterReferencesOf(slot(10)) shouldContainExactly listOf(slot(8))
    preview.shutterReferencesOf(slot(11)) shouldContainExactly listOf(slot(8))
  }

  @Test
  fun `a seek draws nothing first when the graph kept the frame`() {
    val preview = previewOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER))
    val head =
      preview.spans
        .single()
        .effects
        .firstNotNullOf { it as? ShutterHead }

    head.kept = setOf(9)

    preview.shutterReferencesOf(slot(10)).shouldBeEmpty()
    preview.shutterReferencesOf(slot(11)) shouldContainExactly listOf(slot(10))
  }

  @Test
  fun `a single input seek of slowed footage draws only the frame before it first`() {
    val single = previewOf(Media3Route.Single)
    val several = previewOf(Media3Route.TwoInput)

    single.spans.single().shutterReferenceOf(slot(10)) shouldBe slot(8)
    single.shutterReferencesOf(slot(10)) shouldContainExactly listOf(slot(9))
    several.shutterReferencesOf(slot(10)) shouldContainExactly listOf(slot(8))
    single.hideFrames(slot(9), slot(10)) {} shouldBe false
  }

  @Test
  fun `a single input seek of sped up footage seeks on to its slot once the frame before it is kept`() {
    val single = previewOf(Media3Route.Single, speed = 1.75, rate = 30)
    val reference = single.shutterReferencesOf(slot(5)).single()
    var reseeks = 0

    single.hideFrames(reference, slot(5)) { reseeks++ } shouldBe true
    reseeks shouldBe 0
    single.hidden.kept()
    single.hidden.kept()

    reseeks shouldBe 1
  }

  @Test
  fun `a single input seek draws nothing first when the graph kept the frame before it`() {
    val single = previewOf(Media3Route.Single)
    val several = previewOf(Media3Route.TwoInput)

    listOf(single, several).forEach { it.head().kept = setOf(9, 10) }

    single.shutterReferencesOf(slot(10)).shouldBeEmpty()
    several.shutterReferencesOf(slot(10)) shouldContainExactly listOf(slot(8))
  }

  @Test
  fun `slowed footage is measured from the exact frame when it was kept and one frame back when it was not`() {
    val single = previewOf(Media3Route.Single).head().frames
    val several = previewOf(Media3Route.TwoInput).head().frames

    single.keptReferenceOf(10, setOf(8, 9)) shouldBe 8
    single.keptReferenceOf(10, setOf(9)) shouldBe 9
    single.keptReferenceOf(10, setOf(7)).shouldBeNull()
    several.keptReferenceOf(10, setOf(9)).shouldBeNull()
  }

  @Test
  fun `a frame after a dropped one is measured from the last frame drawn within the reach of a shutter`() {
    val frames = previewOf(Media3Route.Single, speed = 1.0, rate = 30).head().frames

    frames.drawnReferenceOf(10, setOf(8, 9)) shouldBe 9
    frames.drawnReferenceOf(10, setOf(7, 8)) shouldBe 8
    frames.drawnReferenceOf(10, setOf(7)) shouldBe 7
    frames.drawnReferenceOf(10, setOf(6)).shouldBeNull()
  }

  @Test
  fun `a frame is measured across every frame media3 drops in a row`() {
    listOf(24, 30, 15).forEach { rate ->
      val frames = framesOf(resolvedClip(rate, 1.seconds, shutter = FULL_SHUTTER), sourceRate = rate)
      val before = 10 - MEDIA3_DROPS_IN_A_ROW - 1

      withClue("a source of $rate frames a second") {
        frames.drawnReferenceOf(10, setOf(before)) shouldBe before
        frames.waitsForNext(10, setOf(before), heldInARow = 0) shouldBe false
        frames.drawnReferenceOf(10, setOf(before - 1)).shouldBeNull()
        frames.waitsForNext(10, setOf(before - 1), heldInARow = 0) shouldBe true
      }
    }
  }

  @Test
  fun `slowed footage is measured as far back as a shutter reaches`() {
    val frames = framesOf(resolvedClip(60, 1.seconds, speed = 0.5, shutter = FULL_SHUTTER), sourceRate = 60)
    val furthest = frames.times.indexOfFirst { frames.times[10] - it <= SHUTTER_REACH }

    furthest shouldBeLessThan 10 - MEDIA3_DROPS_IN_A_ROW - 1
    frames.drawnReferenceOf(10, setOf(furthest)) shouldBe furthest
    frames.drawnReferenceOf(10, setOf(furthest - 1)).shouldBeNull()
  }

  @Test
  fun `a frame waits for the next one once every frame within the reach of a shutter was dropped`() {
    val frames = framesOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER))
    val reach = outputSlotOf(SHUTTER_REACH, RATE).toInt()

    frames.waitsForNext(10, setOf(10 - reach), heldInARow = 0) shouldBe false
    frames.waitsForNext(10, setOf(10 - reach - 1), heldInARow = 0) shouldBe true
    frames.waitsForNext(10, setOf(2), heldInARow = 0) shouldBe true
  }

  @Test
  fun `the first frame of a clip and its last never wait`() {
    val frames = framesOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER))
    val last = frames.times.lastIndex

    frames.waitsForNext(0, emptySet(), heldInARow = 0) shouldBe false
    frames.waitsForNext(last - 1, emptySet(), heldInARow = 0) shouldBe true
    frames.waitsForNext(last, emptySet(), heldInARow = 0) shouldBe false
  }

  @Test
  fun `no more frames in a row wait than a player may hold`() {
    val frames = framesOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER))

    frames.waitsForNext(10, emptySet(), HELD_WITHOUT_REFERENCE - 1) shouldBe true
    frames.waitsForNext(10, emptySet(), HELD_WITHOUT_REFERENCE) shouldBe false
  }

  @Test
  fun `slowed footage waits only while its next frame is within the reach of a shutter`() {
    val turning = outputSlotTime(1, RATE) / SHUTTER_REACH

    fun waitsAt(speed: Double): Boolean =
      framesOf(resolvedClip(30, 1.seconds, speed = speed, shutter = FULL_SHUTTER))
        .waitsForNext(10, emptySet(), heldInARow = 0)

    waitsAt(0.5) shouldBe true
    waitsAt(turning * 1.2) shouldBe true
    waitsAt(turning * 0.7) shouldBe false
    waitsAt(1.0 / 32) shouldBe false
  }

  @Test
  fun `only the route of several inputs lets a frame wait`() {
    previewOf(Media3Route.Single).head().waiting.shouldBeNull()
    previewOf(Media3Route.TwoInput).head().waiting.shouldNotBeNull()
  }

  @Test
  fun `a frame that waits covers every slot up to the next one`() {
    val frames = framesOf(resolvedClip(15, 1.seconds, at = 2.seconds, shutter = FULL_SHUTTER), 15, 2.seconds)
    val range = frames.writtenRangeUs(5)

    ((2.seconds + slot(9)).inWholeMicroseconds in range) shouldBe false
    ((2.seconds + slot(10)).inWholeMicroseconds in range) shouldBe true
    ((2.seconds + slot(11)).inWholeMicroseconds in range) shouldBe true
    ((2.seconds + slot(12)).inWholeMicroseconds in range) shouldBe false
  }

  @Test
  fun `slowed footage opens sharp`() {
    val single = previewOf(Media3Route.Single)

    single
      .head()
      .frames
      .keptReferenceOf(1, setOf(0))
      .shouldBeNull()
    single.shutterReferencesOf(slot(1)).shouldBeEmpty()
    single.shutterReferencesOf(slot(2)) shouldContainExactly listOf(slot(1))
  }

  @Test
  fun `a blur measured one frame back is as long as one measured from the exact frame`() {
    val frames = previewOf(Media3Route.Single).head().frames

    fun streak(reference: Int) =
      shutterScale(FULL_SHUTTER, frames.times[10], frames.times[reference]) * (10 - reference)

    streak(9) shouldBe (streak(8) plusOrMinus 0.01)
  }

  @Test
  fun `every slot of a second clip is measured from the slot before it`() {
    val clips =
      listOf(
        resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER),
        resolvedClip(30, 1.seconds, at = 1.seconds, source = "next.mp4", shutter = FULL_SHUTTER),
      )
    val preview =
      resolvedTrack(clips, RATE).toMedia3Preview(readsOf(clips, samplesAt(30, 4)), Media3Route.Single)

    preview.shutterReferencesOf(slot(30)).shouldBeEmpty()
    (31 until 60).forEach { index ->
      preview.shutterReferencesOf(slot(index)).map { outputSlotOf(it, RATE) } shouldContainExactly
        listOf(index - 1L)
    }
  }

  @Test
  fun `media3 measures motion from the frames it hands on alone`() {
    val clip = resolvedClip(60, 1.seconds, shutter = FULL_SHUTTER)
    val frames = framesOf(clip, sourceRate = 60)
    val source = List(60) { outputSlotTime(it.toLong(), FrameRate.of(60)) }

    val reference = frames.referenceOf(10).shouldNotBeNull()
    val shared = shutterReference(source, 20, Duration.ZERO).shouldNotBeNull()

    reference shouldBe 9
    frames.times[reference] shouldBeEarlierThan source[shared]
  }

  @Test
  fun `a frame is found by the time the graph stamps it with`() {
    val frames = framesOf(resolvedClip(30, 1.seconds, at = 2.seconds, shutter = FULL_SHUTTER), startsAt = 2.seconds)
    val ninth = (2.seconds + slot(9)).inWholeMicroseconds

    frames.indexAt(ninth) shouldBe 9
    frames.indexAt(ninth - 1) shouldBe 9
    frames.indexAt(ninth + 1) shouldBe 9
    frames.indexAt(ninth - frames.toleranceUs - 1).shouldBeNull()
  }

  @Test
  fun `a reader blurs before it restamps a held slot`() {
    val preview = previewOf(resolvedClip(15, 1.seconds, shutter = FULL_SHUTTER), sourceRate = 15)
    val effects =
      preview
        .readbacksAt(listOf(slot(11)), revision = 1)
        .shouldNotBeNull()
        .single()
        .effects

    effects.indexOfFirst { it is ShutterHead } shouldBeLessThan effects.indexOfFirst { it is SlotRestamp }
    effects.indexOfFirst { it is CompositionClock } shouldBeLessThan effects.indexOfFirst { it is ShutterHead }
  }

  @Test
  fun `a new shutter reaches the head that stands`() {
    val clip = resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER)
    val preview = previewOf(clip)
    val next = resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER / 2)
    val head =
      preview.spans
        .single()
        .effects
        .firstNotNullOf { it as? ShutterHead }

    preview.updateParameters(resolvedTrack(listOf(next), RATE), readsOf(listOf(next), samplesAt(30, 4))) shouldBe true

    head.shutter shouldBe FULL_SHUTTER / 2
  }

  @Test
  fun `dropping the shutter rebuilds the graph`() {
    val preview = previewOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER))
    val sharp = resolvedClip(30, 1.seconds)

    preview.updateParameters(resolvedTrack(listOf(sharp), RATE), readsOf(listOf(sharp), samplesAt(30, 4))) shouldBe
      false
  }

  @Test
  fun `a head joined to an alpha plane reads straight alpha`() {
    val shown = shownOf(resolvedClip(30, 1.seconds), sourceRate = 30)

    fun alphaOf(clip: ResolvedClip) = clip.shutterHead(shown, Duration.ZERO, 1).shouldNotBeNull().alpha

    alphaOf(resolvedClip(30, 1.seconds, shutter = FULL_SHUTTER)) shouldBe FootageAlpha.Opaque
    alphaOf(resolvedClip(30, 1.seconds, codec = "vp09", hasAlpha = true, shutter = FULL_SHUTTER)) shouldBe
      FootageAlpha.Straight
    alphaOf(resolvedClip(30, 1.seconds, codec = "avc1", hasAlpha = true, shutter = FULL_SHUTTER)) shouldBe
      FootageAlpha.Premultiplied
  }

  private infix fun Duration.shouldBeEarlierThan(other: Duration) = (this <= other - 10.milliseconds) shouldBe true

  private fun shownOf(
    clip: ResolvedClip,
    sourceRate: Int,
  ): ShownFrames = ShownFrames.of(clip, samplesAt(sourceRate, 4), RATE, LongRange.EMPTY, 1L).shouldNotBeNull()

  private fun framesOf(
    clip: ResolvedClip,
    sourceRate: Int = 30,
    startsAt: Duration = Duration.ZERO,
  ): Media3HandedFrames =
    clip.shutterHead(shownOf(clip, sourceRate), startsAt, slotRepeatToleranceUs(RATE)).shouldNotBeNull().frames

  private fun previewOf(
    clip: ResolvedClip,
    sourceRate: Int = 30,
  ) = resolvedTrack(listOf(clip), RATE).toMedia3PreviewOnDeviceRoute(
    readsOf(listOf(clip), samplesAt(sourceRate, 4)),
  )

  private fun previewOf(
    route: Media3Route,
    speed: Double = 0.25,
    rate: Int = 120,
  ): Media3Preview {
    val clip = resolvedClip(rate, 1.seconds, speed = speed, shutter = FULL_SHUTTER)
    return resolvedTrack(listOf(clip), RATE).toMedia3Preview(readsOf(listOf(clip), samplesAt(rate, 4)), route)
  }

  private fun Media3Preview.head(): ShutterHead =
    spans
      .single()
      .effects
      .firstNotNullOf { it as? ShutterHead }

  private fun slot(index: Int): Duration = outputSlotTime(index.toLong(), RATE)

  private companion object {
    val RATE = FrameRate.of(30)
  }
}
