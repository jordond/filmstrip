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
 * Builds a two-module Kotlin project on JVM and JS to show what the open shape does to a consumer.
 *
 * The library declares a class set and a data object set as interfaces marked with a subclass opt-in. Each declares
 * an abstract `arm()` behind an error-level opt-in that its members override to return their own arm of a separate
 * sealed view, and the library matches both views with no `else`. The consumer has no opt-in. Its `when` expression
 * with no `else` fails as not exhaustive, implementing a set or calling `arm()` fails on the opt-in, and one with an
 * `else` that builds members by their nested names and reads them back through inferred types as the set builds.
 */
class OpenClosedConsumerTest {
  private val project: File = Files.createTempDirectory("open-closed-consumer").toFile()

  @AfterTest
  fun cleanUp() {
    project.deleteRecursively()
  }

  @Test
  fun `a consumer when expression with no else is not exhaustive on JVM and JS`() {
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
  fun `a consumer implementing a set fails on the subclass opt-in`() {
    val output = build("class Mine : Codec").buildAndFail()

    output.shouldFail("compileKotlinJvm")
    output.shouldFail("compileKotlinJs")
    output.output shouldContain "requires opt-in to be implemented"
  }

  @Test
  fun `a consumer reading the view fails on the opt-in`() {
    val output = build("fun view(codec: Codec) = codec.arm()").buildAndFail()

    output.shouldFail("compileKotlinJvm")
    output.shouldFail("compileKotlinJs")
    output.output shouldContain "needs opt-in"
  }

  @Test
  fun `a consumer when with an else builds members by name, and the library matches every member with none`() {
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

        val built: List<Any> = listOf(Shape.Square(), Codec.Hevc)
        val shapes = listOf(Shape.Square(), Shape.Circle())
        val codecs = listOf("a" to Codec.H264, "b" to Codec.Hevc)
        val firstShape: Shape = shapes.first()
        val firstCodec: Codec = codecs.first().second

        fun pick(hevc: Boolean) = if (hevc) Codec.Hevc else Codec.H264

        val picked: Codec = pick(true)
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
      @file:OptIn(Hidden::class)

      @RequiresOptIn(level = RequiresOptIn.Level.ERROR)
      annotation class Hidden

      @SubclassOptInRequired(Hidden::class)
      interface Shape {
        @Hidden
        fun arm(): ShapeArm

        class Square : Shape {
          @Hidden
          override fun arm(): ShapeArm = ShapeArm.Square(this)
        }

        class Circle : Shape {
          @Hidden
          override fun arm(): ShapeArm = ShapeArm.Circle(this)
        }
      }

      @Hidden
      sealed interface ShapeArm {
        class Square(val source: Shape.Square) : ShapeArm
        class Circle(val source: Shape.Circle) : ShapeArm
      }

      @SubclassOptInRequired(Hidden::class)
      interface Codec {
        @Hidden
        fun arm(): CodecArm

        data object H264 : Codec {
          @Hidden
          override fun arm(): CodecArm = CodecArm.H264
        }

        data object Hevc : Codec {
          @Hidden
          override fun arm(): CodecArm = CodecArm.Hevc
        }
      }

      @Hidden
      sealed interface CodecArm {
        data object H264 : CodecArm
        data object Hevc : CodecArm
      }

      fun libraryShape(shape: Shape): Int = when (shape.arm()) {
        is ShapeArm.Square -> 1
        is ShapeArm.Circle -> 2
      }

      fun libraryCodec(codec: Codec): Int = when (codec.arm()) {
        CodecArm.H264 -> 1
        CodecArm.Hevc -> 2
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
