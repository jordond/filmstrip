package dev.jordond.filmstrip

import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.diagnostics.BackendInfo
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effect.EffectId
import dev.jordond.filmstrip.export.Container
import dev.jordond.filmstrip.export.ExportEstimate
import dev.jordond.filmstrip.export.ExportPath
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.OutputFormat
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.FrameResult
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.player.PlaybackError
import dev.jordond.filmstrip.player.PlaybackStatus
import dev.jordond.filmstrip.player.PlayerConfig
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

class RegistrarVersionTest {
  private val added = mutableListOf<RegistrarId>()

  @AfterTest
  fun forget() {
    added.forEach { FilmstripRegistrars.remove(it) }
  }

  @Test
  fun `a registrar built for another version never registers`() {
    val runs = mutableListOf<String>()

    val components = builderOf(Versioned("test-old", OTHER, runs = runs)).components()

    runs.shouldBeEmpty()
    components.backends.shouldBeEmpty()
  }

  @Test
  fun `a registrar whose transform differs never registers and names the transform`() =
    runTest {
      val runs = mutableListOf<String>()

      val filmstrip = builderOf(Versioned("test-backend", CORE, transform = OTHER, runs = runs)).build()

      runs.shouldBeEmpty()
      filmstrip.capabilitiesMismatch() shouldBe mismatch(TRANSFORM, OTHER)
    }

  @Test
  fun `every call on a mismatched instance answers with the mismatch`() =
    runTest {
      val filmstrip = builderOf(Versioned("test-old", OTHER)).build()
      val expected = mismatch(artifactOf("test-old"), OTHER)

      filmstrip
        .probe(SOURCE)
        .shouldBeInstanceOf<ProbeResult.Failure>()
        .error
        .fields() shouldBe expected
      filmstrip.capabilitiesMismatch() shouldBe expected
      filmstrip.plan(COMPOSITION, SPEC).reasonsOf() shouldBe listOf(expected)
      filmstrip.export(planOf(COMPOSITION), SINK).toList().reasonsOf() shouldBe listOf(expected)
      filmstrip.export(COMPOSITION, SPEC, SINK).toList().reasonsOf() shouldBe listOf(expected)
      filmstrip
        .frame(COMPOSITION, 0.seconds)
        .shouldBeInstanceOf<FrameResult.Failure>()
        .error
        .fields() shouldBe
        expected
      filmstrip.frames(COMPOSITION, listOf(0.seconds, 1.seconds)).toList().map {
        it.shouldBeInstanceOf<FrameResult.Failure>().error.fields()
      } shouldBe listOf(expected, expected)
      filmstrip.parityOf(EffectId("any")).shouldBeNull()
    }

  @Test
  fun `a preview on a mismatched instance reports the mismatch`() {
    val player = builderOf(Versioned("test-old", OTHER)).build().preview(COMPOSITION, PlayerConfig())

    val error =
      player.state.value.status
        .shouldBeInstanceOf<PlaybackStatus.Error>()
        .error
    val mismatch = error.shouldBeInstanceOf<PlaybackError.VersionMismatch>()
    listOf(mismatch.artifact, mismatch.artifactVersion, mismatch.coreVersion) shouldBe
      listOf(artifactOf("test-old"), OTHER, CORE)
    mismatch.code shouldBe "version_mismatch"
  }

  @Test
  fun `a discovered registrar at another version is held the same way`() =
    runTest {
      val runs = mutableListOf<String>()
      discover(Versioned("test-discovered-old", OTHER, runs = runs))

      val filmstrip = FilmstripBuilder().build()

      runs.shouldBeEmpty()
      filmstrip.capabilitiesMismatch() shouldBe mismatch(artifactOf("test-discovered-old"), OTHER)
    }

