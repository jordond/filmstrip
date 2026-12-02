package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.PlatformImage
import dev.jordond.filmstrip.player.contract.awaitStep
import dev.jordond.filmstrip.player.contract.contractTest
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailPlanner
import dev.jordond.filmstrip.player.internal.thumbnail.Media3ThumbnailSource
import dev.jordond.filmstrip.test.TestFrame
import dev.jordond.filmstrip.test.assertFramesDiffer
import dev.jordond.filmstrip.test.assertFramesSimilar
import dev.jordond.filmstrip.test.compareFrames
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource
import dev.jordond.filmstrip.transform.internal.seekTolerance
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class AndroidThumbnailContractMediaTest {
  @Test
  fun aThumbnailMatchesTheExportAtTheFramesItRendered() =
    contractTest { scope ->
      val composition = androidFixtureComposition(listOf(Brightness(DIM)))
      val source = source(scope)

      for (probe in PROBE_POSITIONS) {
        val request = ThumbnailRequest(composition, probe, FIXTURE_FRAME.height, REVISION, precise = true)
        val thumbnail = source.awaitThumbnail(request)
        try {
          thumbnail.frame().size shouldBe FIXTURE_FRAME

          val exported = androidExportFrame(composition, thumbnail.presentationTime)
          assertFramesSimilar(
            expected = exported,
            actual = thumbnail.frame(),
            minSsim = encodedMinSsimAtTime(thumbnail.presentationTime, ENCODED_MIN_SSIM),
            message = "the thumbnail and the export disagree at ${thumbnail.presentationTime}",
          )
        } finally {
          thumbnail.image.close()
        }
      }
    }

  @Test
  fun aRunMatchesTheExportAtEveryPositionItRendered() =
    contractTest { scope ->
      val composition = androidFixtureComposition(listOf(Brightness(DIM)))
      val requests =
        RUN_POSITIONS.map { ThumbnailRequest(composition, it, FIXTURE_FRAME.height, REVISION, precise = false) }

      val thumbnails = source(scope).awaitThumbnails(requests)

      try {
        thumbnails.size shouldBe requests.size
        thumbnails.forEach { it.frame().size shouldBe FIXTURE_FRAME }
        assertRelaxedTilesMatch(scope, composition, thumbnails, "a run's thumbnail")
      } finally {
        thumbnails.forEach { it.image.close() }
      }
    }

  @Test
  fun aRunAfterAnEditDrawsTheNewChain() =
    contractTest { scope ->
      val dim = source(scope).awaitThumbnails(runRequests(DIM, REVISION))
      val lit = source(scope).awaitThumbnails(runRequests(LIT, REVISION + 1))

      try {
        assertRelaxedTilesMatch(scope, androidFixtureComposition(listOf(Brightness(DIM))), dim, "the first run")

        RUN_POSITIONS.indices.forEach { at ->
          val regrade = compareFrames(dim[at].frame(), lit[at].frame()).meanAbsoluteDifference
          withClue(
            "the run at revision ${REVISION + 1} repeated the frame drawn at ${RUN_POSITIONS[at]} " +
              "under revision $REVISION: the two differ by only $regrade",
          ) { (regrade > REGRADE_FLOOR).shouldBeTrue() }
        }
      } finally {
        (dim + lit).forEach { it.image.close() }
      }
    }

  @Test
  fun aCancelledRunStopsWhereItIs() =
    contractTest { scope ->
      val composition = androidFixtureComposition(listOf(Brightness(DIM)))
      val requests =
        RUN_POSITIONS.map { ThumbnailRequest(composition, it, FIXTURE_FRAME.height, REVISION, precise = false) }
      val delivered = mutableListOf<Int>()
      val handle = AtomicReference<Cancellable?>(null)

      handle.set(
        source(scope).requestThumbnails(requests) { index, result ->
          delivered += index
          (result as? FrameResult.Success)?.image?.close()
          handle.get()?.cancel()
        },
      )

      awaitStep("the cancelled run to unwind") { checkNotNull(scope.coroutineContext[Job]).children.toList().joinAll() }
      delivered shouldBe listOf(0)

      val after = source(scope).awaitThumbnails(runRequests(DIM, REVISION))
      try {
        assertRelaxedTilesMatch(scope, composition, after, "a run after a cancelled one")
      } finally {
        after.forEach { it.image.close() }
      }
    }

  @Test
  fun aPreciseThumbnailDecodesToTheFrameARelaxedOneOnlyComesNear() =
    contractTest { scope ->
      val composition = androidFixtureComposition()

      for (precise in listOf(true, false)) {
        val request = ThumbnailRequest(composition, MID_GOP_POSITION, FIXTURE_FRAME.height, REVISION, precise)
        val thumbnail = source(scope).awaitThumbnail(request)
        try {
          withClue("precise=$precise landed at ${thumbnail.presentationTime}") {
            thumbnail.driftFrom(MID_GOP_POSITION) shouldBeLessThanOrEqualTo
              seekTolerance(precise, FIXTURE_FRAME_STEP, FIXTURE_SYNC_INTERVAL)
          }
        } finally {
          thumbnail.image.close()
        }
      }
    }

  @Test
  fun aCancelledRequestNeverDelivers() =
    contractTest { scope ->
      val composition = androidFixtureComposition(listOf(Brightness(DIM)))
      val request =
        ThumbnailRequest(composition, PROBE_POSITIONS.last(), FIXTURE_FRAME.height, REVISION, precise = true)
      val delivered = AtomicReference<FrameResult?>(null)

      source(scope).requestThumbnail(request) { delivered.set(it) }.cancel()
      awaitStep("the cancelled request to unwind") {
        checkNotNull(scope.coroutineContext[Job]).children.toList().joinAll()
      }
      delivered.get() shouldBe null

      source(scope).awaitThumbnail(request).image.close()
    }

  private fun runRequests(
    brightness: Float,
    revision: Long,
  ): List<ThumbnailRequest> {
    val composition = androidFixtureComposition(listOf(Brightness(brightness)))
    return RUN_POSITIONS.map { ThumbnailRequest(composition, it, FIXTURE_FRAME.height, revision, precise = false) }
  }

  private suspend fun assertRelaxedTilesMatch(
    scope: CoroutineScope,
    composition: Composition,
    tiles: List<FrameResult.Success>,
    subject: String,
  ) {
    val references = source(scope)
    tiles.forEachIndexed { index, tile ->
      val at = tile.presentationTime
      val reference =
        references.awaitThumbnail(
          ThumbnailRequest(composition, at, FIXTURE_FRAME.height, REFERENCE_REVISION + index, precise = true),
        )
      try {
        assertFramesSimilar(
          expected = reference.frame(),
          actual = tile.frame(),
          minPsnrDb = RENDERED_MIN_PSNR_DB,
          minSsim = RENDERED_MIN_SSIM,
          message = "$subject at $at is not the precise frame drawn there",
        )
      } finally {
        reference.image.close()
      }

      assertFramesSimilar(
        expected = androidExportFrame(composition, at),
        actual = tile.frame(),
        minSsim = encodedMinSsimAtTime(at, ENCODED_MIN_SSIM),
        message = "$subject and the export disagree at $at",
      )
    }
  }

  @Test
  fun aRelaxedTileFailsTheEncodedBarAgainstTheFramesEitherSideOfItsLanding() =
    contractTest { scope ->
      val composition = androidFixtureComposition(listOf(Brightness(DIM)))
      val request = ThumbnailRequest(composition, RUN_POSITIONS[2], FIXTURE_FRAME.height, REVISION, precise = false)
      val tile = source(scope).awaitThumbnail(request)

      try {
        val slot = outputSlotOf(tile.presentationTime, FrameRate.of(FIXTURE_FRAME_RATE))
        assertFramesSimilar(
          expected = androidExportFrame(composition, tile.presentationTime),
          actual = tile.frame(),
          minSsim = encodedMinSsimAtTime(tile.presentationTime, ENCODED_MIN_SSIM),
          message = "the tile and the export disagree at ${tile.presentationTime}",
        )
        for (neighbour in listOf(slot - 1, slot + 1)) {
          val read =
            compareFrames(
              androidExportFrame(composition, outputSlotTime(neighbour, FrameRate.of(FIXTURE_FRAME_RATE))),
              tile.frame(),
            )
          withClue("the export's slot $neighbour against the tile of slot $slot read $read") {
            read.ssim shouldBeLessThan ENCODED_MIN_SSIM
          }
        }
      } finally {
        tile.image.close()
      }
    }

  private fun source(scope: CoroutineScope): ThumbnailSource =
    Media3ThumbnailSource(
      scope = scope,
      context = contractContext(),
      planner = Media3ThumbnailPlanner(CONTRACT_COMPONENTS),
    )

  @Test
  fun aTileClosedByOneRunLeavesTheNextRunsPixelsReadable() =
    runTest(timeout = CHURN_TIMEOUT) {
      withContext(Dispatchers.Default) {
        val filmstrip = Filmstrip(contractContext()) { playerBackend() }
        val composition = androidFixtureComposition(listOf(Brightness(DIM)))

        repeat(CHURN_ROUNDS) {
          coroutineScope {
            List(CHURN_LANES) { lane ->
              async {
                filmstrip
                  .frames(composition, RUN_POSITIONS, FIXTURE_FRAME.height)
                  .take(lane + 1)
                  .collect { it.readAndClose() }
                filmstrip
                  .frames(composition, RUN_POSITIONS, FIXTURE_FRAME.height)
                  .collect { it.readAndClose() }
              }
            }.awaitAll()
          }
        }
      }
    }

  @Test
  fun aThumbnailInsideAPhotosSpanDrawsThePhoto() =
    contractTest { scope ->
      val composition = androidPhotoComposition(listOf(Brightness(DIM)))
      val request = ThumbnailRequest(composition, PHOTO_PROBE, FIXTURE_FRAME.height, REVISION, precise = false)

      val thumbnail = source(scope).awaitThumbnail(request)

      try {
        val frame = thumbnail.frame()
        frame.size shouldBe FIXTURE_FRAME

        frame.centre() shouldBeNothingLike BLACK

        thumbnail.presentationTime shouldBe PHOTO_PROBE

        assertFramesSimilar(
          expected = androidExportFrame(composition, thumbnail.presentationTime),
          actual = frame,
          minSsim = ENCODED_MIN_SSIM,
          message = "the thumbnail and the export disagree inside the photo at $PHOTO_PROBE",
        )
      } finally {
        thumbnail.image.close()
      }
    }

  @Test
  fun aThumbnailInsideAPannedClipMatchesTheExport() =
    contractTest { scope ->
      val composition = androidPannedClipComposition()
      val positions = PAN_FRACTIONS.map { PANNED_CLIP_START + CLIP_LENGTH * it }
      val requests =
        positions.map { ThumbnailRequest(composition, it, FIXTURE_FRAME.height, REVISION, precise = true) }

      val thumbnails = source(scope).awaitThumbnails(requests)

      try {
        thumbnails.size shouldBe requests.size
        for (thumbnail in thumbnails) {
          assertFramesSimilar(
            expected = androidExportFrame(composition, thumbnail.presentationTime),
            actual = thumbnail.frame(),
            minPsnrDb = CLIP_PAN_MIN_PSNR_DB,
            minSsim = CLIP_PAN_MIN_SSIM,
            message = "the strip and the export disagree inside the pan at ${thumbnail.presentationTime}",
          )
        }

        assertFramesDiffer(
          expected = androidExportFrame(androidFixtureComposition(), CLIP_LENGTH * PAN_FRACTIONS.first()),
          actual = thumbnails.first().frame(),
          message = "the strip drew the frame an unpanned clip draws, so the pan reached no pixel",
        )
      } finally {
        thumbnails.forEach { it.image.close() }
      }
    }

  @Test
  fun aRunAcrossAPhotoDrawsEverySpan() =
    contractTest { scope ->
      val composition = androidSandwichComposition()
      val positions =
        listOf(
          MID_GOP_POSITION,
          PHOTO_PROBE,
          PHOTO_START + PHOTO_LENGTH + MID_GOP_POSITION,
        )
      val requests =
        positions.map { ThumbnailRequest(composition, it, FIXTURE_FRAME.height, REVISION, precise = false) }

      val thumbnails = source(scope).awaitThumbnails(requests)

      try {
        thumbnails.size shouldBe requests.size
        thumbnails.forEach { it.frame().size shouldBe FIXTURE_FRAME }

        val photo = thumbnails[1].frame()
        photo.centre() shouldBeCloseTo PHOTO_COLOR
        thumbnails[0].frame().centre() shouldBeNothingLike PHOTO_COLOR
        thumbnails[2].frame().centre() shouldBeNothingLike PHOTO_COLOR
      } finally {
        thumbnails.forEach { it.image.close() }
      }
    }

  private companion object {
    const val REVISION = 1L

    const val DIM = 0.4f

    const val RENDERED_MIN_PSNR_DB = 50.0
    const val RENDERED_MIN_SSIM = 0.999

    const val REFERENCE_REVISION = 100L

    const val LIT = 0.8f

    const val CLIP_PAN_MIN_PSNR_DB = 32.0
    const val CLIP_PAN_MIN_SSIM = 0.975

    const val REGRADE_FLOOR = 10.0

    val RUN_POSITIONS: List<Duration> = listOf(200, 500, 800, 1100).map { it.milliseconds }

    val BLACK: Triple<Int, Int, Int> = Triple(0, 0, 0)

    const val CHURN_ROUNDS = 4
    const val CHURN_LANES = 3
    val CHURN_TIMEOUT: Duration = 5.minutes
  }
}

