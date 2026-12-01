package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * Pins how a docs table is read and how it is compared to the published set.
 */
class PublishedModulesTest {
  private val published = setOf("filmstrip", "filmstrip-core", "filmstrip-player")

  @Test
  fun `a table listing every published name has no drift`() {
    val drift = publishedDrift(published, documentedArtifacts(table(published)))

    drift.isEmpty shouldBe true
  }

  @Test
  fun `a row removed from the table is reported missing`() {
    val drift = publishedDrift(published, documentedArtifacts(table(published - "filmstrip-player")))

    drift.missing shouldContainExactly setOf("filmstrip-player")
    drift.extra.shouldBeEmpty()
  }

  @Test
  fun `a row for an unpublished name is reported extra`() {
    val drift = publishedDrift(published, documentedArtifacts(table(published + "filmstrip-test")))

    drift.extra shouldContainExactly setOf("filmstrip-test")
    drift.missing.shouldBeEmpty()
  }

  @Test
  fun `names outside a table row's first cell are not read`() {
    val mdx =
      """
      Add `filmstrip-extra` to commonMain, or `filmstrip-other` alongside it.

      | `filmstrip-core` | Brings `filmstrip-hidden` along. |
      """.trimIndent()

    documentedArtifacts(mdx) shouldContainExactly setOf("filmstrip-core")
  }

  @Test
  fun `a padded table row is read`() {
    documentedArtifacts("| `filmstrip-core`      | ✓ | ✗ |") shouldContainExactly setOf("filmstrip-core")
  }

  @Test
  fun `the BOM constraining every other published name has no drift`() {
    bomDrift(published + "filmstrip-bom", published).isEmpty shouldBe true
  }

  @Test
  fun `a published name the BOM does not constrain is reported missing`() {
    val drift = bomDrift(published + "filmstrip-bom", published - "filmstrip-core")

    drift.missing shouldContainExactly setOf("filmstrip-core")
  }

  @Test
  fun `a constraint on an unpublished name is reported extra`() {
    val drift = bomDrift(published + "filmstrip-bom", published + "filmstrip-test-fixtures")

    drift.extra shouldContainExactly setOf("filmstrip-test-fixtures")
  }

  @Test
  fun `the BOM is not expected to constrain itself`() {
    bomDrift(published + "filmstrip-bom", published).missing.shouldBeEmpty()
  }

  private fun table(names: Set<String>): String =
    buildString {
      appendLine("| Artifact | What |")
      appendLine("| --- | --- |")
      names.forEach { appendLine("| `$it` | Something. |") }
    }
}
