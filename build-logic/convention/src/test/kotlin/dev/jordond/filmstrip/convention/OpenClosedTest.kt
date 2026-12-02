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

  private val marker = "@SubclassOptInRequired(InternalFilmstripApi::class)"

  private val openPlain =
    "$openDoc\n" +
      """
      $marker
      public interface Feature {
        /**
         * One feature.
         * Of two.
         */
        public data object Seek : Feature
      }
      """.trimIndent()

  private val openViewed =
    "$openDoc\n" +
      """
      $marker
      public interface Codec {
        @InternalFilmstripApi
        @HiddenFromObjC
        public fun arm(): CodecArm

        public data object H264 : Codec {
          @InternalFilmstripApi
          @HiddenFromObjC
          override fun arm(): CodecArm = CodecArm.H264
        }

        public data class Custom(
          public val name: String,
        ) : Codec {
          @InternalFilmstripApi
          @HiddenFromObjC
          override fun arm(): CodecArm = CodecArm.Custom(this)
        }
      }

      @InternalFilmstripApi
      public sealed interface CodecArm {
        @InternalFilmstripApi
        public data object H264 : CodecArm

        @InternalFilmstripApi
        public class Custom(
          public val source: Codec.Custom,
        ) : CodecArm
      }
      """.trimIndent()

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
  fun `an open interface passes, the sentence wrapped over two lines`() {
    openClosedViolations(openPlain).shouldBeEmpty()
  }

  @Test
  fun `an open interface with its view and arm function passes`() {
    openClosedViolations(openViewed).shouldBeEmpty()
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
  fun `a plain interface with no sentence is not a set`() {
    openClosedViolations("public interface Engine {\n  public fun run()\n}\n").shouldBeEmpty()
  }

  @Test
  fun `a type with both sentences fails`() {
    val doc = "/**\n * $CLOSED_SENTENCE\n * $OPEN_SENTENCE\n */"
    openClosedViolations("$doc\npublic sealed interface Shape\n")
      .shouldHaveSingleElement("5: Shape carries both the open and the closed sentence")
  }

  @Test
  fun `an open enum fails`() {
    openClosedViolations("$openDoc\npublic enum class Codec { H264 }\n").single() shouldContain
      "Codec is an enum labelled open"
  }

  @Test
  fun `an open sealed type fails`() {
    openClosedViolations(openPlain.replace("public interface", "public sealed interface")).single() shouldContain
      "Feature is labelled open and sealed"
  }

  @Test
  fun `an open class fails`() {
    openClosedViolations("$openDoc\n$marker\npublic abstract class Feature\n").single() shouldContain
      "Feature is labelled open and is not an interface"
  }

  @Test
  fun `an open interface without the subclass marker fails`() {
    openClosedViolations(openPlain.replace("$marker\n", "")).single() shouldContain
      "Feature is labelled open without @SubclassOptInRequired(InternalFilmstripApi::class)"
  }

  @Test
  fun `a closed interface that is not sealed fails`() {
    openClosedViolations("$closedDoc\npublic interface Shape\n").single() shouldContain
      "Shape is labelled closed and is neither an enum nor sealed"
  }

  @Test
  fun `an Unlisted declaration fails wherever it is`() {
    val source =
      "$closedDoc\npublic sealed interface Codec {\n  @InternalFilmstripApi\n  public data object Unlisted : Codec\n}\n"
    openClosedViolations(source).single() shouldBe "8: Unlisted is not an open set's shape"
  }

  @Test
  fun `a view that is not internal fails`() {
    openClosedViolations(openViewed.replaceFirst("@InternalFilmstripApi\npublic sealed", "public sealed")) shouldBe
      listOf(
        "28: CodecArm is not marked @InternalFilmstripApi",
        "28: CodecArm carries neither the open nor the closed sentence",
      )
  }

  @Test
  fun `a view declared outside its type's file fails`() {
    val source = openViewed.substringBefore("\n\n@InternalFilmstripApi\npublic sealed interface CodecArm")
    openClosedViolations(source).single() shouldBe "8: Codec declares arm() but CodecArm is not in its file"
  }

  @Test
  fun `a view that is not sealed fails`() {
    openClosedViolations(openViewed.replace("public sealed interface CodecArm", "public interface CodecArm"))
      .single() shouldBe "29: CodecArm is not a sealed interface"
  }

  @Test
  fun `a view with a supertype fails`() {
    openClosedViolations(openViewed.replace("interface CodecArm {", "interface CodecArm : Codec {"))
      .single() shouldBe "29: CodecArm has a supertype, which leaks it into a consumer's inferred types"
  }

  @Test
  fun `a type without its abstract arm fails`() {
    val source = openViewed.replace("  @InternalFilmstripApi\n  @HiddenFromObjC\n  public fun arm(): CodecArm\n\n", "")
    openClosedViolations(source).single() shouldBe "8: Codec declares no abstract fun arm(): CodecArm"
  }

  @Test
  fun `an arm with a body in the type fails`() {
    val source = openViewed.replace("  public fun arm(): CodecArm\n", "  public fun arm(): CodecArm = TODO()\n")
    openClosedViolations(source).single() shouldBe "8: Codec declares no abstract fun arm(): CodecArm"
  }

  @Test
  fun `an abstract arm not hidden from Objective-C fails`() {
    val source = openViewed.replace("  @HiddenFromObjC\n  public fun arm()", "  public fun arm()")
    openClosedViolations(source).single() shouldBe "10: Codec.arm() is not marked @HiddenFromObjC"
  }

  @Test
  fun `a member that does not override arm fails, a multi-line constructor included`() {
    val source =
      openViewed.replace(
        ") : Codec {\n    @InternalFilmstripApi\n    @HiddenFromObjC\n    override fun arm(): CodecArm = " +
          "CodecArm.Custom(this)\n  }",
        ") : Codec",
      )
    openClosedViolations(source).single() shouldBe "19: Codec.Custom does not override arm()"
  }

  @Test
  fun `an override that is not internal fails`() {
    val source =
      openViewed.replace(
        "    @InternalFilmstripApi\n    @HiddenFromObjC\n    override fun arm(): CodecArm = CodecArm.H264",
        "    @HiddenFromObjC\n    override fun arm(): CodecArm = CodecArm.H264",
      )
    openClosedViolations(source).single() shouldBe "15: Codec.H264.arm() is not marked @InternalFilmstripApi"
  }

  @Test
  fun `an override returning another arm fails`() {
    val source = openViewed.replace("= CodecArm.H264", "= CodecArm.Custom(Custom(\"\"))")
    openClosedViolations(source).single() shouldBe "13: Codec.H264 does not return CodecArm.H264 from arm()"
  }

  @Test
  fun `a member implementing the view fails`() {
    openClosedViolations(openViewed.replace("object H264 : Codec {", "object H264 : Codec, CodecArm {"))
      .single() shouldBe "13: Codec.H264 implements CodecArm, override arm() instead"
  }

  @Test
  fun `an arm that is not internal fails`() {
    val source =
      openViewed.replace(
        "  @InternalFilmstripApi\n  public data object H264 : CodecArm",
        "  public data object H264 : CodecArm",
      )
    openClosedViolations(source).single() shouldBe "30: CodecArm.H264 is not marked @InternalFilmstripApi"
  }

  @Test
  fun `members and arms are mirrored by name`() {
    openClosedViolations(
      openViewed.replace("public class Custom(\n    public val source", "public class Path(\n    public val source"),
    ) shouldBe
      listOf(
        "19: Codec.Custom has no arm in CodecArm",
        "34: CodecArm.Path has no member in Codec",
      )
  }

  @Test
  fun `arm declared as an extension fails`() {
    val source = "$openViewed\n\n@InternalFilmstripApi\npublic fun Codec.arm(): CodecArm = TODO()\n"
    openClosedViolations(source).single() shouldBe
      "40: Codec.arm is an extension, declare an abstract fun arm() in Codec"
  }

  @Test
  fun `views are read with the members that implement them`() {
    viewsIn(openViewed).shouldHaveSingleElement(OpenView("Codec", setOf("H264", "Custom")))
    viewsIn(openPlain).shouldBeEmpty()
  }

  @Test
  fun `a when naming a viewed member fails, one naming its arm passes`() {
    val views = mapOf("Codec" to setOf("H264", "Custom"))
    val source =
      """
      import dev.jordond.filmstrip.codec.Codec.Custom

      fun a(c: Codec) = when (c) {
        Codec.Other -> 1
        dev.jordond.filmstrip.codec.Codec.H264,
        Codec.Other -> 2
        else -> 0
      }

      fun b(c: Codec) = when (c) {
        is Custom -> c.name
        else -> ""
      }

      fun d(c: Codec) = when (val a = c.arm()) {
        CodecArm.H264 -> 1
        is CodecArm.Custom -> when (x) {
          is Custom -> 2
          else -> 3
        }
      }

      fun Codec.f() = when (arm()) {
        CodecArm.H264 -> 1
      }

      fun e(c: Codec) = when (mode) {
        Mode.A -> Codec.H264
        else -> listOf(1).map { it -> Codec.H264 }
      }
      """.trimIndent()
    unviewedDispatches(source, views) shouldBe
      listOf(
        "3: when names Codec.H264, switch on .arm() and name CodecArm.H264",
        "10: when names Codec.Custom, switch on .arm() and name CodecArm.Custom",
        "17: when names Codec.Custom, switch on .arm() and name CodecArm.Custom",
      )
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
    project.resolve("src/commonMain/kotlin/Fine.kt").writeText(openViewed + "\n")
    project.resolve("src/jvmMain/kotlin/Reads.kt").apply { parentFile.mkdirs() }.writeText(
      "val a = 1\nval b = content == TrackContent.Audio\nval c = when (codec) {\n  Codec.H264 -> 1\n  else -> 0\n}\n",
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
    output shouldContain "Reads.kt:3: when names Codec.H264, switch on .arm() and name CodecArm.H264"
    output shouldNotContain "Fine.kt"
    output shouldNotContain "Ignored.kt"
    project.deleteRecursively()
  }
}
