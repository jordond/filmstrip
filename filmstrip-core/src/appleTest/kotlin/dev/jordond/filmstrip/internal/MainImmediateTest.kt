package dev.jordond.filmstrip.internal

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test

class MainImmediateTest {
  @Test
  fun theImmediateMainDispatcherRunsInlineOnTheMainThread() {
    Dispatchers.Main.immediate.isDispatchNeeded(EmptyCoroutineContext) shouldBe false
  }
}
