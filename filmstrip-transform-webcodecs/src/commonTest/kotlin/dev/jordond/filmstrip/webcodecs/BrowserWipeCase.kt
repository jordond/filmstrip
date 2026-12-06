package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.ComponentRegistry
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.codec.AudioCodec
import dev.jordond.filmstrip.codec.VideoCodec
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionEdge
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.VideoRate
import dev.jordond.filmstrip.internal.SourceProber
import dev.jordond.filmstrip.internal.SourceRead
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.solidMediaInfoOf
import dev.jordond.filmstrip.transform.internal.ResolveResult
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.slideOffsetPx
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.transitionProgressAt
import dev.jordond.filmstrip.transform.internal.wipeEdgePx
import dev.jordond.filmstrip.webcodecs.internal.BrowserProber
import dev.jordond.filmstrip.webcodecs.internal.preview.BrowserPreview
import dev.jordond.filmstrip.webcodecs.internal.preview.toBrowserPreview
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.abs
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalFilmstripApi::class)
abstract class BrowserWipeCase {
  internal fun interface Side {
    fun at(
      x: Int,
      y: Int,
    ): Rgb
  }

  internal class Run(
    val plan: ResolvedComposition,
    val frames: List<OutputFrame>,
    val decoded: List<List<OutputFrame>>,
    val preview: BrowserPreview,
  ) {
    fun edgeOf(
      clipIndex: Int,
      out: Boolean = false,
    ): ResolvedTransition {
      val clip = plan.tracks.first().clips[clipIndex]
      return (if (out) clip.transitionOut else clip.transitionIn).shouldNotBeNull()
    }

    fun sourceOf(
      clipIndex: Int,
      slot: Long,
    ): Side {
      val clip = plan.tracks.first().clips[clipIndex]
      val source = decoded[clip.sourceIndex]
      val time = sourceTimeOfSlot(clip.start, clip.span.start, clip.speed, slot, RATE, clip.runStart)
      val frame = source[nearestSourceFrame(source.map { it.timestampUs.microseconds }, time).shouldNotBeNull()]
      return Side { x, y -> frame.pixel(x, y) }
    }

    fun exported(slot: Long): Side {
      val frame = frames[slot.toInt()]
      return Side { x, y -> frame.pixel(x, y) }
    }

    suspend fun shown(slot: Long): Side {
      val frame = preview.frameAt(outputSlotTime(slot, RATE)).shouldNotBeNull()
      frame.size.width shouldBe WIDTH
      frame.size.height shouldBe HEIGHT
      return Side { x, y -> frame.at((x + HALF) / WIDTH, (y + HALF) / HEIGHT) }
    }
  }

  internal fun middleSlotsOf(edge: ResolvedTransition): List<Long> =
    listOf(edge.slots.first + EARLY_MIDDLE, edge.slots.first + LATE_MIDDLE)

  internal fun pxAt(
    edge: ResolvedTransition,
    slot: Long,
  ): Int {
    val progress = transitionProgressAt(slot, edge.slots, edge.easing)
    val extent = edge.kind.from.extent
    return if (edge.kind is TransitionKind.Wipe) wipeEdgePx(progress, extent) else slideOffsetPx(progress, extent)
  }

  internal fun drawnLine(
    kind: TransitionKind,
    laterPx: Int,
    earlierPx: Int,
    earlier: Side,
    later: Side,
  ): List<Rgb> {
    val from = kind.from
    return (0 until from.extent).map { position ->
      val distance = from.distanceOf(position)
      if (distance < laterPx) {
        val read = if (kind is TransitionKind.Wipe) distance else distance + from.extent - laterPx
        from.readOn(later, from.distanceOf(read))
      } else {
        val read = if (kind is TransitionKind.Push) distance - earlierPx else distance
        from.readOn(earlier, from.distanceOf(read))
      }
    }
  }

  internal fun lineOf(
    from: TransitionEdge,
    side: Side,
  ): List<Rgb> = (0 until from.extent).map { from.readOn(side, it) }

  internal suspend fun assertDrawn(
    edge: ResolvedTransition,
    slot: Long,
    earlier: Side,
    later: Side,
    run: Run,
    where: String,
    pinsEarlier: Boolean = false,
  ) {
    val kind = edge.kind
    val from = kind.from
    val px = pxAt(edge, slot)
    val what = "$where with $kind at slot $slot and $px px"
    withClue("$what: the middle slot sits on an end of the range") { (px in 2..from.extent - 2) shouldBe true }
    val expected = drawnLine(kind, px, px, earlier, later)
    val seam = (px - 2..px + 1).map { from.distanceOf(it) }
    rivalsOf(kind, px, pinsEarlier).forEach { (laterPx, earlierPx) ->
      val rival = drawnLine(kind, laterPx, earlierPx, earlier, later)
      withClue("$what: the line cannot tell $laterPx and $earlierPx px apart") {
        (rival.indices.maxOf { rival[it].distanceTo(expected[it]) } > 2 * ENCODE) shouldBe true
      }
    }
    listOf(px - 1 to px - 1, px + 1 to px + 1).forEach { (laterPx, earlierPx) ->
      val rival = drawnLine(kind, laterPx, earlierPx, earlier, later)
      withClue("$what: the four pixels at the seam cannot tell $laterPx px apart") {
        (seam.maxOf { rival[it].distanceTo(expected[it]) } > 2 * ENCODE) shouldBe true
      }
    }
    val shown = lineOf(from, run.shown(slot))
    val exported = lineOf(from, run.exported(slot))
    assertLine(shown, expected, "$what drawn")
    seam.forEach { position ->
      withClue("$what: the exported seam pixel $position read ${exported[position]} not ${expected[position]}") {
        exported[position].isNear(expected[position], ENCODE) shouldBe true
      }
      withClue("$what: the seam pixel $position previewed ${shown[position]} and exported ${exported[position]}") {
        shown[position].isNear(exported[position], ENCODE) shouldBe true
      }
    }
  }

