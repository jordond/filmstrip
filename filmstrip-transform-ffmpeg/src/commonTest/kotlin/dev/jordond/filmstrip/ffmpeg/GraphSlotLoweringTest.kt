package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.GraphLowering
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.listSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedAsks
import dev.jordond.filmstrip.ffmpeg.internal.lowering.previewArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.readWindow
import dev.jordond.filmstrip.ffmpeg.internal.lowering.relInOf
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassListing
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.probe.ProvenEntry
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class GraphSlotLoweringTest : GraphLoweringCase() {
  @Test
  fun `a looping track opens each clip's picture and its sound on a list of their own`() {
    val laid = loopingTrack()
    val invocation = loopingInvocationFor(laid)

    val clips = laid.clips.distinctBy { it.sourceIndex }
    invocation.inputs.size shouldBe clips.size * 2
    clips.forEachIndexed { index, clip ->
      val passes = laid.clips.count { it.sourceIndex == clip.sourceIndex }
      val picture = index * 2
      val sound = picture + 1
      invocation.inputs[picture]
        .source
        .shouldBeInstanceOf<InputSource.OfPasses>()
        .read.entries.size shouldBe passes
      invocation.inputs[sound]
        .source
        .shouldBeInstanceOf<InputSource.OfPasses>()
        .read
        .run {
          stream shouldBe PassStream.Sound(1)
          entries.size shouldBe passes
        }
      invocation.filterGraph shouldContain "[$picture:v]split=$passes"
      invocation.filterGraph shouldContain "[$sound:a:0]asplit=$passes"
    }
  }

  @Test
  fun `a looping track asks ffmpeg for no stream loop`() {
    val invocation = loopingInvocationFor(loopingTrack())
    val paths = invocation.inputs.map { "/clips/source.mp4" }

    invocation.arguments(TOOLCHAIN, FfmpegConfig(), paths, emptyList(), "/out.mp4").shouldNotContain("-stream_loop")
  }

  @Test
  fun `every laid pass opens on its own window of the list and reads it in source time`() {
    val laid = loopingTrack()

    listOf(WHOLE_PASS to SEEKING_PASS, SEEKING_PASS to WHOLE_PASS).forEach { (proven, soundProven) ->
      val invocation = loopingInvocationFor(listOf(laid), proven, soundProven)
      val graph = invocation.filterGraph
      val passes = mutableMapOf<Int, Int>()
      laid.clips.forEach { clip ->
        val pass = passes.getOrElse(clip.sourceIndex) { 0 }
        passes[clip.sourceIndex] = pass + 1
        val picture = clip.sourceIndex * 2
        val read =
          invocation.inputs[picture]
            .source
            .shouldBeInstanceOf<InputSource.OfPasses>()
            .read
        read.origin shouldBe proven.origin
        val opens = listSeconds(read.stride * pass)
        val closes = listSeconds(read.stride * (pass + 1))
        val shift = listSeconds(read.stride * pass - read.origin)
        val start = formatSeconds(clip.start.toDouble(DurationUnit.SECONDS))
        val end = formatSeconds(clip.end.toDouble(DurationUnit.SECONDS))
        graph shouldContain
          "[v${picture}p$pass]trim=start=$opens:end=$closes,setpts=expr=round(PTS-($shift)/TB)[v${picture}w$pass]"
        graph shouldContain "[v${picture}w$pass]trim=start=$start:end=$end"
        val sound = picture + 1
        val heard =
          invocation.inputs[sound]
            .source
            .shouldBeInstanceOf<InputSource.OfPasses>()
            .read
        heard.origin shouldBe soundProven.origin
        val soundShift = listSeconds(heard.stride * pass - heard.origin)
        val soundOpens = listSeconds(heard.stride * pass)
        val soundCloses = listSeconds(heard.stride * (pass + 1))
        graph shouldContain
          "[a${sound}p$pass]atrim=start=$soundOpens:end=$soundCloses," +
          "asetpts=expr=round(PTS-($soundShift)/TB)[a${sound}w$pass]"
        graph shouldContain "[a${sound}w$pass]atrim=start=$start:end=$end"
      }
      graph shouldContain "]concat=n=${laid.clips.size}:v=1:a=0"
    }
  }

  @Test
  fun `a looping clip asks for the window its passes read between them`() {
    val laid = loopingTrack()
    val asks = loopingCompositionFor(listOf(laid)).loopedAsks()

    asks.map { it.sourceIndex } shouldBe laid.clips.map { it.sourceIndex }.distinct()
    asks.forEach { ask ->
      val windows =
        laid.clips.filter { it.sourceIndex == ask.sourceIndex }.map {
          it.readWindow(
            FrameRate.of(LOOP_RATE),
          )
        }
      ask.opening shouldBe windows.minOf { it.opens }
      ask.end shouldBe windows.maxOf { it.end }
      ask.laysPicture shouldBe windows.map { true }
      ask.audioOrdinal shouldBe 0
      ask.sourceLength shouldBe SOURCE_LENGTH
    }
  }

  @Test
  fun `a looping audio bed asks for no read and lowers beside a looping primary`() {
    val bed = loopingTrack(content = TrackContent.Audio)
    val negotiated = loopingCompositionFor(listOf(loopingTrack(), bed))

    negotiated.loopedAsks().map { it.trackIndex }.distinct() shouldBe listOf(0)
    val invocation = loopingInvocationFor(loopingTrack(), bed)
    invocation.filterGraph shouldContain "concat=n="
  }

  @Test
  fun `a looping clip lowered with no read of its passes is refused`() {
    val negotiated = loopingCompositionFor(listOf(loopingTrack()))

    shouldThrow<IllegalStateException> { GraphLowering(negotiated, hdrPixelFormat = null).build() }
  }

  @Test
  fun `a clip laid once asks nothing and reads a plain input`() {
    val negotiated = gridCompositionFor(gridTrack(listOf(1.seconds)))

    negotiated.loopedAsks().shouldBeEmpty()
    val invocation = GraphLowering(negotiated, hdrPixelFormat = null).build()
    invocation.inputs
      .single()
      .source
      .shouldBeInstanceOf<InputSource.OfPath>()
    invocation.filterGraph shouldNotContain "split="
    invocation.filterGraph shouldContain "[0:v]trim="
  }

  @Test
  fun `a looping solid splits one generated input`() {
    val solid = MediaSource.Solid(ArgbColor(0xFF308020), 1.seconds)
    val passes =
      passesCovering(listOf(1.seconds), 3.seconds).map { pass ->
        loopedClip(Duration.ZERO, pass.length, pass.offset, pass.index, source = solid)
      }
    val laid = ResolvedTrack(TrackContent.Video, looping = true, start = Duration.ZERO, clips = passes, layer = null)
    val negotiated = gridCompositionFor(laid)

    negotiated.loopedAsks().shouldBeEmpty()
    val invocation = GraphLowering(negotiated, hdrPixelFormat = null).build()
    invocation.inputs
      .first()
      .source
      .shouldBeInstanceOf<InputSource.Generated>()
    invocation.filterGraph shouldContain "[0:v]split=${passes.size}["
  }

  @Test
  fun `a looping clip's preview opens both its lists on their own clock`() {
    val invocation = loopingInvocationFor(loopingTrack())
    val paths = invocation.inputs.map { LOOPED_PATH }

    val previewed = invocation.previewArguments(TOOLCHAIN, FfmpegConfig(), paths, emptyList(), Duration.ZERO)

    previewed shouldNotContain "-start_at_zero"
    previewed.count { it == "concat" } shouldBe invocation.inputs.size
  }

  @Test
  fun `cuts a clip to the slots its span covers and holds its last frame into them`() {
    val laid = gridTrack(listOf(OFF_GRID_LENGTH))
    val slots = outputSlotsOf(laid.clips.single().span, FrameRate.of(GRID_RATE)).count()

    val graph = gridInvocationFor(laid).filterGraph

    graph shouldContain
      "setsar=r=1,setpts=expr=PTS+eq(PTS\\,PREV_INPTS)*ceil(${FrameRate.of(
        GRID_RATE,
      ).periodText}/TB),fps=fps=$GRID_RATE," +
      "tpad=stop_mode=clone:stop=2,trim=end_frame=$slots,setpts=expr=PTS-STARTPTS,format=pix_fmts=yuv420p[v0]"
  }

  @Test
  fun `cuts back to back clips to the slots between their snapped boundaries`() {
    val laid = gridTrack(List(3) { OFF_GRID_LENGTH })
    val counts = laid.clips.map { outputSlotsOf(it.span, FrameRate.of(GRID_RATE)).count() }
    withClue("every clip covers ${counts.first()} slots, so no seam moved") {
      (counts.distinct().size > 1) shouldBe true
    }

    val graph = gridInvocationFor(laid).filterGraph

    counts.forEachIndexed { index, slots ->
      graph shouldContain "trim=end_frame=$slots,setpts=expr=PTS-STARTPTS,format=pix_fmts=yuv420p[v$index]"
    }
    graph shouldContain "[v0][v1][v2]concat=n=3:v=1:a=0"
  }

  @Test
  fun `a join copies each frame out of the branch that drew it`() {
    val graph = gridInvocationFor(gridTrack(List(3) { 1.seconds })).filterGraph

    graph shouldContain "[v0][v1][v2]concat=n=3:v=1:a=0,copy,settb=expr=1/$GRID_RATE[vcat]"
  }

  @Test
  fun `a single clip is not copied`() {
    val graph = gridInvocationFor(gridTrack(listOf(1.seconds))).filterGraph

    graph shouldNotContain "concat"
    graph shouldNotContain "copy"
  }

  @Test
  fun `lays no picture for a clip that covers no slot and keeps its sound`() {
    val laid = gridTrack(listOf(1.seconds, UNDER_HALF_SLOT, 1.seconds))
    withClue("the middle clip covers a slot") {
      outputSlotsOf(laid.clips[1].span, FrameRate.of(GRID_RATE)).isEmpty() shouldBe
        true
    }

    val graph = gridInvocationFor(laid).filterGraph

    graph shouldContain "[v0][v2]concat=n=2:v=1:a=0"
    graph shouldNotContain "[1:v]"
    graph shouldContain "[a0c0][a0c1][a0c2]concat=n=3:v=0:a=1"
  }

  @Test
  fun `lays a looping clip's picture only on the passes that lay one`() {
    val passes =
      passesCovering(listOf(1.seconds), 2.seconds + UNDER_HALF_SLOT).map { pass ->
        loopedClip(start = Duration.ZERO, length = pass.length, offset = pass.offset, sourceIndex = pass.index)
      }
    val laid =
      ResolvedTrack(TrackContent.AudioAndVideo, looping = true, start = Duration.ZERO, clips = passes, layer = null)
    val pictured = passes.count { !outputSlotsOf(it.span, FrameRate.of(GRID_RATE)).isEmpty() }
    withClue("$pictured of ${passes.size} passes lay a picture") { (pictured in 2..<passes.size) shouldBe true }

    val invocation = gridInvocationFor(laid)
    val graph = invocation.filterGraph

    val read =
      invocation.inputs[0]
        .source
        .shouldBeInstanceOf<InputSource.OfPasses>()
        .read
    read.entries.size shouldBe pictured
    passes.indices.count { read.passWindow(it) != null } shouldBe pictured
    graph shouldContain "[0:v]split=$pictured["
    graph shouldContain "[1:a:0]asplit=${passes.size}["
    graph shouldContain "concat=n=$pictured:v=1:a=0"
    val heard =
      invocation.inputs[1]
        .source
        .shouldBeInstanceOf<InputSource.OfPasses>()
        .read
    heard.entries.size shouldBe passes.size
    graph shouldContain "[a1w${passes.lastIndex}]atrim="
  }

  @Test
  fun `leads a late track with the slots its start covers`() {
    val graph = gridInvocationFor(gridTrack(listOf(1.seconds), start = HALF_SLOT_START)).filterGraph

    graph shouldContain "tpad=start=${outputSlotOf(HALF_SLOT_START, FrameRate.of(GRID_RATE))}:color=0x000000"
  }

  @Test
  fun `lays no lead for a start short of half a slot`() {
    outputSlotOf(SHORT_START, FrameRate.of(GRID_RATE)) shouldBe 0L

    val graph = gridInvocationFor(gridTrack(listOf(1.seconds), start = SHORT_START)).filterGraph

    graph shouldNotContain "tpad=start"
  }

  private companion object {
    const val LOOP_RATE = 30

    val SEEKING_PASS: PassRead =
      PassListing.seeking(Duration.ZERO, relInOf(B_START)).read(ProvenEntry(landed = true, 2.seconds))
  }
}
