package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.test.Test

class CommentRatchetTest {
  private fun kotlin(text: String) = sourceComments(text.trimIndent(), CommentLanguage.Kotlin)

  private fun banned(
    text: String,
    path: String = "filmstrip-core/src/commonMain/kotlin/A.kt",
    published: Boolean = true,
  ) = bannedComments(path, text.trimIndent(), published).map { it.firstLine }

  @Test
  fun `line block and doc comments are told apart`() {
    val comments =
      kotlin(
        """
        // line
        /* block */
        /** doc */
        /**/
        val x = 1 // trailing
        """,
      )
    comments.map { it.kind } shouldContainExactly
      listOf(
        SourceComment.Kind.Line,
        SourceComment.Kind.Block,
        SourceComment.Kind.Doc,
        SourceComment.Kind.Block,
        SourceComment.Kind.Line,
      )
  }

  @Test
  fun `comment markers inside strings are not comments`() {
    kotlin(
      """
      val a = "http://example.com /* not */"
      val b = '/'
      val c = "${'$'}{ "//" } still a string"
      val d = ${"\"\"\""}
        // a GLSL comment
        /* another */
      ${"\"\"\""}
      """,
    ).shouldBeEmpty()
  }

  @Test
  fun `a template expression closes before the comment after the string`() {
    kotlin("val a = \"x\${f(\"}\")}y\" // real").map { it.text } shouldContainExactly listOf("// real")
  }

  @Test
  fun `kotlin block comments nest and span lines`() {
    val comment =
      kotlin(
        """
        /* outer
           /* inner */
           still outer */
        val x = 1
        """,
      ).single()
    comment.firstLine shouldBe 1
    comment.lastLine shouldBe 3
  }

  @Test
  fun `typescript block comments do not nest`() {
    sourceComments("/* a /* b */ const x = 1", CommentLanguage.TypeScript).single().text shouldBe "/* a /* b */"
  }

  @Test
  fun `typescript regex and template literals are not comments`() {
    sourceComments(
      "const r = /\\/\\/ [/*]/g\nconst t = `// ${'$'}{a / b} //`\nconst n = a / b // c",
      CommentLanguage.TypeScript,
    ).map { it.text } shouldContainExactly listOf("// c")
  }

  @Test
  fun `every line and block comment is banned and region markers are kept`() {
    banned(
      """
      // region snippet
      // a note
      /* a block */
      // endregion
      """,
    ) shouldContainExactly listOf(2, 3)
  }

  @Test
  fun `a KDoc on a public declaration of a published module is allowed`() {
    banned(
      """
      /**
       * Doc.
       */
      @Suppress("x")
      class A {
        /**
         * Doc.
         */
        fun b() = Unit

        /**
         * Doc.
         */
        protected val c = 1
      }
      """,
    ).shouldBeEmpty()
  }

  @Test
  fun `a KDoc on a private or internal declaration is banned`() {
    banned(
      """
      /**
       * Doc.
       */
      private fun a() = Unit

      /**
       * Doc.
       */
      @Suppress("x") internal val b = 1
      """,
    ) shouldContainExactly listOf(1, 6)
  }

  @Test
  fun `a KDoc inside a hidden class or a function body is banned`() {
    banned(
      """
      internal class A(
        /**
         * Doc.
         */
        val a: Int,
      ) {
        /**
         * Doc.
         */
        fun b() = Unit
      }

      fun c() {
        /**
         * Doc.
         */
        val d = 1
      }

      /**
       * Doc.
       */
      fun e() = Unit
      """,
    ) shouldContainExactly listOf(2, 7, 14)
  }

  @Test
  fun `a public class after a private function body is public again`() {
    banned(
      """
      private fun a() {
        val x = listOf(1).map { it }
      }

      /**
       * Doc.
       */
      fun interface B {
        /**
         * Doc.
         */
        fun c()
      }
      """,
    ).shouldBeEmpty()
  }

  @Test
  fun `a KDoc on nothing is banned`() {
    banned(
      """
      /**
       * File doc.
       */
      package a
      """,
    ) shouldContainExactly listOf(1)
  }

  @Test
  fun `every KDoc is banned in a test source set, an unpublished module and a script`() {
    val doc = "/**\n * Doc.\n */\nclass A"
    banned(doc, path = "filmstrip-core/src/jvmTest/kotlin/A.kt") shouldContainExactly listOf(1)
    banned(doc, path = "build-logic/convention/src/test/kotlin/A.kt") shouldContainExactly listOf(1)
    banned(doc, published = false) shouldContainExactly listOf(1)
    banned(doc, path = "filmstrip-core/build.gradle.kts") shouldContainExactly listOf(1)
  }

  @Test
  fun `the baseline round trips and drops files at zero`() {
    val counts = mapOf("b.kt" to 2, "a b.kt" to 3, "c.kt" to 0)
    formatCommentBaseline(counts) shouldBe "a b.kt 3\nb.kt 2\n"
    parseCommentBaseline(formatCommentBaseline(counts)) shouldContainExactly mapOf("a b.kt" to 3, "b.kt" to 2)
  }

  @Test
  fun `drift reports growth and shrinkage separately`() {
    val drift =
      commentDrift(
        mapOf("a.kt" to 3, "gone.kt" to 1, "same.kt" to 2),
        mapOf(
          "a.kt" to 5,
          "new.kt" to 1,
          "same.kt" to 2,
        ),
      )
    drift.grown shouldContainExactly mapOf("a.kt" to (3 to 5), "new.kt" to (0 to 1))
    drift.shrunk shouldContainExactly mapOf("gone.kt" to (1 to 0))
  }

  @Test
  fun `no drift when counts match`() {
    val drift = commentDrift(mapOf("a.kt" to 1), mapOf("a.kt" to 1))
    drift.grown.shouldBeEmpty()
    drift.shrunk.shouldBeEmpty()
  }

  private fun stripped(
    text: String,
    path: String = "filmstrip-core/src/commonMain/kotlin/A.kt",
  ): String {
    val source = text.trimIndent()
    return withoutComments(source, bannedComments(path, source, published = true))
  }

  @Test
  fun `deleting comments keeps the code and one blank line between blocks`() {
    stripped(
      """
      package a

      // a note
      // over two lines

      private fun b() = 1 // trailing
      /**
       * Hidden.
       */
      private fun c(/* d= */ e: Int) = e /* f */ + 1

      // tail
      """,
    ) shouldBe
      """
      package a

      private fun b() = 1
      private fun c(e: Int) = e + 1
      """.trimIndent() + "\n"
  }

  @Test
  fun `deleting a leading comment leaves no empty first line`() {
    stripped("// header\n\npackage a") shouldBe "package a"
  }

  @Test
  fun `deleting comments keeps public KDoc and region markers`() {
    val source =
      """
      // region a
      /**
       * Doc.
       */
      fun b() = 1
      // endregion
      """.trimIndent()
    stripped(source) shouldBe source
  }
}