private suspend fun ThumbnailSource.awaitThumbnails(requests: List<ThumbnailRequest>): List<FrameResult.Success> =
  suspendCancellableCoroutine { continuation ->
    val gathered = arrayOfNulls<FrameResult.Success>(requests.size)
    var outstanding = requests.size
    val handle =
      requestThumbnails(requests) { index, result ->
        if (!continuation.isActive) return@requestThumbnails
        when (result) {
          is FrameResult.Success -> {
            gathered[index] = result
          }
          is FrameResult.Failure -> {
            continuation.resume(fail("a run's thumbnail failed: ${result.error.message}"))
          }
        }
        outstanding--
        if (outstanding == 0) continuation.resume(gathered.map { checkNotNull(it) })
      }
    continuation.invokeOnCancellation { handle.cancel() }
  }

private fun FrameResult.readAndClose() {
  val image = (this as? FrameResult.Success)?.image ?: return
  try {
    val bitmap = image.asBitmap()
    withClue("a tile arrived on a bitmap something else had already recycled") {
      (bitmap != null && !bitmap.isRecycled).shouldBeTrue()
    }
    withClue("a tile arrived carrying no pixels") { image.toRgba8888().isNotEmpty().shouldBeTrue() }
  } finally {
    image.close()
  }
}

private suspend fun ThumbnailSource.awaitThumbnail(request: ThumbnailRequest): FrameResult.Success =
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

private fun FrameResult.Success.frame(): TestFrame = image.toTestFrame()

private fun PlatformImage.toTestFrame(): TestFrame = TestFrame(toRgba8888(), Size(widthPx, heightPx))