  @Test
  fun `every mismatched artifact is named in id order`() =
    runTest {
      val filmstrip =
        builderOf(
          Versioned("test-zeta", "0.0.9"),
          Versioned("test-alpha", OTHER),
          Versioned("test-mid", CORE, transform = OTHER),
          Versioned("test-mid-two", CORE, transform = OTHER),
        ).build()

      val error = filmstrip.capabilities().shouldBeInstanceOf<CapabilitiesResult.Failure>().error
      error.fields() shouldBe mismatch(TRANSFORM, OTHER)
      val named = listOf(TRANSFORM, artifactOf("test-alpha"), artifactOf("test-zeta"))
      named.map { error.message.indexOf(it) }.let { it shouldBe it.sorted() }
      error.message.split(TRANSFORM) shouldHaveSize 2
      error.message shouldContain "filmstrip-bom"
      error.message shouldContain CORE
    }

  @Test
  fun `a registrar at the core version registers as before`() =
    runTest {
      val runs = mutableListOf<String>()

      val filmstrip = builderOf(Versioned("test-current", CORE, transform = CORE, runs = runs)).build()

      runs shouldContainExactly listOf("test-current")
      filmstrip.components.backends.map { it.name } shouldContainExactly listOf("test-current")
      filmstrip
        .capabilities()
        .shouldBeInstanceOf<CapabilitiesResult.Failure>()
        .error
        .shouldBeInstanceOf<FilmstripError.BackendMissing>()
    }

  private fun builderOf(vararg registrars: FilmstripRegistrar): FilmstripBuilder =
    FilmstripBuilder().autoRegister(false).apply { registrars.forEach { install(it) } }

  private fun discover(registrar: FilmstripRegistrar) {
    FilmstripRegistrars.register(registrar)
    added += registrar.id
  }

  private suspend fun Filmstrip.capabilitiesMismatch(): List<String> =
    capabilities().shouldBeInstanceOf<CapabilitiesResult.Failure>().error.fields()

  private fun Verdict.reasonsOf(): List<List<String>> =
    shouldBeInstanceOf<Verdict.Incapable>().reasons.map { it.fields() }

  private fun List<ExportStatus>.reasonsOf(): List<List<String>> =
    single().shouldBeInstanceOf<ExportStatus.Failure>().reasons.map { it.fields() }

  private fun FilmstripError.fields(): List<String> {
    val mismatch = shouldBeInstanceOf<FilmstripError.VersionMismatch>()
    mismatch.code shouldBe "version_mismatch"
    return listOf(mismatch.artifact, mismatch.artifactVersion, mismatch.coreVersion)
  }

  private fun mismatch(
    artifact: String,
    version: String,
  ): List<String> = listOf(artifact, version, CORE)

  private fun artifactOf(id: String): String = "dev.jordond.filmstrip:$id"

  private class Versioned(
    private val name: String,
    private val version: String,
    private val transform: String? = null,
    private val runs: MutableList<String> = mutableListOf(),
  ) : FilmstripRegistrar {
    override val id: RegistrarId = RegistrarId(name)

    override fun version(): String = version

    override fun transformVersion(): String? = transform

    override fun register(builder: FilmstripBuilder) {
      runs += name
      builder.addBackendInfo(BackendInfo(name = name, artifact = name))
    }
  }

  private companion object {
    val CORE = FilmstripVersion.name
    const val OTHER = "0.0.1-other"
    const val TRANSFORM = "dev.jordond.filmstrip:filmstrip-transform"
    val SOURCE = MediaSource.of("/fixtures/clip.mp4")
    val COMPOSITION: Composition = compositionOf { clip(SOURCE) }
    val SPEC = ExportSpec(heightPx = 720)
    val SINK: MediaSink = MediaSink.of("/out/clip.mp4")

    fun planOf(composition: Composition): ExportPlan =
      ExportPlan(
        path = ExportPath.Transcode,
        output =
          OutputFormat(
            Size(1280, 720),
            VideoCodec.H264,
            AudioCodec.Aac,
            null,
            FrameRate.of(30),
            null,
            null,
            null,
            Container.Mp4,
          ),
        effectOrder = emptyList(),
        inertNotices = emptyList(),
        estimate = ExportEstimate(null, null, null, isCopy = false),
        parity = EffectParity.Exact,
        duration = 4.seconds,
        copyBlockedBy = emptyList(),
        composition = composition,
        spec = SPEC,
        droppedEffects = emptyList(),
      )
  }
}
