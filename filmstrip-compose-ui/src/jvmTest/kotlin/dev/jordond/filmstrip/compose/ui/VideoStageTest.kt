package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.jordond.filmstrip.Cancellable
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.compose.rememberVideoPlayer
import dev.jordond.filmstrip.compose.rememberVideoSurfaceState
import dev.jordond.filmstrip.compose.videoContentRect
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.player.EngineListener
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PlayerEngineId
import dev.jordond.filmstrip.player.PlayerFeatures
import dev.jordond.filmstrip.player.PlayerState
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.PreviewQualityPolicy
import dev.jordond.filmstrip.player.SeekAccuracy
import dev.jordond.filmstrip.player.SetCompositionCallback
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import dev.jordond.filmstrip.player.VideoPlayer
import dev.jordond.filmstrip.player.previewFrameReadback
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.math.absoluteValue
import kotlin.test.Test
import kotlin.time.Duration
import androidx.compose.ui.geometry.Size as ComposeSize

@OptIn(ExperimentalTestApi::class)
class VideoStageTest {
  @Test
  fun `without a player the stage takes the aspect it was given`() =
    runComposeUiTest {
      var stage: Stage? = null

      setContent {
        StageBox {
          VideoStage(
            player = null,
            outputAspect = 2f,
          ) { stage = record() }
        }
      }
      waitForIdle()

      val laidOut = stage!!
      laidOut.aspect shouldBeCloseTo 2f
      laidOut.width shouldBeCloseTo 400f
      laidOut.height shouldBeCloseTo 200f
    }

  @Test
  fun `the aspect a player is presenting wins over the one the edit asks for`() =
    runComposeUiTest {
      var stage: Stage? = null

      setContent {
        val player = playerPresenting(Size(1920, 1080))
        StageBox {
          VideoStage(
            player = player,
            outputAspect = 1f,
          ) { stage = record() }
        }
      }
      waitForIdle()

      val laidOut = stage!!
      laidOut.aspect shouldBeCloseTo WIDE_ASPECT
      laidOut.width shouldBeCloseTo 400f
      laidOut.height shouldBeCloseTo 400f / WIDE_ASPECT
    }

  @Test
  fun `the frame follows the presented size under inside, not the fitted shape`() =
    runComposeUiTest {
      var stage: Stage? = null

      setContent {
        val player = playerPresenting(Size(100, 50))
        StageBox {
          VideoStage(
            player = player,
            outputAspect = 1f,
            contentScale = ContentScale.Inside,
          ) { stage = record() }
        }
      }
      waitForIdle()

      val laidOut = stage!!
      val available = ComposeSize(400f, 200f)
      val shared =
        videoContentRect(Size(100, 50), available, ContentScale.Inside, Alignment.Center, LayoutDirection.Ltr)
      val fitted = videoContentRect(Size(100, 50), available, ContentScale.Fit, Alignment.Center, LayoutDirection.Ltr)
      laidOut.left shouldBeCloseTo shared.left
      laidOut.top shouldBeCloseTo shared.top
      laidOut.width shouldBeCloseTo shared.width
      laidOut.height shouldBeCloseTo shared.height
      (laidOut.width - fitted.width).absoluteValue shouldBeGreaterThan EPSILON
    }

  @Test
  fun `a hoisted surface state and the default read the same aspect`() =
    runComposeUiTest {
      var hoisted: Stage? = null
      var owned: Stage? = null

      setContent {
        val player = playerPresenting(Size(1920, 1080))
        val surface = rememberVideoSurfaceState(player)
        StageBox { VideoStage(player = player, outputAspect = 1f, surface = surface) { hoisted = record() } }
        StageBox { VideoStage(player = player, outputAspect = 1f) { owned = record() } }
      }
      waitForIdle()

      hoisted!!.aspect shouldBeCloseTo WIDE_ASPECT
      owned!!.aspect shouldBeCloseTo hoisted!!.aspect
    }

  @Test
  fun `a player presenting nothing yet leaves the edit's aspect in place`() =
    runComposeUiTest {
      var stage: Stage? = null

      setContent {
        val player = playerPresenting(Size(0, 0))
        StageBox {
          VideoStage(
            player = player,
            outputAspect = 2f,
          ) { stage = record() }
        }
      }
      waitForIdle()

      val laidOut = stage!!
      laidOut.aspect shouldBeCloseTo 2f
      laidOut.height shouldBeCloseTo 200f
    }

  @Test
  fun `the fallback is drawn where there is no player`() =
    runComposeUiTest {
      setContent {
        StageBox {
          VideoStage(
            player = null,
            outputAspect = 2f,
            fallback = { Box(Modifier.fillMaxSize().testTag(FALLBACK)) },
          )
        }
      }
      waitForIdle()

      onNodeWithTag(FALLBACK).assertExists()
    }

  @Test
  fun `a player takes the fallback's place`() =
    runComposeUiTest {
      setContent {
        val player = playerPresenting(Size(1920, 1080))
        StageBox {
          VideoStage(
            player = player,
            outputAspect = 2f,
            fallback = { Box(Modifier.fillMaxSize().testTag(FALLBACK)) },
          )
        }
      }
      waitForIdle()

      onNodeWithTag(FALLBACK).assertDoesNotExist()
    }

