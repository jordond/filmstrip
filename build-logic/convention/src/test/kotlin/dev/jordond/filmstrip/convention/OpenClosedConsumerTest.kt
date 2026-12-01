package dev.jordond.filmstrip.convention

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test

/**
 * Builds a two-module Kotlin project on JVM and JS to show what the hidden arm does to a consumer.
 *
 * The library declares a sealed class set and a data object set, each with an `Unlisted` arm behind an error-level
 * opt-in, and matches both with no `else`. The consumer has no opt-in. Its `when` with no `else` fails as not
 * exhaustive, one naming `Unlisted` fails on the opt-in, and one with an `else` builds.
 */
class OpenClosedConsumerTest {
  private val project: File = Files.createTempDirectory("open-closed-consumer").toFile()

  @AfterTest
  fun cleanUp() {
    project.deleteRecursively()
  }

  @Test
  fun `a consumer when with no else is not exhaustive on JVM and JS`() {
    val output =
      build(
        """
        fun shape(shape: Shape): Int = when (shape) {
          is Shape.Square -> 1
          is Shape.Circle -> 2
        }

        fun codec(codec: Codec): Int = when (codec) {
          Codec.H264 -> 1
          Codec.Hevc -> 2
        }
        """,
      ).buildAndFail()

    output.shouldFail("compileKotlinJvm")
    output.shouldFail("compileKotlinJs")
    output.output shouldContain "'when' expression must be exhaustive"
  }

  @Test
  fun `a consumer naming the hidden arm fails on the opt-in`() {
    val output =
      build(
        """
        fun codec(codec: Codec): Int = when (codec) {
          Codec.H264 -> 1
          Codec.Hevc -> 2
          Codec.Unlisted -> 3
        }
        """,
      ).buildAndFail()

    output.shouldFail("compileKotlinJvm")
    output.shouldFail("compileKotlinJs")
    output.output shouldContain "needs opt-in"
  }

  @Test
  fun `a consumer when with an else builds, and the library matches every arm with none`() {
    val output =
      build(
        """
        fun shape(shape: Shape): Int = when (shape) {
          is Shape.Square -> 1
          else -> 0
        }

        fun codec(codec: Codec): Int = when (codec) {
          Codec.H264 -> 1
          else -> 0
        }
        """,
      ).build()

    output.task(":app:compileKotlinJvm")?.outcome shouldBe TaskOutcome.SUCCESS
    output.task(":app:compileKotlinJs")?.outcome shouldBe TaskOutcome.SUCCESS
    output.output shouldNotContain "must be exhaustive"
  }

  private fun BuildResult.shouldFail(task: String) {
    task(":app:$task")?.outcome shouldBe TaskOutcome.FAILED
  }

  private fun build(consumer: String): GradleRunner {
    project.resolve("settings.gradle").writeText("rootProject.name = 'consumer'\ninclude 'lib', 'app'\n")
    module("lib", dependency = "")
    module("app", dependency = "commonMain.dependencies { implementation(project(':lib')) }")
    source(
      "lib",
      """
      @RequiresOptIn(level = RequiresOptIn.Level.ERROR)
      annotation class Hidden

      sealed interface Shape {
        class Square : Shape
        class Circle : Shape

        @Hidden
        class Unlisted private constructor() : Shape
      }

      sealed interface Codec {
        data object H264 : Codec
        data object Hevc : Codec

        @Hidden
        data object Unlisted : Codec
      }

      @OptIn(Hidden::class)
      fun libraryShape(shape: Shape): Int = when (shape) {
        is Shape.Square -> 1
        is Shape.Circle -> 2
        is Shape.Unlisted -> error("unlisted")
      }

      @OptIn(Hidden::class)
      fun libraryCodec(codec: Codec): Int = when (codec) {
        Codec.H264 -> 1
        Codec.Hevc -> 2
        Codec.Unlisted -> error("unlisted")
      }
      """,
    )
    source("app", consumer)
    return GradleRunner
      .create()
      .withProjectDir(project)
      .withPluginClasspath()
      .withArguments("--continue", ":app:compileKotlinJvm", ":app:compileKotlinJs")
  }

  private fun module(
    name: String,
    dependency: String,
  ) {
    project.resolve(name).mkdirs()
    project.resolve("$name/build.gradle").writeText(
      """
      plugins { id 'org.jetbrains.kotlin.multiplatform' }
      repositories { mavenCentral() }
      kotlin {
        jvm()
        js { nodejs() }
        sourceSets { $dependency }
      }
      """.trimIndent(),
    )
  }

  private fun source(
    module: String,
    code: String,
  ) {
    project.resolve("$module/src/commonMain/kotlin/Code.kt").apply { parentFile.mkdirs() }.writeText(code.trimIndent())
  }
}
