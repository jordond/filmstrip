package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Pins the three shape rules against dump text, most of it cut from filmstrip's own dumps.
 */
class AbiShapeTest {
  @Test
  fun `a defaulted public constructor passes the stub rule`() {
    val plain =
      jvm(
        "a/Plain",
        "public fun <init> (II)V",
        "public synthetic fun <init> (IIILkotlin/jvm/internal/DefaultConstructorMarker;)V",
      )
    val valued =
      jvm(
        "a/Valued",
        "public synthetic fun <init> (JIILkotlin/jvm/internal/DefaultConstructorMarker;)V",
        "public synthetic fun <init> (JILkotlin/jvm/internal/DefaultConstructorMarker;)V",
      )

    defaultStubsWithoutSibling(plain + valued).shouldBeEmpty()
  }

  @Test
  fun `a lone default stub fails and names its class`() {
    val dump =
      jvm(
        "dev/jordond/filmstrip/export/ExportPlan",
        "public synthetic fun <init> (Ldev/jordond/filmstrip/export/ExportPath;Ldev/jordond/filmstrip/export/" +
          "OutputFormat;Ljava/util/List;Ldev/jordond/filmstrip/export/ExportEstimate;Ldev/jordond/filmstrip/" +
          "capability/EffectParity;JLjava/util/List;Ljava/util/List;Ldev/jordond/filmstrip/edit/Composition;Ldev/" +
          "jordond/filmstrip/export/ExportSpec;Ljava/util/List;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
      ) +
        jvm(
          "dev/jordond/filmstrip/player/PlayerState",
          "public synthetic fun <init> (Ldev/jordond/filmstrip/player/PlaybackStatus;ZZZLkotlin/time/Duration;" +
            "Ljava/lang/Float;ILkotlin/jvm/internal/DefaultConstructorMarker;)V",
        )

    defaultStubsWithoutSibling(dump) shouldContainExactly
      listOf("dev/jordond/filmstrip/export/ExportPlan", "dev/jordond/filmstrip/player/PlayerState")
  }

  @Test
  fun `a gated constructor with a value class and no default leaves no line and passes`() {
    val dump =
      jvm(
        "dev/jordond/filmstrip/player/ReadbackFrame",
        "public final fun getHeight ()I",
        "public final fun getWidth ()I",
      )

    defaultStubsWithoutSibling(dump).shouldBeEmpty()
  }

  @Test
  fun `a named look-alike is not reported`() {
    val dump = jvm("a/Timed", "public synthetic fun <init> (JILkotlin/jvm/internal/DefaultConstructorMarker;)V")

    abiShapeViolations(dump, emptyMap(), emptySet()).size shouldBe 1
    abiShapeViolations(dump, emptyMap(), setOf("a/Timed")).shouldBeEmpty()
  }

  @Test
  fun `a class with component1 and copy is a data class in either dump`() {
    val jvmDump =
      jvm(
        "a/Data",
        "public fun <init> (I)V",
        "public final fun component1 ()I",
        "public final fun copy (I)La/Data;",
        "public final fun getA ()I",
      ) +
        jvm("a/Poko", "public fun <init> (I)V", "public final fun getA ()I", "public fun equals (Ljava/lang/Object;)Z")
    val klibDump =
      """
      // Klib ABI Dump
      final class a/Data { // a/Data|null[0]
          constructor <init>(kotlin/Int) // a/Data.<init>|<init>(kotlin.Int){}[0]
          final fun component1(): kotlin/Int // a/Data.component1|component1(){}[0]
          final fun copy(kotlin/Int = ...): a/Data // a/Data.copy|copy(kotlin.Int){}[0]
      }
      final class a/Poko { // a/Poko|null[0]
          constructor <init>(kotlin/Int) // a/Poko.<init>|<init>(kotlin.Int){}[0]
      }
      """.trimIndent()

    dataClasses(jvmDump) shouldContainExactly listOf("a/Data")
    dataClasses(
      jvm(
        "a/Timed",
        "public final fun component1-UwyO8pc ()J",
        "public final fun copy-LRDsOJo (J)La/Timed;",
      ),
    ) shouldContainExactly listOf("a/Timed")
    dataClasses(klibDump) shouldContainExactly listOf("a/Data")
  }

  @Test
  fun `a class with copies fails for each getter with no copy until it is computed`() {
    val dump =
      jvm(
        "a/Copied",
        "public final fun getA ()I",
        "public final fun getB-UwyO8pc ()J",
        "public final fun withA (I)La/Copied;",
      ) + jvm("a/Plain", "public final fun getA ()I")

    missingCopies(dump, emptyMap()) shouldBe mapOf("a/Copied" to listOf("b"))
    missingCopies(dump, mapOf("a/Copied" to setOf("b"))) shouldBe emptyMap()
  }

  @Test
  fun `a mangled copy counts for its getter`() {
    val dump =
      jvm(
        "a/Timed",
        "public final fun getStart-UwyO8pc ()J",
        "public final fun withStart-LRDsOJo (J)La/Timed;",
      )

    missingCopies(dump, emptyMap()) shouldBe emptyMap()
  }

  private fun jvm(
    name: String,
    vararg members: String,
  ): String =
    buildString {
      appendLine("public final class $name {")
      members.forEach { appendLine("\t$it") }
      appendLine("}")
      appendLine()
    }
}
