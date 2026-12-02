package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.player.EngineListener
import dev.jordond.filmstrip.player.PlaybackEvent
import dev.jordond.filmstrip.player.PlayerEngine
import dev.jordond.filmstrip.player.PlayerState
import dev.jordond.filmstrip.player.PreviewFrameReadback
import dev.jordond.filmstrip.player.PreviewInfo
import dev.jordond.filmstrip.player.ReadbackFrame
import dev.jordond.filmstrip.player.ReadbackResult
import dev.jordond.filmstrip.player.SetCompositionRequest
import dev.jordond.filmstrip.player.SetCompositionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

class ContractRecorder : EngineListener {
  @Volatile
  private var recordedStates: List<PlayerState> = emptyList()

  @Volatile
  private var recordedEvents: List<PlaybackEvent> = emptyList()

  @Volatile
  private var recordedPreviewInfo: List<PreviewInfo> = emptyList()

  @Volatile
  private var recordedPosition: Duration? = null

  @Volatile
  private var recordedPlayheads: List<Duration> = emptyList()

  @Volatile
  private var recordedPlayheadsAtStates: List<Int> = emptyList()

  @Volatile
  private var recordedPlayheadsAtEvents: List<Int> = emptyList()

  val states: List<PlayerState> get() = recordedStates

  val events: List<PlaybackEvent> get() = recordedEvents

  val previewInfo: List<PreviewInfo> get() = recordedPreviewInfo

  val playhead: Duration? get() = recordedPosition

  val playheads: List<Duration> get() = recordedPlayheads

  val playheadsAtStates: List<Int> get() = recordedPlayheadsAtStates

  val playheadsAtEvents: List<Int> get() = recordedPlayheadsAtEvents

  val lastState: PlayerState
    get() = recordedStates.lastOrNull() ?: fail("The engine published no state at all.")

  val seekCompletions: List<PlaybackEvent.SeekCompleted>
    get() = recordedEvents.filterIsInstance<PlaybackEvent.SeekCompleted>()

  val externalChanges: List<PlaybackEvent.ExternalPlayWhenReadyChanged>
    get() = recordedEvents.filterIsInstance<PlaybackEvent.ExternalPlayWhenReadyChanged>()

  override fun onStateChanged(state: PlayerState) {
    recordedPlayheadsAtStates = recordedPlayheadsAtStates + recordedPlayheads.size
    recordedStates = recordedStates + state
  }

  override fun onEvent(event: PlaybackEvent) {
    recordedPlayheadsAtEvents = recordedPlayheadsAtEvents + recordedPlayheads.size
    recordedEvents = recordedEvents + event
  }

  override fun onPosition(position: Duration) {
    recordedPosition = position
    recordedPlayheads = recordedPlayheads + position
  }

  override fun onPreviewInfo(info: PreviewInfo) {
    recordedPreviewInfo = recordedPreviewInfo + info
  }

  fun mark(): ContractMark = ContractMark(recordedStates.size)

  fun statesSince(mark: ContractMark): List<PlayerState> = recordedStates.drop(mark.states)
}

