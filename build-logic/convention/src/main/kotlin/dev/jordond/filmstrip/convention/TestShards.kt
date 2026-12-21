package dev.jordond.filmstrip.convention

import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import java.io.File
import java.util.zip.CRC32

private const val TEST_SHARD_PROPERTY = "testShard"
private const val TEST_FORKS_PROPERTY = "testForks"
private const val TEST_FORKS_SYSTEM_PROPERTY = "filmstrip.testForks"
private const val TEST_WEIGHTS_PROPERTY = "testWeights"
private const val IOS_SHARED_PROPERTY = "iosShared"
private const val IOS_SIMULATOR_TEST_TASK = "iosSimulatorArm64Test"

internal const val TEST_WEIGHTS_PATH = "gradle/test-weights.txt"

internal data class TestShard(
  val index: Int,
  val count: Int,
  val last: Int = index,
) {
  val shards: IntRange get() = index..last
}

internal fun parseTestShard(value: String): TestShard {
  val parts = value.split("/")
  val range = parts.getOrNull(0)?.split("-").orEmpty()
  val index = range.getOrNull(0)?.trim()?.toIntOrNull()
  val last = range.getOrNull(range.size - 1)?.trim()?.toIntOrNull()
  val count = parts.getOrNull(1)?.trim()?.toIntOrNull()
  if (parts.size != 2 || range.size !in 1..2 || index == null || last == null || count == null || count < 1 ||
    index !in 1..count || last !in index..count
  ) {
    throw GradleException("-PtestShard=$value is not i/n or i-j/n with 1 <= i <= j <= n")
  }
  return TestShard(index, count, last)
}

internal fun parseTestForks(value: String): Int =
  value.trim().toIntOrNull()?.takeIf { it >= 1 }
    ?: throw GradleException("-PtestForks=$value is not a whole number of at least 1")

internal fun Project.configureTestForks() {
  val forks = providers.gradleProperty(TEST_FORKS_PROPERTY).orNull?.let(::parseTestForks) ?: return
  tasks.withType(Test::class.java).configureEach {
    maxParallelForks = forks
    systemProperty(TEST_FORKS_SYSTEM_PROPERTY, forks)
  }
}

internal fun parseTestWeights(
  text: String,
  scope: String? = null,
): Map<String, Double> =
  text
    .lineSequence()
    .withIndex()
    .filter { (_, line) -> line.isNotBlank() && !line.trimStart().startsWith("#") }
    .mapNotNull { (number, line) ->
      val parts = line.trim().split(Regex("""\s+"""))
      val lineScope = parts.first().takeIf { it.startsWith("@") }?.removePrefix("@")
      val fields = if (lineScope == null) parts else parts.drop(1)
      val seconds = fields.getOrNull(1)?.toDoubleOrNull()
      if (fields.size != 2 || seconds == null || lineScope?.isEmpty() == true) {
        throw GradleException("$TEST_WEIGHTS_PATH line ${number + 1} is not a class and its seconds: $line")
      }
      (fields[0] to seconds).takeIf { lineScope == scope }
    }.toMap()

internal fun assignShards(
  classes: Collection<String>,
  count: Int,
  weights: Map<String, Double>,
  cell: Collection<String> = emptyList(),
): Map<String, Int> {
  val (weighted, unweighted) = classes.distinct().partition { it in weights }
  val loads = DoubleArray(count)
  val owners = mutableMapOf<String, Int>()
  (weighted + cell.filter { it in weights })
    .distinct()
    .sortedWith(compareByDescending<String> { weights.getValue(it) }.thenBy { it })
    .forEach { name ->
      val lightest = loads.indices.minBy { loads[it] }
      loads[lightest] += weights.getValue(name)
      owners[name] = lightest + 1
    }
  unweighted.forEach { owners[it] = hashShard(it, count) }
  val own = classes.toSet()
  return owners.filterKeys { it in own }
}

private fun hashShard(
  name: String,
  count: Int,
): Int {
  val crc = CRC32().apply { update(name.toByteArray()) }
  return (crc.value % count).toInt() + 1
}

internal fun TestShard.classesOwnedElsewhere(
  classes: Collection<String>,
  weights: Map<String, Double>,
  cell: Collection<String> = emptyList(),
): List<String> = assignShards(classes, count, weights, cell).filterValues { it !in shards }.keys.sorted()

internal fun deviceRunnerArguments(
  classes: Collection<String>,
  shard: TestShard?,
  weights: Map<String, Double>,
  measure: Boolean,
): Map<String, String> {
  val unmeasured = classes.filterNot { TestLane(media = true, hardware = true, measure = measure).runs(it) }
  val elsewhere = shard?.classesOwnedElsewhere(classes - unmeasured.toSet(), weights).orEmpty()
  val skipped = (unmeasured + elsewhere).distinct().sorted()
  return if (skipped.isEmpty()) emptyMap() else mapOf("notClass" to skipped.joinToString(","))
}

