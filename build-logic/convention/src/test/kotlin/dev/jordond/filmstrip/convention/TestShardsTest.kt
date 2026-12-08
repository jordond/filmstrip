package dev.jordond.filmstrip.convention

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.gradle.api.GradleException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFailsWith

class TestShardsTest : TestLanesCase() {
  @Test
  fun `every class lands in exactly one shard of any count`() {
    val random = Random(7)
    repeat(50) {
      val classes = List(random.nextInt(0, 40)) { "pkg.Class${random.nextInt(0, 200)}Test" }.distinct()
      val weights = classes.filter { random.nextBoolean() }.associateWith { random.nextDouble(0.1, 400.0) }
      val count = random.nextInt(1, 7)

      val owned = (1..count).map { classes - TestShard(it, count).classesOwnedElsewhere(classes, weights).toSet() }

      owned.flatten().sorted() shouldBe classes.sorted()
    }
  }

  @Test
  fun `a range of shards runs what those shards own and the rest runs the remainder`() {
    val classes = List(30) { "pkg.Class${it}Test" }
    val weights = classes.take(20).withIndex().associate { (i, name) -> name to (i + 1) * 7.0 }
    val owners = assignShards(classes, 4, weights)

    val first = classes - TestShard(1, 4, last = 3).classesOwnedElsewhere(classes, weights).toSet()
    val rest = classes - TestShard(4, 4).classesOwnedElsewhere(classes, weights).toSet()

    first.toSet() shouldBe owners.filterValues { it in 1..3 }.keys
    (first + rest).sorted() shouldBe classes.sorted()
  }

  @Test
  fun `weighted classes pack longest first onto the lightest shard`() {
    val weights = mapOf("a.A" to 5.0, "a.B" to 4.0, "a.C" to 3.0, "a.D" to 3.0, "a.E" to 2.0)

    assignShards(weights.keys, 2, weights) shouldBe
      mapOf("a.A" to 1, "a.B" to 2, "a.C" to 2, "a.D" to 1, "a.E" to 2)
  }

  @Test
  fun `tasks packed with their cell spread each module's heaviest class across the shards`() {
    val player = mapOf("player.HeavyTest" to 300.0, "player.LightTest" to 20.0)
    val effects = mapOf("effects.HeavyTest" to 280.0, "effects.LightTest" to 30.0)
    val transform = mapOf("transform.HeavyTest" to 260.0, "transform.LightTest" to 10.0)
    val weights = player + effects + transform
    val modules = listOf(player, effects, transform)

    modules.map { assignShards(it.keys, 3, it).getValue(it.keys.first()) } shouldBe listOf(1, 1, 1)

    val owners = modules.map { assignShards(it.keys, 3, weights, cell = weights.keys) }
    owners.map { it.getValue(it.keys.first()) }.sorted() shouldBe listOf(1, 2, 3)
    owners.forEachIndexed { index, owned -> owned.keys shouldBe modules[index].keys }
    val loads =
      owners
        .flatMap { it.entries }
        .groupBy({ it.value }) { weights.getValue(it.key) }
        .mapValues { it.value.sum() }
    loads shouldBe mapOf(1 to 300.0, 2 to 300.0, 3 to 300.0)
  }

  @Test
  fun `a class with no weight keeps its shard whatever else is weighted`() {
    val alone = assignShards(listOf("a.Unweighted"), 3, emptyMap()).getValue("a.Unweighted")
    val weights = mapOf("a.Heavy" to 300.0, "a.Mid" to 120.0, "a.Light" to 4.0)

    assignShards(weights.keys + "a.Unweighted", 3, weights).getValue("a.Unweighted") shouldBe alone
    (alone in 1..3) shouldBe true
  }

  @Test
  fun `the shard property needs an index from one to the count`() {
    parseTestShard("2/4") shouldBe TestShard(2, 4)
    parseTestShard("1-3/4") shouldBe TestShard(1, 4, last = 3)
    for (value in listOf("0/4", "5/4", "1", "a/b", "1/0", "1/2/3", "3-2/4", "1-5/4", "1-2-3/4", "-2/4")) {
      assertFailsWith<GradleException> { parseTestShard(value) }.message shouldContain "-PtestShard=$value"
    }
  }

  @Test
  fun `the forks property needs a whole number of at least one`() {
    parseTestForks("3") shouldBe 3
    for (value in listOf("0", "-1", "two", "1.5", "")) {
      assertFailsWith<GradleException> { parseTestForks(value) }.message shouldContain "-PtestForks=$value"
    }
  }

  @Test
  fun `the forks property sets the test JVM count and hands it to each test JVM`() {
    project.resolve("build.gradle").appendText(
      """

      tasks.register('printForks') {
        def test = tasks.named('jvmTest').get()
        def line = "${'$'}{test.maxParallelForks} ${'$'}{test.systemProperties['filmstrip.testForks']}"
        doLast { println "forks: ${'$'}line" }
      }
      """.trimIndent(),
    )

    forks("-PtestForks=3") shouldBe "3 3"
    forks() shouldBe "1 null"
  }

  @Test
  fun `the weights file reads class and seconds and skips comments`() {
    parseTestWeights("# made by hand\n\na.B 12.5\n  a.C   3\n") shouldBe mapOf("a.B" to 12.5, "a.C" to 3.0)
    assertFailsWith<GradleException> { parseTestWeights("a.B twelve\n") }.message shouldContain "line 1"
  }