class ContractMark(
  val states: Int,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun contractTest(
  timeout: Duration = CONTRACT_BODY_TIMEOUT,
  body: suspend (CoroutineScope) -> Unit,
): TestResult {
  val warmUp = contractWarmUp?.takeIf(warmUpsTaken::add)
  val warmUpBudget = if (warmUp == null) Duration.ZERO else WARM_UP_BUDGET
  return runTest(timeout = timeout + warmUpBudget) {
    currentStep = null
    stepTrail = emptyList()
    bodyStarted = TimeSource.Monotonic.markNow()
    val dispatcher = Dispatchers.Default.limitedParallelism(1)
    val engineScope = CoroutineScope(dispatcher + Job())
    try {
      when (val pump = contractPump) {
        null -> {
          withContext(dispatcher) {
            if (warmUp != null) runWarmUp(warmUp)
            body(engineScope)
          }
        }
        else -> {
          if (warmUp != null) {
            engineScope
              .async { runWarmUp(warmUp) }
              .pumpUntilDone(pump, WARM_UP_BUDGET, "Timed out after $WARM_UP_BUDGET waiting for $WARM_UP_STEP.")
          }
          engineScope
            .async { body(engineScope) }
            .pumpUntilDone(pump, PUMP_BUDGET, "The contract body did not finish within $PUMP_BUDGET of pumping.")
        }
      }
    } finally {
      engineScope.cancel()
    }
  }
}

private suspend fun <T> Deferred<T>.pumpUntilDone(
  pump: () -> Unit,
  budget: Duration,
  overrun: String,
): T {
  val deadline = TimeSource.Monotonic.markNow() + budget
  while (!isCompleted) {
    if (deadline.hasPassedNow()) {
      val step = currentStep
      val detail =
        when {
          step == null -> " It started no named wait."
          step in overrun -> ""
          else -> " The last wait it started was for $step."
        }
      fail(overrun + detail + trail())
    }
    pump()
  }
  return await()
}

private suspend fun runWarmUp(warmUp: suspend () -> Unit) {
  awaitStep(WARM_UP_STEP, WARM_UP_BUDGET) {
    try {
      warmUp()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (cause: Throwable) {
      throw AssertionError("The warm-up failed: ${cause.message}", cause)
    }
  }
  currentCoroutineContext().ensureActive()
  currentStep = null
}

internal var contractPump: (() -> Unit)? = null

internal var contractWarmUp: (suspend () -> Unit)? = null

private val warmUpsTaken = mutableSetOf<suspend () -> Unit>()

@Volatile
private var currentStep: String? = null

@Volatile
private var stepTrail: List<Pair<Duration, String>> = emptyList()

@Volatile
private var bodyStarted: TimeMark? = null

private fun trail(): String {
  val started = bodyStarted ?: return ""
  val steps = stepTrail.joinToString("") { (at, step) -> "\n  at $at: $step" }
  return "\nFailed ${started.elapsedNow()} into the test. Waits started:$steps"
}

internal suspend fun withEngine(
  engine: PlayerEngine,
  body: suspend (ContractRecorder) -> Unit,
) {
  val recorder = ContractRecorder()
  val registration = engine.addListener(recorder)
  try {
    body(recorder)
  } finally {
    registration.cancel()
    engine.dispose()
  }
}

internal suspend fun awaitContract(
  description: String,
  timeout: Duration = CONTRACT_TIMEOUT,
  condition: () -> Boolean,
) {
  markStep(description)
  val deadline = TimeSource.Monotonic.markNow() + timeout
  while (!condition()) {
    if (deadline.hasPassedNow()) fail("Timed out after $timeout waiting for $description.${trail()}")
    delay(POLL_INTERVAL)
  }
}

internal suspend fun <T : Any> awaitStep(
  description: String,
  timeout: Duration = CONTRACT_TIMEOUT,
  block: suspend () -> T,
): T {
  markStep(description)
  return withTimeoutOrNull(timeout) { block() }
    ?: fail("Timed out after $timeout waiting for $description.${trail()}")
}

internal suspend fun markStep(description: String) {
  currentCoroutineContext().ensureActive()
  currentStep = description
  bodyStarted?.let { stepTrail = stepTrail + (it.elapsedNow() to description) }
}

internal suspend fun settle() {
  delay(SETTLE_INTERVAL)
}

internal suspend fun PlayerEngine.awaitComposition(
  composition: Composition,
  startAt: Duration? = null,
  playWhenReady: Boolean = false,
): SetCompositionResult =
  awaitStep("the engine to settle a composition") {
    suspendCancellableCoroutine { continuation ->
      val request = SetCompositionRequest(composition, startAt, playWhenReady)
      val handle =
        setComposition(request) { result ->
          if (continuation.isActive) continuation.resume(result)
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }
  }

internal suspend fun PreviewFrameReadback.awaitFrame(position: Duration): ReadbackFrame =
  awaitStep("a readback at $position") {
    suspendCancellableCoroutine { continuation ->
      val handle =
        requestFrame(position) { result ->
          if (continuation.isActive) {
            when (result) {
              is ReadbackResult.Success -> {
                continuation.resume(result.frame)
              }
              is ReadbackResult.Failure -> {
                continuation.resumeWithException(
                  AssertionError("Readback at $position failed: ${result.error.message}"),
                )
              }
            }
          }
        }
      continuation.invokeOnCancellation { handle.cancel() }
    }
  }

internal val CONTRACT_TIMEOUT: Duration = 20.seconds

private val POLL_INTERVAL: Duration = 5.milliseconds

private val SETTLE_INTERVAL: Duration = 250.milliseconds

private val PUMP_BUDGET: Duration = 3.minutes

private val CONTRACT_BODY_TIMEOUT: Duration = 60.seconds

private val WARM_UP_BUDGET: Duration = 3.minutes

private const val WARM_UP_STEP = "the simulator's media stack to warm up"
