package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files
import kotlin.test.Test

/**
 * Pins what counts as a removed released line, on dump strings and on filmstrip's own history since `0.1.0`.
 */
class AbiBaselineTest {
  @Test
  fun `a removed klib constructor is reported`() {
    val released = klib(CTOR_ONE, CTOR_TWO)

    removedLines(released, klib(CTOR_TWO)) shouldContainExactly listOf(CTOR_ONE)
  }

  @Test
  fun `a klib line that lost one default is reported`() {
    val released =
      klib("constructor <init>(kotlin/Int = ..., kotlin/Int = ...) // a/Box.<init>|<init>(kotlin.Int;kotlin.Int){}[0]")
    val current =
      klib("constructor <init>(kotlin/Int, kotlin/Int = ...) // a/Box.<init>|<init>(kotlin.Int;kotlin.Int){}[0]")

    removedLines(released, current).size shouldBe 1
  }

  @Test
  fun `a klib function that lost its default is reported`() {
    val released =
      klib("final fun a/sum(kotlin/Int, kotlin/Int = ...): kotlin/Int // a/sum|sum(kotlin.Int;kotlin.Int){}[0]")
    val current = klib("final fun a/sum(kotlin/Int, kotlin/Int): kotlin/Int // a/sum|sum(kotlin.Int;kotlin.Int){}[0]")

    removedLines(released, current).size shouldBe 1
  }

  @Test
  fun `an added line passes`() {
    removedLines(klib(CTOR_ONE), klib(CTOR_ONE, CTOR_TWO)).shouldBeEmpty()
    removedLines(
      jvm("a/Box" to listOf("public fun <init> (I)V")),
      jvm("a/Box" to listOf("public fun <init> (I)V", "public fun <init> (II)V")),
    ).shouldBeEmpty()
  }

  @Test
  fun `a jvm member is compared within its own class`() {
    val released = jvm("a/One" to listOf("public final fun getA ()I"), "a/Two" to listOf("public final fun getA ()I"))
    val current = jvm("a/One" to emptyList(), "a/Two" to listOf("public final fun getA ()I"))

    removedLines(released, current) shouldContainExactly listOf("a/One: public final fun getA ()I")
  }

  @Test
  fun `a jvm member kept hidden counts as present and a changed descriptor does not`() {
    val released = jvm("a/Box" to listOf("public fun <init> (I)V", "public static final fun sum (I)I"))
    val hidden =
      jvm("a/Box" to listOf("public synthetic fun <init> (I)V", "public static final synthetic fun sum (I)I"))
    val changed =
      jvm("a/Box" to listOf("public synthetic fun <init> (J)V", "public static final synthetic fun sum (I)I"))

    removedLines(released, hidden).shouldBeEmpty()
    removedLines(released, changed) shouldContainExactly listOf("a/Box: public fun <init> (I)V")
  }

  @Test
  fun `no released directory means nothing to compare`() {
    val root = Files.createTempDirectory("abi").toFile()
    File(root, "lib/api").mkdirs()
    File(root, "lib/api/lib.klib.api").writeText(klib(CTOR_ONE))

    releasedPairs(root).shouldBeEmpty()
    root.deleteRecursively()
  }

  @Test
  fun `a released dump pairs with the current one at the same path`() {
    val root = Files.createTempDirectory("abi").toFile()
    File(root, "lib/api/released/jvm").mkdirs()
    File(root, "lib/api/released/jvm/lib.api").writeText("")

    releasedPairs(root).single().second shouldBe File(root, "lib/api/jvm/lib.api")
    abiDumps(root).shouldBeEmpty()
    root.deleteRecursively()
  }

  @Test
  fun `the core klib dump since 0_1_0 lost a constructor of eleven classes and Bitrate's class line`() {
    val removed = removedLines(resource("core-0.1.0.klib.api"), resource("core-base.klib.api"))
    val constructors = removed.filter { it.startsWith("constructor") }.map(::klibOwner)

    constructors shouldContainAll
      listOf(
        "dev.jordond.filmstrip.capability/ParityNote",
        "dev.jordond.filmstrip.capability/VideoEncoderCapability",
        "dev.jordond.filmstrip.edit/Clip",
        "dev.jordond.filmstrip.edit/Composition",
        "dev.jordond.filmstrip.edit/Track",
        "dev.jordond.filmstrip.effect/EffectResolution.Unsupported",
        "dev.jordond.filmstrip.export/ExportSpec",
        "dev.jordond.filmstrip.export/OutputFormat",
        "dev.jordond.filmstrip/FilmstripError.PlatformEffectAsymmetry",
        "dev.jordond.filmstrip/FilmstripError.UnpreviewableEffect",
        "dev.jordond.filmstrip/FilmstripError.UnsupportedEffect",
      )
    removed.map { it.substringAfter(" // ") } shouldContain "dev.jordond.filmstrip.codec/Bitrate|null[0]"
  }

  @Test
  fun `the core jvm dump since 0_1_0 lost AuxInput's constructors`() {
    val removed = removedLines(resource("core-0.1.0.auxinput.jvm.api"), resource("core-base.auxinput.jvm.api"))

    removed.size shouldBe 2
    removed.forEach { it.substringBefore(": ") shouldBe "dev/jordond/filmstrip/effect/AuxInput" }
  }

  private fun resource(name: String): String =
    requireNotNull(javaClass.getResource("/abi/$name")) { "missing test resource $name" }.readText()

  private fun klib(vararg lines: String): String =
    buildString {
      appendLine("// Klib ABI Dump")
      appendLine("// Targets: [js]")
      lines.forEach { appendLine("    $it") }
    }

  private fun jvm(vararg classes: Pair<String, List<String>>): String =
    buildString {
      classes.forEach { (name, members) ->
        appendLine("public final class $name {")
        members.forEach { appendLine("\t$it") }
        appendLine("}")
        appendLine()
      }
    }

  private companion object {
    const val CTOR_ONE = "constructor <init>(kotlin/Int) // a/Box.<init>|<init>(kotlin.Int){}[0]"
    const val CTOR_TWO = "constructor <init>(kotlin/Long) // a/Box.<init>|<init>(kotlin.Long){}[0]"
  }
}