  internal fun assertLine(
    drawn: List<Rgb>,
    expected: List<Rgb>,
    what: String,
  ) {
    val misses = drawn.indices.filterNot { drawn[it].isNear(expected[it], ENCODE) }
    withClue("$what: ${misses.take(MISSES_SHOWN).map { "$it read ${drawn[it]} not ${expected[it]}" }}") {
      misses.size shouldBe 0
    }
  }

  internal suspend fun pair(kind: TransitionKind?): Composition =
    Composition(
      tracks = listOf(Track(listOf(Clip(earlierClip()), Clip(laterClip()).withTransitionIn(kind)))),
      audio = AudioSpec.Remove,
    )

  internal suspend fun withRun(
    composition: Composition,
    spec: ExportSpec = SPEC,
    decodesSources: Boolean = true,
    body: suspend (Run) -> Unit,
  ) {
    val plan = resolve(composition, spec)
    val frames = decodeFrames(outputOf(exportOf(composition, MediaSink.Uri(""), spec)))
    val decoded =
      composition.tracks
        .first()
        .clips
        .map { if (it.source is MediaSource.Solid || !decodesSources) emptyList() else decodeFrames(it.source) }
    val preview = plan.toBrowserPreview(composition)
    try {
      body(Run(plan, frames, decoded, preview))
    } finally {
      preview.release()
    }
  }

  internal suspend fun resolve(
    composition: Composition,
    spec: ExportSpec = SPEC,
  ): ResolvedComposition {
    val browser = BrowserProber()
    val prober =
      object : SourceProber {
        override suspend fun read(source: MediaSource): SourceRead =
          if (source is MediaSource.Solid) SourceRead.Read(solidMediaInfoOf(source)) else browser.read(source)
      }
    return webCodecsExportEngine(
      components = ComponentRegistry.Builder().addEffectResolver(BuiltInEffectResolver()).build(),
      prober = prober,
    ).resolve(composition, spec)
      .shouldBeInstanceOf<ResolveResult.Resolved>()
      .composition
  }

  internal fun Clip.withTransitionIn(kind: TransitionKind?): Clip =
    if (kind == null) this else withTransitionIn(Transition(kind, WINDOW))

  internal fun colourSide(color: ArgbColor): Side = Side { _, _ -> Rgb(color.red, color.green, color.blue) }

  internal val TransitionKind.from: TransitionEdge
    get() =
      when (this) {
        is TransitionKind.Wipe -> from
        is TransitionKind.Slide -> from
        is TransitionKind.Push -> from
        else -> error("$this has no edge")
      }

  internal val TransitionEdge.extent: Int
    get() = if (this == TransitionEdge.Start || this == TransitionEdge.End) WIDTH else HEIGHT

  internal fun Rgb.distanceTo(other: Rgb): Int =
    maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue))

  private fun TransitionEdge.distanceOf(position: Int): Int =
    if (this == TransitionEdge.Start || this == TransitionEdge.Top) position else extent - 1 - position

  private fun TransitionEdge.readOn(
    side: Side,
    position: Int,
  ): Rgb =
    if (this == TransitionEdge.Start || this == TransitionEdge.End) {
      side.at(position, HEIGHT / 2)
    } else {
      side.at(WIDTH / 2, position)
    }

  private fun rivalsOf(
    kind: TransitionKind,
    px: Int,
    pinsEarlier: Boolean,
  ): List<Pair<Int, Int>> {
    val shifted = listOf(px - 1 to px - 1, px + 1 to px + 1)
    return if (kind is TransitionKind.Push && pinsEarlier) shifted + listOf(px to px - 1, px to px + 1) else shifted
  }

  internal companion object {
    val RATE = FrameRate.of(25)
    val SPEC =
      ExportSpec(
        videoCodec = VideoCodec.H264,
        audioCodec = AudioCodec.None,
        videoRate = VideoRate.Fixed(MEASURING_BITRATE),
        frameRate = RATE,
      )
    val WINDOW = 280.milliseconds
    val FILL = ArgbColor(0xFF6E6E6E)
    const val WIDTH = 64
    const val HEIGHT = 48
    const val FRAMES = 20
    const val EARLY_MIDDLE = 2L
    const val LATE_MIDDLE = 4L
    const val ENCODE = 4
    const val HALF = 0.5
    const val MISSES_SHOWN = 5
    const val EARLIER_BASE = 16
    const val LATER_BASE = 136
    const val STEP = 10
    const val PERIOD = 20
    const val EVERY_FRAME_KEYED = 0.0

    suspend fun earlierClip(): MediaSource = MediaSource.ofBytes(patternClip(EARLIER_BASE))

    suspend fun laterClip(): MediaSource = MediaSource.ofBytes(patternClip(LATER_BASE))

    private suspend fun patternClip(base: Int): ByteArray =
      makePixelClip(WIDTH, HEIGHT, FRAMES, RATE, EVERY_FRAME_KEYED) { _, x, y ->
        val step = (x + y) % PERIOD
        val grey = base + STEP * if (step > PERIOD / 2) PERIOD - step else step
        Rgb(grey, grey, grey)
      }
  }
}

private fun OutputFrame.pixel(
  x: Int,
  y: Int,
): Rgb = at((x + BrowserWipeCase.HALF) / width, (y + BrowserWipeCase.HALF) / height)
