package dev.jordond.filmstrip

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.AfterTest
import kotlin.test.Test

@OptIn(ExperimentalFilmstripApi::class)
class VideoPipelineOptionTest {
  private val added = mutableListOf<RegistrarId>()

  @AfterTest
  fun forget() {
    added.forEach { FilmstripRegistrars.remove(it) }
  }

  @Test
  fun `an unset pipeline reads null`() {
    FilmstripBuilder().optionOrNull(VIDEO_PIPELINE).shouldBeNull()
  }

  @Test
  fun `the setter stores the pipeline under the core key`() {
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.MultiInput)
      .optionOrNull(VIDEO_PIPELINE) shouldBe VideoPipeline.MultiInput
  }

  @Test
  fun `a later call replaces an earlier one`() {
    FilmstripBuilder()
      .videoPipeline(VideoPipeline.MultiInput)
      .videoPipeline(VideoPipeline.SingleInput)
      .optionOrNull(VIDEO_PIPELINE) shouldBe VideoPipeline.SingleInput
  }

  @Test
  fun `a registrar discovered at build reads the pipeline the block set`() {
    val seen = mutableListOf<VideoPipeline?>()
    val reader = PipelineReader(seen)
    FilmstripRegistrars.register(reader)
    added += reader.id

    FilmstripBuilder().videoPipeline(VideoPipeline.MultiInput).components()
    FilmstripBuilder().components()

    seen shouldContainExactly listOf(VideoPipeline.MultiInput, null)
  }

  private class PipelineReader(
    private val seen: MutableList<VideoPipeline?>,
  ) : FilmstripRegistrar {
    override val id: RegistrarId = RegistrarId("test-pipeline-reader")

    override fun version(): String = FilmstripVersion.name

    override fun register(builder: FilmstripBuilder) {
      seen += builder.optionOrNull(VIDEO_PIPELINE)
    }
  }
}
