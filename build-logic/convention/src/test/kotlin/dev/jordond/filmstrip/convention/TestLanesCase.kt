package dev.jordond.filmstrip.convention

import org.gradle.testkit.runner.GradleRunner
import java.io.File
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test

/**
 * What the test lane suites share: the throwaway build they write, and the helpers that run it and read
 * which classes each task keeps.
 */
abstract class TestLanesCase {
  internal val project = Files.createTempDirectory("lanes-project").toFile()

  @BeforeTest
  fun writeProject() {
    project.resolve("settings.gradle").writeText("rootProject.name = 'stub'\n")
    writeBuild(
      targets = listOf("jvm()", "js { browser() }", "wasmJs { browser() }", "macosArm64()", "iosSimulatorArm64()"),
      testTasks = listOf("jvmTest", "jsBrowserTest", "macosArm64Test"),
    )
    writePureFile("LogicTest", "class LogicTest {\n  @Test fun adds() {}\n}\n")
  }

  internal fun writeBuild(
    targets: List<String>,
    testTasks: List<String>,
  ) {
    project.resolve("build.gradle").writeText(
      """
      plugins {
        id 'org.jetbrains.kotlin.multiplatform'
        id 'filmstrip.root' apply false
      }
      repositories { mavenCentral() }
      kotlin {
        ${targets.joinToString("\n        ")}
      }
      dev.jordond.filmstrip.convention.TestLanesKt.configureTestLanes(project)
      dev.jordond.filmstrip.convention.TestLanesKt.configureCompileTests(project)
      dev.jordond.filmstrip.convention.TestLanesKt.pureTests(project)
      tasks.register('printExcludes') {
        def lines = [${testTasks.joinToString { "'$it'" }}].collect { name ->
          def task = tasks.named(name).get()
          def type = task.class.name.replace('_Decorated', '').tokenize('.').last()
          "${'$'}name ${'$'}type ${'$'}{task.filter.excludePatterns.sort().join(' ')}"
        }
        doLast { lines.each { println "excludes: ${'$'}it" } }
      }
      """.trimIndent(),
    )
  }

  internal fun writeCommonClasses(vararg names: String) = names.forEach { writeTestClass("commonTest", "stub", it) }

  internal fun writeTestClass(
    sourceSet: String,
    pkg: String,
    name: String,
  ) {
    val directory = project.resolve("src/$sourceSet/kotlin/${pkg.replace('.', '/')}").apply { mkdirs() }
    directory
      .resolve(
        "$name.kt",
      ).writeText("package $pkg\n\nimport kotlin.test.Test\n\nclass $name {\n  @Test fun runs() {}\n}\n")
  }

  internal fun writePureFile(
    name: String,
    body: String,
  ) {
    val directory = project.resolve("src/pureTest/kotlin/stub").apply { mkdirs() }
    directory.resolve("$name.kt").writeText("package stub\n\nimport kotlin.test.Test\n\n$body")
  }

  internal fun excludes(vararg properties: String): Map<String, Pair<String, List<String>>> =
    runner("printExcludes", *properties)
      .build()
      .output
      .lines()
      .filter { it.startsWith("excludes: ") }
      .associate { line ->
        val parts = line.removePrefix("excludes: ").split(" ")
        parts[0] to (parts[1] to parts.drop(2).filter { it.isNotEmpty() })
      }

  internal fun runner(vararg arguments: String): GradleRunner =
    GradleRunner
      .create()
      .withProjectDir(project)
      .withPluginClasspath()
      .withTestKitDir(testKit)
      .withArguments(arguments.toList() + "--configuration-cache")

  internal companion object {
    val testKit: File = Files.createTempDirectory("lanes-testkit").toFile()
  }
}
