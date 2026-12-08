package dev.jordond.filmstrip.convention

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.internal.tasks.testing.filter.DefaultTestFilter
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.jvm.tasks.KotlinJvmTest
import org.jetbrains.kotlin.gradle.tasks.KotlinTest
import java.io.File

private const val MEDIA_PROPERTY = "media"
private const val HARDWARE_PROPERTY = "hardware"
internal const val MEASURE_PROPERTY = "measure"
private const val PURE_EVERYWHERE_PROPERTY = "pureEverywhere"

internal data class TestLane(
  val media: Boolean,
  val hardware: Boolean,
  val measure: Boolean,
)

internal fun TestLane.excludedPatterns(): List<String> =
  buildList {
    if (!media) add("MediaTest")
    if (!hardware) add("HardwareTest")
    if (!measure) add("MeasureTest")
  }.flatMap { classPatterns("*$it") }

internal fun pureExcludedPatterns(
  pureClasses: List<String>,
  taskTarget: String?,
  reference: String,
  pureEverywhere: Boolean,
): List<String> = if (pureEverywhere || taskTarget == reference) emptyList() else pureClasses.flatMap(::classPatterns)

internal fun TestLane.runs(className: String): Boolean {
  val simpleName = className.substringAfterLast('.')
  return (media || !simpleName.endsWith("MediaTest")) &&
    (hardware || !simpleName.endsWith("HardwareTest")) &&
    (measure || !simpleName.endsWith("MeasureTest"))
}

internal fun pureReferenceTarget(targetNames: Collection<String>): String =
  PURE_REFERENCE_ORDER.firstOrNull { it in targetNames }
    ?: throw GradleException("pureTests() needs one of ${PURE_REFERENCE_ORDER.joinToString()} as a target")

private val PURE_REFERENCE_ORDER = listOf("jvm", "macosArm64", "js")

internal fun Project.configureTestLanes() {
  val lane =
    TestLane(
      media = providers.gradleProperty(MEDIA_PROPERTY).isPresent,
      hardware = providers.gradleProperty(HARDWARE_PROPERTY).isPresent,
      measure = providers.gradleProperty(MEASURE_PROPERTY).isPresent,
    )
  val patterns = lane.excludedPatterns()
  tasks.withType(AbstractTestTask::class.java).configureEach { excludeTestClasses(patterns) }
  configureTestShards(lane)
  configureTestForks()
}

fun Project.pureTests() {
  extensions.configure<KotlinMultiplatformExtension> {
    val pureTest = sourceSets.create("pureTest") { dependsOn(sourceSets.commonTest.get()) }
    PURE_TEST_SOURCE_SETS.mapNotNull { sourceSets.findByName(it) }.forEach { it.dependsOn(pureTest) }
    this@pureTests.configurePureTestLane(pureReferenceTarget(targets.map { it.name }))
  }
}

private val PURE_TEST_SOURCE_SETS =
  listOf(
    "jvmTest",
    "androidHostTest",
    "jsTest",
    "wasmJsTest",
    "macosArm64Test",
    "iosSimulatorArm64Test",
    "iosArm64Test",
  )

internal fun Project.configurePureTestLane(reference: String) {
  val pureEverywhere = providers.gradleProperty(PURE_EVERYWHERE_PROPERTY).isPresent
  val pureClasses =
    providers
      .of(TestClassesSource::class.java) {
        parameters.directories.from(layout.projectDirectory.dir("src/pureTest/kotlin"))
        parameters.fileNamedClasses.set(true)
      }.get()
  tasks.withType(AbstractTestTask::class.java).configureEach {
    excludeTestClasses(pureExcludedPatterns(pureClasses, kotlinTargetName(), reference, pureEverywhere))
  }
}

internal fun Project.configureCompileTests() {
  val module = this
  tasks.register("compileTests") {
    group = "verification"
    description = "Compiles the test sources that no fast-lane test task runs."
    dependsOn(
      module.provider {
        val kotlin = module.extensions.findByType(KotlinMultiplatformExtension::class.java)
        if (kotlin == null) {
          emptyList()
        } else {
          compileOnlyTestTasks(module.path, kotlin.targets.names, kotlin.sourceSets.names, module.tasks.names)
        }
      },
    )
  }
}

internal fun compileOnlyTestTasks(
  path: String,
  targets: Collection<String>,
  sourceSets: Collection<String>,
  taskNames: Collection<String>,
): List<String> {
  val expected =
    COMPILE_ONLY_TARGET_TASKS.filterKeys { it in targets }.values +
      listOfNotNull(ANDROID_DEVICE_TEST_TASK.takeIf { ANDROID_DEVICE_TEST_SOURCE_SET in sourceSets })
  val missing = expected.filterNot { it in taskNames }
  if (missing.isNotEmpty()) {
    throw GradleException("$path has no ${missing.joinToString()}, so compileTests cannot compile its tests")
  }
  return expected
}

private val COMPILE_ONLY_TARGET_TASKS =
  mapOf(
    "iosSimulatorArm64" to "compileTestKotlinIosSimulatorArm64",
    "iosArm64" to "compileTestKotlinIosArm64",
    "wasmJs" to "compileTestDevelopmentExecutableKotlinWasmJs",
  )

private const val ANDROID_DEVICE_TEST_SOURCE_SET = "androidDeviceTest"
private const val ANDROID_DEVICE_TEST_TASK = "compileAndroidDeviceTest"

