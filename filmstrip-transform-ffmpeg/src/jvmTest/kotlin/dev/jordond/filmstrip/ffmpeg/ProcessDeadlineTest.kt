package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessRunner
import dev.jordond.filmstrip.ffmpeg.internal.process.TIMED_OUT
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class ProcessDeadlineTest {
  private val directory = Files.createTempDirectory("filmstrip-process-deadline").toFile()
  private val pidFile = File(directory, "child.pid")
  private val runner = ProcessRunner(stopGrace = GRACE)

  @AfterTest
  fun clean() {
    directory.deleteRecursively()
  }

  @Test
  fun `a child that ignores q is terminated once its grace has passed`() =
    runTest(timeout = TEST_TIMEOUT) {
      val started = TimeSource.Monotonic.markNow()

      val output = runner.capture(listOf(script("exec sleep 30").path), DEADLINE)

      output.exitCode shouldBe TIMED_OUT
      started.elapsedNow() shouldBeGreaterThanOrEqualTo (DEADLINE + GRACE)
      childIsGone()
    }

  @Test
  fun `a child that answers q is not held for the grace`() =
    runTest(timeout = TEST_TIMEOUT) {
      val started = TimeSource.Monotonic.markNow()

      val code = runner.run(listOf(script("read line; exit 0").path), DEADLINE, onStdout = {}, onStderr = {})

      code shouldBe TIMED_OUT
      started.elapsedNow() shouldBeLessThan (DEADLINE + GRACE)
      childIsGone()
    }

  @Test
  fun `a child whose own child holds its pipes is stopped with it`() =
    runTest(timeout = TEST_TIMEOUT) {
      val grandchild = File(directory, "grandchild.pid")
      val started = TimeSource.Monotonic.markNow()

      val output =
        runner.capture(listOf(script("sh -c 'echo $$ > \"${grandchild.path}\"; exec sleep 30'; true").path), DEADLINE)

      output.exitCode shouldBe TIMED_OUT
      started.elapsedNow() shouldBeLessThan HELD_PIPES_BOUND
      childIsGone()
      isGone(grandchild)
    }

  @Test
  fun `a child that finishes inside its deadline keeps its exit code and output`() =
    runTest(timeout = TEST_TIMEOUT) {
      val output = runner.capture(listOf(script("echo listed; exit 3").path), DEADLINE)

      output.exitCode shouldBe 3
      output.timedOut shouldBe false
      output.stdout.trim() shouldBe "listed"
    }

  @Test
  fun `a cancelled child is stopped rather than waited for`() =
    runBlocking<Unit> {
      val job =
        launch(Dispatchers.IO) {
          runner.run(listOf(script("exec sleep 30").path), Duration.INFINITE, onStdout = {}, onStderr = {})
        }
      withTimeout(HELD_PIPES_BOUND) { while (!pidFile.isFile || pidFile.length() == 0L) delay(10) }
      val started = TimeSource.Monotonic.markNow()

      job.cancelAndJoin()

      started.elapsedNow() shouldBeLessThan HELD_PIPES_BOUND
      childIsGone()
    }

  private fun script(body: String): File =
    File(directory, "child").apply {
      writeText("#!/bin/sh\necho $$ > '${pidFile.path}'\n$body\n")
      setExecutable(true)
    }

  private fun childIsGone() = isGone(pidFile)

  private fun isGone(pidFile: File) {
    val pid = pidFile.readText().trim().toLong()
    ProcessHandle.of(pid).map { it.isAlive }.orElse(false) shouldBe false
  }

  private companion object {
    val DEADLINE = 300.milliseconds
    val GRACE = 500.milliseconds
    val TEST_TIMEOUT = 20.seconds

    val HELD_PIPES_BOUND = 5.seconds
  }
}