  @Test
  fun `a scoped weight is read only under its scope`() {
    val text = "a.B 12.5\n@ffmpeg-9 a.B 40\n@ffmpeg-9 a.C 2.5\n@ffmpeg-8 a.D 7\n"

    parseTestWeights(text) shouldBe mapOf("a.B" to 12.5)
    parseTestWeights(text, "ffmpeg-9") shouldBe mapOf("a.B" to 40.0, "a.C" to 2.5)
    parseTestWeights(text, "ffmpeg-7") shouldBe emptyMap()
    for (line in listOf("@ffmpeg-9 a.B\n", "@ a.B 3\n", "@ffmpeg-9 a.B 3 4\n")) {
      assertFailsWith<GradleException> { parseTestWeights(line) }.message shouldContain "line 1"
    }
  }

  @Test
  fun `a device shard leaves out every class another shard owns`() {
    val classes = listOf("a.ATest", "a.BTest", "a.CTest")
    val weights = mapOf("a.ATest" to 10.0, "a.BTest" to 6.0, "a.CTest" to 5.0)

    deviceRunnerArguments(classes, TestShard(1, 2), weights, measure = true) shouldBe
      mapOf("notClass" to "a.BTest,a.CTest")
    deviceRunnerArguments(classes, TestShard(2, 2), weights, measure = true) shouldBe mapOf("notClass" to "a.ATest")
    deviceRunnerArguments(classes, TestShard(1, 1), weights, measure = true) shouldBe emptyMap()
  }

  @Test
  fun `a device run leaves out measure classes unless measure is asked for`() {
    val classes = listOf("a.ATest", "a.SeekMeasureTest", "a.SeekMediaTest")

    deviceRunnerArguments(classes, null, emptyMap(), measure = false) shouldBe mapOf("notClass" to "a.SeekMeasureTest")
    deviceRunnerArguments(classes, null, emptyMap(), measure = true) shouldBe emptyMap()
    deviceRunnerArguments(classes, TestShard(1, 1), emptyMap(), measure = false) shouldBe
      mapOf("notClass" to "a.SeekMeasureTest")
  }

  @Test
  fun `jvm and browser shards split the module's classes between them`() {
    writeCommonClasses("HeavyTest", "MiddleTest", "LightTest", "FreshTest")
    project.resolve("gradle").mkdirs()
    project.resolve("gradle/test-weights.txt").writeText("stub.HeavyTest 90\nstub.MiddleTest 50\nstub.LightTest 30\n")
    val all = listOf("stub.FreshTest", "stub.HeavyTest", "stub.LightTest", "stub.MiddleTest")

    val first = excludes("-PtestShard=1/2")
    val second = excludes("-PtestShard=2/2")

    for (task in listOf("jvmTest", "jsBrowserTest")) {
      val firstOwns = all.filterNot { "$it.*" in first.getValue(task).second }
      val secondOwns = all.filterNot { "$it.*" in second.getValue(task).second }
      (firstOwns + secondOwns).sorted() shouldBe all
      firstOwns shouldContain "stub.HeavyTest"
      secondOwns shouldContain "stub.MiddleTest"
    }
  }

  @Test
  fun `a contract subclass with no test of its own lands in exactly one shard`() {
    val contract = project.resolve("src/commonTest/kotlin/stub/contract").apply { mkdirs() }
    contract.resolve("ClipContractTest.kt").writeText(
      "package stub.contract\n\nimport kotlin.test.Test\n\n" +
        "abstract class ClipContractTest(\n  val rate: Int,\n) {\n  @Test fun plays() {}\n}\n",
    )
    val web = project.resolve("src/jsTest/kotlin/stub").apply { mkdirs() }
    web.resolve("WebClipTest.kt").writeText(
      "package stub\n\nimport stub.contract.ClipContractTest\n\n" +
        "class WebClipTest : ClipContractTest(30) {\n  fun hook(): Int = rate\n}\n",
    )
    web.resolve("WebLooseTest.kt").writeText(
      "package stub\n\nimport stub.contract.ClipContractTest\n\n" +
        "class WebLooseTest(\n  speed: Int = 1,\n) : stub.contract.ClipContractTest(speed)\n",
    )
    val subclasses = listOf("stub.WebClipTest", "stub.WebLooseTest")

    val first = excludes("-PtestShard=1/2").getValue("jsBrowserTest").second
    val second = excludes("-PtestShard=2/2").getValue("jsBrowserTest").second

    for (name in subclasses) {
      listOf("$name.*" in first, "$name.*" in second).count { it } shouldBe 1
    }
  }

  @Test
  fun `a shard leaves out no class the lane already drops`() {
    writeCommonClasses("SlowMediaTest", "PlainTest")

    val shardExcludes = (excludes("-PtestShard=1/2") + excludes("-PtestShard=2/2")).values.flatMap { it.second }

    shardExcludes shouldNotContain "stub.SlowMediaTest"
  }

  private fun forks(vararg properties: String): String =
    runner("printForks", *properties)
      .build()
      .output
      .lines()
      .single { it.startsWith("forks: ") }
      .removePrefix("forks: ")
}
