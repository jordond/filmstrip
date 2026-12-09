package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.contract.asTestFrame
import dev.jordond.filmstrip.player.contract.awaitComposition
import dev.jordond.filmstrip.player.contract.awaitContract
import dev.jordond.filmstrip.player.contract.awaitFrame
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.contract.withEngine
import dev.jordond.filmstrip.player.internal.BrowserPlayerEngine
import dev.jordond.filmstrip.player.internal.BrowserPreviewPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.BrowserThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.BrowserThumbnailSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.transform.internal.seekTolerance
import io.kotest.assertions.withClue
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.plus
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class WebThumbnailContractMediaTest {
  @Test
  fun `a thumbnail matches the export at the frame it rendered`() =
    contractTest {
      val composition = webFixtureComposition(listOf(Brightness(DIM)))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.first(), FIXTURE_FRAME.height, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        thumbnail.frame().size shouldBe FIXTURE_FRAME

        val exported = webExportFrame(composition, thumbnail.presentationTime)
        assertFramesSimilar(
          expected = exported,
          actual = thumbnail.frame(),
          minSsim = encodedMinSsim(),
          message = "the thumbnail and the export disagree at ${thumbnail.presentationTime}",
        )
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a thumbnail under an image overlay draws the badge`() =
    contractTest {
      val badge = ImageOverlay(BADGE, Corner.TopEnd)
      val composition = webFixtureComposition(listOf(badge))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.first(), FIXTURE_FRAME.height, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        val frame = thumbnail.frame()
        val rect = badge.placedOn(frame.size, BADGE_SIZE).rectOn(frame.size)
        assertReads(Rgb.of(BADGE_COLOR.argb), frame.around(rect), "the badge at ${thumbnail.presentationTime}")
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a thumbnail inside a leading gap draws the fill and the composition overlay`() =
    contractTest {
      val badge = ImageOverlay(BADGE, Corner.TopEnd)
      val request = ThumbnailRequest(lateComposition(badge), IN_GAP, FIXTURE_FRAME.height, REVISION, precise = true)

      val thumbnail = source(request).awaitThumbnail(request)
      try {
        thumbnail.presentationTime shouldBe IN_GAP
        assertGapDrawn(thumbnail.frame(), badge, "the thumbnail at $IN_GAP")
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun `a frame read inside a leading gap draws the fill and the composition overlay`() =
    contractTest { scope ->
      val badge = ImageOverlay(BADGE, Corner.TopEnd)
      val frame = readback(scope, lateComposition(badge), IN_GAP)

      frame.presentationTime shouldBe IN_GAP
      assertGapDrawn(frame.asTestFrame(), badge, "the frame read at $IN_GAP")
    }

  @Test
  fun `a thumbnail lands on the frame asked for however precise the request was`() =
    contractTest {
      val composition = webFixtureComposition()
      val exact = seekTolerance(precise = true, FIXTURE_FRAME_STEP, FIXTURE_SYNC_INTERVAL)

      for (precise in listOf(true, false)) {
        val request = ThumbnailRequest(composition, MID_GOP_POSITION, FIXTURE_FRAME.height, REVISION, precise)
        val thumbnail = source(request).awaitThumbnail(request)
        try {
          withClue("precise=$precise landed at ${thumbnail.presentationTime}") {
            thumbnail.driftFrom(MID_GOP_POSITION) shouldBeLessThanOrEqualTo exact
          }
        } finally {
          thumbnail.image.close()
        }
      }
    }

  @Test
  fun `a cancelled request never delivers`() =
    contractTest { scope ->
      val composition = webFixtureComposition(listOf(Brightness(DIM)))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.last(), FIXTURE_FRAME.height, REVISION, precise = true)
      val work = Job(scope.coroutineContext[Job])
      val source = BrowserThumbnailSource(scope = scope + work, planner = BrowserThumbnailPlanner(CONTRACT_COMPONENTS))
      var delivered: FrameResult? = null

      val handle = source.requestThumbnail(request) { delivered = it }
      val render = work.children.single()
      awaitStep("the render to open its preview") { while (source.openPreviews == 0) yield() }
      handle.cancel()
      awaitStep("the cancelled request to unwind") { work.children.forEach { it.join() } }

      render.isCancelled shouldBe true
      source.openPreviews shouldBe 0
      delivered shouldBe null

      source.awaitThumbnail(request).image.close()
    }

  private fun assertGapDrawn(
    frame: TestFrame,
    badge: ImageOverlay,
    what: String,
  ) {
    frame.size shouldBe FIXTURE_FRAME
    val rect = badge.placedOn(frame.size, BADGE_SIZE).rectOn(frame.size)
    val mirrored = NormalizedRect(1f - rect.right, rect.top, 1f - rect.left, rect.bottom)
    assertReads(Rgb.of(BADGE_COLOR.argb), frame.around(rect), "$what, the badge")
    assertReads(Rgb.of(GAP_FILL.argb), frame.around(mirrored), "$what, the fill across from the badge")
    assertReads(Rgb.of(GAP_FILL.argb), frame.around(CENTRE), "$what, the fill in the middle")
  }

  private suspend fun readback(
    scope: CoroutineScope,
    composition: Composition,
    position: Duration,
  ): ReadbackFrame {
    val engine =
      BrowserPlayerEngine(
        parent = scope,
        planner = BrowserPreviewPlanner(CONTRACT_COMPONENTS),
        config = PlayerConfig(),
        keyReadDeadline = LOGIC_KEY_READ_DEADLINE,
      )
    var frame: ReadbackFrame? = null
    withEngine(engine) { recorder ->
      engine.setQualityPolicy(PreviewQualityPolicy.Full)
      engine.awaitComposition(composition).shouldBeInstanceOf<SetCompositionResult.Success>()
      awaitContract("the preview to be presentable") { recorder.lastState.hasComposition }
      frame = engine.readback.awaitFrame(position)
    }
    return frame ?: fail("no frame was read at $position")
  }

  private fun lateComposition(badge: ImageOverlay): Composition {
    val fixture = webFixtureComposition(listOf(badge))
    return fixture
      .withTracks(listOf(Track(fixture.clips, start = GAP_LENGTH)))
      .withFill(Fill.Solid(GAP_FILL))
  }

  private fun source(request: ThumbnailRequest): ThumbnailSource =
    platformPlayback(FilmstripBuilder()).createThumbnailSource(request, CONTRACT_COMPONENTS)
      ?: fail("no thumbnail source claimed the fixture")

  private companion object {
    const val REVISION = 1L

    const val DIM = 0.4f

    val GAP_LENGTH = 1.seconds

    val IN_GAP = 400.milliseconds

    val GAP_FILL = AuthoredColors.MID_GREY

    val CENTRE = NormalizedRect(0.45f, 0.45f, 0.55f, 0.55f)
  }
}

internal suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
  suspendCancellableCoroutine { continuation ->
    val handle: Cancellable =
      requestThumbnail(request) { result ->
        if (!continuation.isActive) return@requestThumbnail
        when (result) {
          is FrameResult.Success -> continuation.resume(result)
          is FrameResult.Failure -> continuation.resume(fail("the thumbnail failed: ${result.error.message}"))
        }
      }
    continuation.invokeOnCancellation { handle.cancel() }
  }

private fun FrameResult.Success.driftFrom(asked: Duration): Duration = (presentationTime - asked).absoluteValue

internal fun FrameResult.Success.frame(): TestFrame = image.toTestFrame()

private fun PlatformImage.toTestFrame(): TestFrame = TestFrame(toRgba8888(), Size(widthPx, heightPx))