  @Test
  fun `an aspect past the stage's range letterboxes the picture inside the box it will lay out`() =
    runComposeUiTest {
      var stage: Stage? = null

      setContent {
        StageBox {
          VideoStage(
            player = null,
            outputAspect = 10f,
          ) { stage = record() }
        }
      }
      waitForIdle()

      val laidOut = stage!!
      val boxHeight = 400f / VideoStageDefaults.AspectRange.endInclusive
      laidOut.width shouldBeCloseTo 400f
      laidOut.height shouldBeCloseTo 40f
      laidOut.top shouldBeCloseTo (boxHeight - 40f) / 2f
    }

  @Test
  fun `an aspect below the stage's range letterboxes the picture inside the narrowest box it will lay out`() =
    runComposeUiTest {
      var stage: Stage? = null

      setContent {
        StageBox {
          VideoStage(
            player = null,
            outputAspect = 0.1f,
          ) { stage = record() }
        }
      }
      waitForIdle()

      val laidOut = stage!!
      val boxWidth = 400f * VideoStageDefaults.AspectRange.start
      laidOut.height shouldBeCloseTo 400f
      laidOut.width shouldBeCloseTo 40f
      laidOut.left shouldBeCloseTo (boxWidth - 40f) / 2f
    }

  @Test
  fun `a crop overlay in the stage drags against the stage's own frame`() =
    runComposeUiTest {
      var rect by mutableStateOf(NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f))

      setContent {
        StageBox {
          VideoStage(player = null, outputAspect = 1f) {
            CropBox(rect = rect, onRectChange = { rect = it })
          }
        }
      }

      onRoot().performTouchInput {
        down(Offset(80f, 80f))
        advanceEventTime(16L)
        moveTo(Offset(95f, 95f))
      }
      waitForIdle()
      val afterSlop = rect

      onRoot().performTouchInput {
        advanceEventTime(16L)
        moveBy(Offset(20f, 20f))
        up()
      }
      waitForIdle()

      (rect.left - afterSlop.left) shouldBeCloseTo 0.05f
      (rect.top - afterSlop.top) shouldBeCloseTo 0.05f
      rect.right shouldBeCloseTo 0.8f
    }

  private companion object {
    const val FALLBACK = "fallback"
    const val WIDE_ASPECT = 1920f / 1080f

    const val EPSILON = 0.01f

    infix fun Float.shouldBeCloseTo(expected: Float) {
      (this - expected).absoluteValue shouldBeLessThan EPSILON
    }
  }
}

private class Stage(
  val aspect: Float,
  val width: Float,
  val height: Float,
  val top: Float,
  val left: Float,
)

private fun VideoStageScope.record(): Stage =
  Stage(
    aspect = aspect,
    width = frame.contentRect.width,
    height = frame.contentRect.height,
    top = frame.contentRect.top,
    left = frame.contentRect.left,
  )

@Composable
private fun StageBox(content: @Composable () -> Unit) {
  Box(Modifier.size(BOX_SIZE)) { content() }
}

@Composable
private fun playerPresenting(outputSize: Size): VideoPlayer =
  rememberVideoPlayer(
    previews = Filmstrip { autoRegister(false).addPlayerEngineFactory { _, _ -> StageEngine(outputSize) } },
    composition = testComposition(),
  )

private class StageEngine(
  outputSize: Size,
) : PlayerEngine {
  private val info =
    PreviewInfo(
      outputSize = outputSize,
      renderScale = 1f,
      parity = EffectParity.Exact,
      parityNotes = emptyList(),
      fidelity = emptyList(),
      inertNotices = emptyList(),
    )

  override val id: PlayerEngineId = PlayerEngineId("filmstrip.compose-ui-stage-test")

  override val features: PlayerFeatures = PlayerFeatures(emptySet())

  override val readback: PreviewFrameReadback = previewFrameReadback { _, _ -> Cancellable { } }

  override val commandDispatcher: CoroutineDispatcher = Dispatchers.Unconfined

  override fun setComposition(
    request: SetCompositionRequest,
    callback: SetCompositionCallback,
  ): Cancellable {
    callback.onResult(SetCompositionResult.Success(CLIP_LENGTH))
    return Cancellable { }
  }

  override fun addListener(listener: EngineListener): Cancellable {
    listener.onStateChanged(READY)
    listener.onPreviewInfo(info)
    listener.onEvent(PlaybackEvent.FirstFrameRendered)
    return Cancellable { }
  }

  override fun play(): Unit = Unit

  override fun pause(): Unit = Unit

  override fun seekTo(
    position: Duration,
    accuracy: SeekAccuracy,
  ): Unit = Unit

  override fun stepFrames(frames: Int): Unit = Unit

  override fun beginScrub(): Unit = Unit

  override fun endScrub(): Unit = Unit

  override fun beginShuttle(rate: Float): Unit = Unit

  override fun endShuttle(): Unit = Unit

  override fun setVolume(volume: Float): Unit = Unit

  override fun setLoopRange(range: TimeRange?): Unit = Unit

  override fun setPlaybackRange(range: TimeRange?): Unit = Unit

  override fun setQualityPolicy(policy: PreviewQualityPolicy): Unit = Unit

  override fun setExportSpec(spec: ExportSpec): Unit = Unit

  override fun dispose(): Unit = Unit

  private companion object {
    val READY = PlayerState(PlaybackStatus.Ready, false, false, false, CLIP_LENGTH, shuttleRate = null)
  }
}

private val BOX_SIZE = 400.dp
