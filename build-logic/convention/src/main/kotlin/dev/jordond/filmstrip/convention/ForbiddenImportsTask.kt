package dev.jordond.filmstrip.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

@CacheableTask
abstract class ForbiddenImportsTask : DefaultTask() {
  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val sources: ConfigurableFileCollection

  @get:Input
  abstract val forbiddenPrefixes: SetProperty<String>

  @get:Input
  abstract val allowedPrefixes: SetProperty<String>

  @get:Input
  abstract val testForbiddenPrefixes: SetProperty<String>

  @get:Input
  abstract val moduleName: Property<String>

  @TaskAction
  fun check() {
    val prefixes = forbiddenPrefixes.get()
    val testPrefixes = testForbiddenPrefixes.get()
    val allowed = allowedPrefixes.get()
    val violations = mutableListOf<String>()
    var testOnly = false

    sources.files.forEach { root ->
      root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
        val inTest = isTestSource(file.relativeTo(root).invariantSeparatorsPath)
        file.useLines { lines ->
          lines.withIndex().filter { (_, line) -> line.startsWith("import ") }.forEach { (i, line) ->
            val fqn = line.removePrefix("import ").substringBefore(' ').trim()
            val testRule = inTest && isForbiddenImport(fqn, testPrefixes, emptySet())
            if (isForbiddenAt(inTest, fqn, prefixes, testPrefixes, allowed)) {
              violations += "${file.path}:${i + 1}: ${line.trim()}"
              testOnly = testOnly || testRule
            }
          }
        }
      }
    }

    if (violations.isNotEmpty()) {
      throw GradleException(
        buildString {
          appendLine("Forbidden imports in ${moduleName.get()} (${violations.size}):")
          violations.forEach { appendLine("  $it") }
          appendLine()
          if (testOnly) appendLine("Tests write their files under TestScratch.directory from filmstrip-test-fixtures.")
          appendLine("See LAYERS in build-logic Layering.kt for the layering contract.")
        },
      )
    }
  }
}

internal fun isTestSource(relativePath: String): Boolean = relativePath.substringBefore('/').endsWith("Test")

internal fun isForbiddenAt(
  inTest: Boolean,
  fqn: String,
  forbidden: Set<String>,
  testForbidden: Set<String>,
  allowed: Set<String>,
): Boolean = (inTest && isForbiddenImport(fqn, testForbidden, emptySet())) || isForbiddenImport(fqn, forbidden, allowed)

internal fun isForbiddenImport(
  fqn: String,
  forbidden: Set<String>,
  allowed: Set<String>,
): Boolean {
  if (allowed.any { fqn == it || fqn.startsWith("$it.") }) return false
  return forbidden.any { rule ->
    if (rule.endsWith("*")) {
      fqn.startsWith(rule.dropLast(1))
    } else {
      fqn == rule || fqn.startsWith("$rule.")
    }
  }
}
