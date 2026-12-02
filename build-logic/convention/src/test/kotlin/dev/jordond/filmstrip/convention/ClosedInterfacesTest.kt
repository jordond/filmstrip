package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.gradle.testkit.runner.GradleRunner
import java.nio.file.Files
import kotlin.test.Test

/**
 * Checks what [closedInterfaceProblem] accepts, pins the nine names in [CLOSED_INTERFACES], then runs
 * `checkClosedInterfaces` on a stub to read what it fails with.
 */
class ClosedInterfacesTest {
  private val marker = "@SubclassOptInRequired(FilmstripImplementation::class)"

  @Test
  fun `a marked interface is closed`() {
    closedInterfaceProblem("Player", "@Stable\n$marker\npublic interface Player {\n}").shouldBeNull()
  }

  @Test
  fun `an interface without the marker is open`() {
    closedInterfaceProblem("Player", "@Stable\npublic interface Player {\n}") shouldBe
      "Player is missing $marker"
  }

  @Test
  fun `a fun interface is open even when marked`() {
    closedInterfaceProblem("Player", "$marker\npublic fun interface Player {\n}") shouldBe "Player is a fun interface"
  }

  @Test
  fun `a marker on an earlier declaration does not count`() {
    val source = "$marker\npublic interface Other\n\npublic interface Player {\n}"
    closedInterfaceProblem("Player", source) shouldBe "Player is missing $marker"
  }

  @Test
  fun `a name that only prefixes the declaration is not it`() {
    closedInterfaceProblem("Player", "$marker\npublic interface PlayerScope {\n}") shouldBe "Player is not declared"
  }

  @Test
  fun `the nine interfaces a consumer only calls are listed`() {
    CLOSED_INTERFACES.keys shouldContainExactlyInAnyOrder
      listOf(
        "Filmstrip",
        "FrameRenderer",
        "PreviewFactory",
        "VideoPlayer",
        "PlayerTransport",
        "PreviewFrameReadback",
        "TimelineOverlayScope",
        "VideoStageScope",
        "ShareLauncher",
      )
  }

  @Test
  fun `the task names each open interface`() {
    val project = Files.createTempDirectory("closed-interfaces-project").toFile()
    project.resolve("settings.gradle").writeText("rootProject.name = 'stub'\n")
    project.resolve("build.gradle").writeText(
      """
      plugins {
        id 'base'
        id 'filmstrip.root' apply false
      }
      dev.jordond.filmstrip.convention.ClosedInterfacesKt.configureClosedInterfacesCheck(
        project,
        ['Closed': 'src/Closed.kt', 'Open': 'src/Open.kt'],
      )
      """.trimIndent(),
    )
    project.resolve("src/Closed.kt").apply { parentFile.mkdirs() }.writeText("$marker\npublic interface Closed\n")
    project.resolve("src/Open.kt").writeText("public fun interface Open {\n  fun run()\n}\n")

    val output =
      GradleRunner
        .create()
        .withProjectDir(project)
        .withPluginClasspath()
        .withArguments("check")
        .buildAndFail()
        .output

    output shouldContain "Open is a fun interface"
    output shouldNotContain "Closed is"
    project.deleteRecursively()
  }
}