internal val IOS_ONLY_SOURCE_SETS = setOf("iosTest", "iosSimulatorArm64Test", "appleHostTest")

internal val IOS_CANARY_CLASSES =
  setOf(
    "dev.jordond.filmstrip.avfoundation.AppleExportSmokeTest",
    "dev.jordond.filmstrip.avfoundation.AppleProbeTest",
    "dev.jordond.filmstrip.avfoundation.AvSettingsKeyTest",
    "dev.jordond.filmstrip.internal.FormatDescriptionAppleTest",
    "dev.jordond.filmstrip.internal.PlatformProberBytesAppleTest",
    "dev.jordond.filmstrip.filekit.PlatformFilesAppleTest",
    "dev.jordond.filmstrip.player.internal.AvTransportMediaTest",
    "dev.jordond.filmstrip.effects.CoreImageTest",
  )

internal fun iosExcludedClasses(
  sharedClasses: Collection<String>,
  iosOnlyClasses: Collection<String>,
): List<String> = (sharedClasses.toSet() - iosOnlyClasses.toSet() - IOS_CANARY_CLASSES).sorted()

internal fun Project.configureTestShards(lane: TestLane) {
  val shard = providers.gradleProperty(TEST_SHARD_PROPERTY).orNull?.let(::parseTestShard)
  val iosShared = providers.gradleProperty(IOS_SHARED_PROPERTY).isPresent
  val scope = providers.gradleProperty(TEST_WEIGHTS_PROPERTY).orNull
  val weights = if (shard == null) emptyMap() else testWeights(scope)
  val cell = if (scope == null) emptySet() else weights.keys
  val module = this
  tasks.withType(AbstractTestTask::class.java).configureEach {
    val iosRule = !iosShared && name == IOS_SIMULATOR_TEST_TASK
    if (shard == null && !iosRule) return@configureEach
    val sourceSets = module.testSourceSetClosure(testSourceSetName(name))
    if (sourceSets == null) {
      if (shard != null && 1 !in shard.shards) onlyIf("it runs whole in shard 1 of -PtestShard") { false }
      return@configureEach
    }
    val excluded =
      if (iosRule) {
        val (iosOnly, shared) = sourceSets.partition { it.name in IOS_ONLY_SOURCE_SETS }
        iosExcludedClasses(module.testClasses(shared), module.testClasses(iosOnly))
      } else {
        emptyList()
      }
    val elsewhere =
      shard
        ?.classesOwnedElsewhere(
          module.testClasses(sourceSets).filter { lane.runs(it) && it !in excluded },
          weights,
          cell,
        ).orEmpty()
    excludeTestClasses((excluded + elsewhere).flatMap(::classPatterns))
  }
}

internal fun Project.configureDeviceTestShard() {
  val shard = providers.gradleProperty(TEST_SHARD_PROPERTY).orNull?.let(::parseTestShard)
  val measure = providers.gradleProperty(MEASURE_PROPERTY).isPresent
  val weights = if (shard == null) emptyMap() else testWeights()
  val module = this
  extensions.findByType(KotlinMultiplatformAndroidComponentsExtension::class.java)?.onVariants { variant ->
    val classes = module.testClasses(module.testSourceSetClosure("androidDeviceTest").orEmpty())
    val arguments = deviceRunnerArguments(classes, shard, weights, measure)
    variant.deviceTests.values.forEach { it.instrumentationRunnerArguments.putAll(arguments) }
  }
}

private fun testSourceSetName(taskName: String): String =
  when {
    taskName == "testAndroidHostTest" -> "androidHostTest"
    taskName.endsWith("BrowserTest") -> taskName.removeSuffix("BrowserTest") + "Test"
    else -> taskName
  }

private fun Project.testSourceSetClosure(name: String): List<KotlinSourceSet>? {
  val kotlin = extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return null
  val root = kotlin.sourceSets.findByName(name) ?: return null
  val seen = linkedSetOf<KotlinSourceSet>()

  fun walk(sourceSet: KotlinSourceSet) {
    if (seen.add(sourceSet)) sourceSet.dependsOn.forEach(::walk)
  }
  walk(root)
  return seen.toList()
}

private fun Project.testClasses(sourceSets: Collection<KotlinSourceSet>): List<String> {
  val directories: List<File> = sourceSets.flatMap { it.kotlin.srcDirs }
  return providers
    .of(TestClassesSource::class.java) {
      parameters.directories.from(directories)
      parameters.fileNamedClasses.set(false)
    }.get()
}

private fun Project.testWeights(scope: String? = null): Map<String, Double> {
  val weights =
    providers
      .fileContents(layout.settingsDirectory.file(TEST_WEIGHTS_PATH))
      .asText.orNull
      ?.let { parseTestWeights(it, scope) }
      .orEmpty()
  if (scope != null && weights.isEmpty()) {
    throw GradleException("-P$TEST_WEIGHTS_PROPERTY=$scope names no scope in $TEST_WEIGHTS_PATH")
  }
  return weights
}
