package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.capability.EffectParity
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.ffmpeg.internal.FfmpegParity
import dev.jordond.filmstrip.geometry.NormalizedRect
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class KenBurnsFragmentTest : EffectLoweringCase() {
  private val pan = KenBurns(NormalizedRect.Full, NormalizedRect(0.2f, 0.25f, 0.8f, 0.75f))
  private val span = TimeRange.of(1500.milliseconds, 4.seconds)

  @Test
  fun `a pan resolves to one geq node on the composition clock`() {
    val fragment = fragmentOf(pan, attributes(span = span))

    fragment.chain.map { it.name } shouldContainExactly listOf("geq")
    fragment.readsCompositionClock shouldBe true
    fragment.crop shouldBe null
  }

  @Test
  fun `every plane and the alpha plane read the same expression`() {
    val keys =
      fragmentOf(pan, attributes(span = span))
        .chain
        .single()
        .arguments
        .associate { it.key to it.value }

    keys.keys shouldContainExactly setOf("lum", "cb", "cr", "a")
    keys.values.toSet().size shouldBe 1
  }

  @Test
  fun `the expression holds the span's own start and length in seconds`() {
    val text = chainOf(pan, attributes(span = span))

    text shouldContain "clip((T-1.5)/2.5\\,0\\,1)"
  }

  @Test
  fun `a span with no length writes no clock read`() {
    val open = chainOf(pan, attributes(span = TimeRange(1.seconds)))
    val empty = chainOf(pan, attributes(span = TimeRange.of(1.seconds, 1.seconds)))

    open shouldNotContain "clip("
    empty shouldNotContain "clip("
  }

  @Test
  fun `the plan reports the pan as exact`() {
    val resolution = resolver.resolve(pan, capabilities(), attributes(span = span))

    resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    FfmpegParity.of(EffectIds.KEN_BURNS) shouldBe EffectParity.Exact
  }
}
