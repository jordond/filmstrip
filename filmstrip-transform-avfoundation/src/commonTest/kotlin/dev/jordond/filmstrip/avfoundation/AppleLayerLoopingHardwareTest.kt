package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.BRIGHT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.EDGE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.Edge
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.FRAMES
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.MIDDLE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PAIR_SLOT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PASS
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PASS_ONE_SLOT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PASS_THREE_SLOT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PASS_TWO_SLOT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.PASS_ZERO_SLOT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.RAW_TOLERANCE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.SIMULATOR_TOLERANCE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.STILL_LEFT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.STILL_RIGHT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.TIMEOUT
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.WIDE
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.alone
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.assertCode
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.at
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.layered
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.pixelsOf
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.resolvedOf
import dev.jordond.filmstrip.avfoundation.LayerEdgeRig.under
import dev.jordond.filmstrip.avfoundation.internal.composition.toAvComposition
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.isSimulator
import dev.jordond.filmstrip.transform.internal.LayerEdgeSense
import dev.jordond.filmstrip.transform.internal.dissolvedCode
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalFilmstripApi::class, ExperimentalForeignApi::class)
class AppleLayerLoopingHardwareTest {
  private suspend fun twoClips(
    kind: TransitionKind?,
    first: MediaSource,
    second: MediaSource,
  ): Composition {
    val primary = under()
    return compositionOf {
      clip(primary) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(WIDE)
        clip(first) { trim(Duration.ZERO, 600.milliseconds) }
        clip(second) {
          trim(Duration.ZERO, 600.milliseconds)
          if (kind != null) transitionIn(kind, EDGE)
        }
      }
    }
  }

  @Test
  fun `a transition between two layer clips mixes inside the layer's rect`() =
    runTest(timeout = TIMEOUT) {
      val first = patternClip(BRIGHT, "edge-bright", FRAMES)
      val second = patternClip(MIDDLE, "edge-middle", FRAMES)
      val pixels = pixelsOf(WIDE)
      val primary = at(alone(), PAIR_SLOT)
      val earlier = at(layered(WIDE, first, null, null), PAIR_SLOT)
      val later = at(layered(WIDE, second, null, null), PAIR_SLOT)
      listOf(
        TransitionKind.Dissolve,
        TransitionKind.Wipe(TransitionEdge.Start),
        TransitionKind.Wipe(TransitionEdge.Bottom),
      ).forEach { kind ->
        val composition = twoClips(kind, first, second)
        val edge = Edge(checkNotNull(resolvedOf(composition).tracks[1].clips[1].transitionIn), LayerEdgeSense.In)
        val slot = edge.middle
        val read = at(composition, slot)
        val px =
          wipeEdgePx(
            edge.progress,
            if (kind is TransitionKind.Wipe &&
              kind.from == TransitionEdge.Bottom
            ) {
              pixels.height
            } else {
              pixels.width
            },
          )
        val expected =
          Luma(read.width, read.height) { x, y ->
            if (x !in pixels.left until pixels.right || y !in pixels.top until pixels.bottom) {
              primary[x, y]
            } else if (kind !is TransitionKind.Wipe) {
              dissolvedCode(earlier[x, y], later[x, y], edge.progress)
            } else {
              val shows = if (kind.from == TransitionEdge.Start) x - pixels.left < px else y >= pixels.bottom - px
              if (shows) later[x, y] else earlier[x, y]
            }
          }
        assertApart(expected, earlier, RAW_TOLERANCE, "$kind against the earlier clip")
        assertApart(expected, later, RAW_TOLERANCE, "$kind against the later clip")
        assertFrameNear(
          read,
          expected,
          if (isSimulator()) SIMULATOR_TOLERANCE else RAW_TOLERANCE,
          "$kind between layer clips",
        )
      }
    }

  private suspend fun looping(
    first: MediaSource,
    second: MediaSource,
  ): Composition {
    val primary = under()
    return compositionOf {
      clip(primary) { trim(Duration.ZERO, 1.seconds) }
      track {
        placement(WIDE)
        looping()
        clip(first) { trim(Duration.ZERO, PASS) }
        clip(second) { trim(Duration.ZERO, PASS) }
      }
    }
  }

  @Test
  fun `a looping layer shows each pass's clip and the third pass the first clip again`() =
    runTest(timeout = TIMEOUT) {
      val first = patternClip(BRIGHT, "edge-bright", FRAMES)
      val second = patternClip(MIDDLE, "edge-middle", FRAMES)
      val pixels = pixelsOf(WIDE)
      val composition = looping(first, second)
      listOf(PASS_ZERO_SLOT to first, PASS_ONE_SLOT to second, PASS_TWO_SLOT to first, PASS_THREE_SLOT to second)
        .forEach { (slot, source) ->
          val expected = at(layered(WIDE, source, null, null), slot)
          val primary = at(alone(), slot)
          val read = at(composition, slot)
          val inside = (pixels.left + pixels.right) / 2 to (pixels.top + pixels.bottom) / 2
          withClue("slot $slot") {
            assertCode(read[inside.first, inside.second], expected[inside.first, inside.second], "the pass's clip")
            assertCode(read[0, 0], primary[0, 0], "outside the rect")
          }
        }
    }

  @Test
  fun `a looping layer of a still and a clip opens its still once for every pass`() =
    runTest(timeout = TIMEOUT) {
      val still =
        ImageSource.ofPath(
          rampPhotoFixture("filmstrip-apple-layer-edge-still", WIPE_SIZE, STILL_LEFT, STILL_RIGHT),
        )
      val clip = patternClip(MIDDLE, "edge-middle", FRAMES)
      val primary = under()
      val composition =
        compositionOf {
          clip(primary) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(WIDE)
            looping()
            image(still, PASS)
            clip(clip) { trim(Duration.ZERO, PASS) }
          }
        }
      val alone =
        compositionOf {
          clip(primary) { trim(Duration.ZERO, 1.seconds) }
          track {
            placement(WIDE)
            image(still, 1.seconds)
          }
        }
      val pixels = pixelsOf(WIDE)
      val x = (pixels.left + pixels.right) / 2
      val y = (pixels.top + pixels.bottom) / 2

      assertCode(at(composition, PASS_TWO_SLOT)[x, y], at(alone, PASS_TWO_SLOT)[x, y], "the still on pass two")
      val lowered = withContext(Dispatchers.Default) { resolvedOf(composition).toAvComposition() }
      val stills = lowered.spans.filter { it.layer != null && it.still != null }.map { it.still }
      withClue("every pass holds the one still") {
        (stills.size > 1).shouldBeTrue()
        stills.distinct().size shouldBe 1
      }
    }
}