internal fun Project.configureNoMatchingTestsCheck() {
  tasks.withType(KotlinTest::class.java).configureEach {
    doFirst {
      val testFilter = testFilter()
      if (testFilter.commandLineIncludePatterns.isNotEmpty()) {
        testFilter.isFailOnNoMatchingTests = true
      }
    }
  }
}

internal abstract class TestClassesSource : ValueSource<List<String>, TestClassesSource.Parameters> {
  interface Parameters : ValueSourceParameters {
    val directories: ConfigurableFileCollection
    val fileNamedClasses: Property<Boolean>
  }

  override fun obtain(): List<String> {
    val files =
      parameters.directories.files
        .filter { it.isDirectory }
        .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
    val classes = if (parameters.fileNamedClasses.get()) files.map(::fileNamedClass) else declaredTestClasses(files)
    return classes.distinct().sorted()
  }

  private fun fileNamedClass(file: File): String {
    val text = file.readText()
    val name = file.nameWithoutExtension
    val declaresClass = Regex("""^\s*(?:[a-z]+\s+)*class\s+${Regex.escape(name)}\b""", RegexOption.MULTILINE)
    if (TEST_ANNOTATION.containsMatchIn(text) && !declaresClass.containsMatchIn(text)) {
      throw GradleException("$file has a @Test but no class named $name, so the pure test lane cannot find it")
    }
    return qualified(text, name)
  }

  private fun declaredTestClasses(files: List<File>): List<String> {
    val declared = files.flatMap { file -> declaredClasses(file.readText()) }
    val tests = declared.filter { it.hasTest }.toMutableSet()
    do {
      val names = tests.mapTo(mutableSetOf()) { it.name }
      val found = declared.filter { it !in tests && it.supertypes.any(names::contains) }
    } while (tests.addAll(found))
    return tests.map { it.qualifiedName }
  }

  private fun declaredClasses(text: String): List<DeclaredClass> {
    val hasTest = TEST_ANNOTATION.containsMatchIn(text)
    return TOP_LEVEL_CLASS
      .findAll(text)
      .map { match ->
        val name = match.groupValues[1]
        DeclaredClass(name, qualified(text, name), supertypes(text, match.range.last + 1), hasTest)
      }.toList()
  }

  private fun supertypes(
    text: String,
    from: Int,
  ): List<String> {
    var index = from
    if (index < text.length && text[index] == '<') index = closing(text, index, '<', '>')
    index = CONSTRUCTOR_PREFIX
      .matchAt(text, index)
      ?.range
      ?.last
      ?.plus(1) ?: index
    if (index < text.length && text[index] == '(') index = closing(text, index, '(', ')')
    val colon = SUPERTYPE_COLON.find(text, index) ?: return emptyList()
    val header = StringBuilder()
    var depth = 0
    for (char in text.substring(colon.range.last + 1)) {
      if (depth == 0 && (char == '{' || (char == '\n' && header.trimEnd().lastOrNull() != ','))) break
      when (char) {
        '(', '<' -> depth++
        ')', '>' -> depth--
        else -> if (depth == 0) header.append(char)
      }
    }
    return header.split(',').mapNotNull {
      SUPERTYPE
        .find(it)
        ?.groupValues
        ?.get(1)
        ?.substringAfterLast('.')
    }
  }

  private fun closing(
    text: String,
    open: Int,
    opener: Char,
    closer: Char,
  ): Int {
    var depth = 0
    for (index in open until text.length) {
      if (text[index] == opener) depth++
      if (text[index] == closer && --depth == 0) return index + 1
    }
    return text.length
  }

  private data class DeclaredClass(
    val name: String,
    val qualifiedName: String,
    val supertypes: List<String>,
    val hasTest: Boolean,
  )

  private fun qualified(
    text: String,
    name: String,
  ): String {
    val pkg = PACKAGE.find(text)?.groupValues?.get(1)
    return if (pkg == null) name else "$pkg.$name"
  }

  private companion object {
    val TEST_ANNOTATION = Regex("""@Test\b""")
    val PACKAGE = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE)
    val TOP_LEVEL_CLASS = Regex("""^(?:@\w+(?:\([^)\n]*\))?\s+)*(?:[a-z]+\s+)*class\s+(\w+)""", RegexOption.MULTILINE)
    val CONSTRUCTOR_PREFIX = Regex("""\s*(?:(?:@\w+|[a-z]+)\s+)*constructor\s*""")
    val SUPERTYPE = Regex("""^\s*([\w.]+)""")
    val SUPERTYPE_COLON = Regex("""\G\s*:""")
  }
}

internal fun classPatterns(name: String): List<String> = listOf(name, "$name.*")

internal fun AbstractTestTask.excludeTestClasses(patterns: List<String>) {
  if (patterns.isEmpty()) return
  patterns.forEach { filter.excludeTestsMatching(it) }
  doFirst {
    val testFilter = testFilter()
    if (testFilter.includePatterns.isEmpty() && testFilter.commandLineIncludePatterns.isEmpty()) {
      testFilter.isFailOnNoMatchingTests = false
    }
  }
}

private fun AbstractTestTask.kotlinTargetName(): String? =
  when (this) {
    is KotlinJvmTest -> targetName
    is KotlinJsTest -> compilation.target.name
    is KotlinTest -> targetName
    else -> null
  }

private fun Task.testFilter(): DefaultTestFilter = (this as AbstractTestTask).filter as DefaultTestFilter
