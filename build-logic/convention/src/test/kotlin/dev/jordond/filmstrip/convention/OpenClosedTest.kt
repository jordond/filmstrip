package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSingleElement
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.gradle.testkit.runner.GradleRunner
import java.nio.file.Files
import kotlin.test.Test

/**
 * Runs [openClosedViolations] over one fixture per way a label can be wrong and one passing fixture of each kind, then
 * runs `checkOpenClosed` on a stub module to read the file:line it fails with.
 */
class OpenClosedTest {
  private val closedDoc = "/**\n * A set.\n *\n * $CLOSED_SENTENCE\n */"
  private val openDoc =
    listOf(
      "/**",
      " * A set.",
      " *",
      " * The set is open and grows in minor versions, so a `when` over it",
      " * needs an `else`.",
      " */",
    ).joinToString("\n")

  private val openSealed =
    "$openDoc\n" +
      """
      public sealed interface Codec {
        /**
         * One codec.
         * Of two.
         */
        public data object H264 : Codec

        @InternalFilmstripApi
        public data object Unlisted : Codec
      }
      """.trimIndent()

  private fun withArm(
    doc: String,
    name: String,
  ): String =
    "$doc\npublic sealed interface $name {\n  @InternalFilmstripApi\n  public data object Unlisted : $name\n}\n"

  @Test
  fun `a closed enum passes`() {
    openClosedViolations("$closedDoc\npublic enum class Corner {\n  Top,\n  Bottom,\n}\n").shouldBeEmpty()
  }

  @Test
  fun `a closed sealed class passes`() {
    val source =
      "$closedDoc\n" +
        """
        public sealed class Result {
          public class Success(
            public val value: Int,
          ) : Result()

          public data object Failure : Result()
        }
        """.trimIndent()
    openClosedViolations(source).shouldBeEmpty()
  }

  @Test
  fun `an open sealed interface with its marked arm passes, the sentence wrapped over two lines`() {
    openClosedViolations(openSealed).shouldBeEmpty()
  }

  @Test
  fun `a type with no sentence fails`() {
    openClosedViolations("/**\n * A set.\n * Of things.\n */\npublic enum class Corner { Top }\n")
      .shouldHaveSingleElement("5: Corner carries neither the open nor the closed sentence")
  }

  @Test
  fun `a type with no KDoc fails`() {
    openClosedViolations("public sealed interface Shape\n")
      .shouldHaveSingleElement("1: Shape carries neither the open nor the closed sentence")
  }

  @Test
  fun `a type with both sentences fails`() {
    val doc = "/**\n * $CLOSED_SENTENCE\n * $OPEN_SENTENCE\n */"
    openClosedViolations(withArm(doc, "Shape"))
      .shouldHaveSingleElement("5: Shape carries both the open and the closed sentence")
  }

  @Test
  fun `an open enum fails`() {
    openClosedViolations("$openDoc\npublic enum class Codec { H264 }\n").single() shouldContain
      "Codec is an enum labelled open"
  }

  @Test
  fun `an open sealed type without the arm fails`() {
    openClosedViolations("$openDoc\npublic sealed interface Codec {\n  public data object H264 : Codec\n}\n")
      .single() shouldContain "Codec is labelled open and declares no Unlisted"
  }

  @Test
  fun `a closed sealed type with the arm fails`() {
    openClosedViolations(withArm(closedDoc, "Codec")).single() shouldContain
      "Codec is labelled closed and declares Unlisted"
  }

  @Test
  fun `an arm without the marker fails`() {
    openClosedViolations(openSealed.replace("@InternalFilmstripApi\n", ""))
      .single() shouldContain "Codec declares Unlisted without @InternalFilmstripApi"
  }

  @Test
  fun `a nested enum is checked on its own`() {
    val source =
      "$closedDoc\n" +
        """
        public sealed interface Error {
          public class Failed(
            public val reason: Reason,
          ) : Error {
            /**
             * Why it failed.
             * Two lines.
             */
            public enum class Reason { Disk }
          }
        }
        """.trimIndent()
    openClosedViolations(source).single() shouldContain "Reason carries neither"
  }

  @Test
  fun `internal, local and non-public types are skipped`() {
    val source =
      """
      @InternalFilmstripApi
      public sealed interface Hidden {
        public enum class Inside { A }
      }

      internal enum class Mode { A }

      private sealed interface Step

      public fun f() {
        val x = "public enum class Fake { }"
      }

      /**
       * A thing.
       * Two lines.
       */
      @Poko
      public class Holder
        @InternalFilmstripApi
        constructor(
          public val a: Int,
        )
      """.trimIndent()
    openClosedViolations(source).shouldBeEmpty()
  }

  @Test
  fun `a declaration with no body does not take the next body`() {
    val source =
      "$closedDoc\n" +
        """
        public sealed interface Shape

        public data object Square : Shape

        public class Box {
          public enum class Side { Left }
        }
        """.trimIndent()
    openClosedViolations(source) shouldHaveSize 1
    openClosedViolations(source).single() shouldBe "11: Side carries neither the open nor the closed sentence"
  }

  @Test
  fun `a TrackContent equality fails either way round, and a comment or string does not`() {
    val source =
      """
      val a = track.content != TrackContent.Audio
      val b = TrackContent.Video == content
      // content == TrackContent.Audio
      val c = "content == TrackContent.Audio"
      val d = track.content.carriesVideo
      """.trimIndent()
    trackContentEqualities(source) shouldBe
      listOf(
        "1: compares a TrackContent by equality, read carriesAudio or carriesVideo",
        "2: compares a TrackContent by equality, read carriesAudio or carriesVideo",
      )
  }

  @Test
  fun `the task names the file and line of a wrong label`() {
    val project = Files.createTempDirectory("open-closed-project").toFile()
    project.resolve("settings.gradle").writeText("rootProject.name = 'stub'\n")
    project.resolve("build.gradle").writeText(
      """
      plugins {
        id 'base'
        id 'filmstrip.root' apply false
      }
      dev.jordond.filmstrip.convention.OpenClosedTaskKt.configureOpenClosedCheck(project)
      """.trimIndent(),
    )
    project.resolve("src/commonMain/kotlin/Codec.kt").apply { parentFile.mkdirs() }.writeText(
      "$openDoc\npublic enum class Codec { H264 }\n",
    )
    project.resolve("src/commonMain/kotlin/Fine.kt").writeText(openSealed + "\n")
    project.resolve("src/jvmMain/kotlin/Reads.kt").apply { parentFile.mkdirs() }.writeText(
      "val a = 1\nval b = content == TrackContent.Audio\n",
    )
    project.resolve("src/commonTest/kotlin/Ignored.kt").apply { parentFile.mkdirs() }.writeText(
      "public enum class Ignored { A }\n",
    )

    val output =
      GradleRunner
        .create()
        .withProjectDir(project)
        .withPluginClasspath()
        .withArguments("checkOpenClosed")
        .buildAndFail()
        .output

    output shouldContain "Codec.kt:7: Codec is an enum labelled open"
    output shouldContain "Reads.kt:2: compares a TrackContent by equality"
    output shouldNotContain "Fine.kt"
    output shouldNotContain "Ignored.kt"
    project.deleteRecursively()
  }
}
