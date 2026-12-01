package dev.jordond.filmstrip.ffmpeg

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

/**
 * How laid passes lower onto the output frame grid: looping tracks, the slots a span covers, and the
 * lead ahead of a late track.
 */
class GraphSlotLoweringTest : GraphLoweringCase() {
  // A looping track names the same clip once per pass, and one decoder per pass would mean opening the same file
  // five times for a run of two. The picture is read once a pass off one list, and the sound off a list of its own.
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
      // Anchored on the pad, since "split=n" is a substring of "asplit=n" and either assertion
      // alone would then be carried by the other node.
      invocation.filterGraph shouldContain "[$picture:v]split=$passes"
      invocation.filterGraph shouldContain "[$sound:a:0]asplit=$passes"
    }
  }

  // -stream_loop carries each repeat at rising timestamps, which is what used to make an atrim
  // written for the clip's own window drop every pass after the first.
  @Test
  fun `a looping track asks ffmpeg for no stream loop`() {
    val invocation = loopingInvocationFor(loopingTrack())
    val paths = invocation.inputs.map { "/clips/source.mp4" }

    invocation.arguments(TOOLCHAIN, FfmpegConfig(), paths, emptyList(), "/out.mp4").shouldNotContain("-stream_loop")
  }

  // Every pass cuts its own stride of the list, counts its frames back to source time, and then reads them the way
  // a clip laid once does, the cut last pass included. The sound cuts its own list by the windows proven for it.
  @Test
  fun `every laid pass opens on its own window of the list and reads it in source time`() {
    val laid = loopingTrack()

    listOf(WHOLE_PASS to SEEKING_PASS, SEEKING_PASS to WHOLE_PASS).forEach { (proven, soundProven) ->
      val invocation = loopingInvocationFor(listOf(laid), proven, soundProven)
      val graph = invocation.filterGraph
      val passes = mutableMapOf<Int, Int>()
      laid.clips.forEach { clip ->
        // The track is the first, so its inputs open in the order its clips first appear, a list and then a plain
        // input for each.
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

  // What the passes ask of the source covers every pass's own read, so the one entry proven for it serves them all.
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
  fun `a looping clip lowered with no read of its passes is refused`() {
    val negotiated = loopingCompositionFor(listOf(loopingTrack()))

    shouldThrow<IllegalStateException> { GraphLowering(negotiated, hdrPixelFormat = null).build() }
  }

  // A clip laid once reads its input the way it always has and asks nothing of its source.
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

  // A solid's frames are one shared picture, so its passes split one generated input and ask nothing.
  @Test
  fun `a looping solid splits one generated input`() {
    val solid = MediaSource.Solid(0xFF308020.toInt(), 1.seconds)
    val passes =
      passesCovering(listOf(1.seconds), 3.seconds).map { pass ->
        loopedClip(Duration.ZERO, pass.length, pass.offset, pass.index, source = solid)
      }
    val laid = ResolvedTrack(TrackContent.Video, looping = true, start = Duration.ZERO, clips = passes)
    val negotiated = gridCompositionFor(laid)

    negotiated.loopedAsks().shouldBeEmpty()
    val invocation = GraphLowering(negotiated, hdrPixelFormat = null).build()
    invocation.inputs
      .first()
      .source
      .shouldBeInstanceOf<InputSource.Generated>()
    invocation.filterGraph shouldContain "[0:v]split=${passes.size}["
  }

  // -start_at_zero would take each list's pre-roll off its clock and move every pass off the window cut from it.
  @Test
  fun `a looping clip's preview opens both its lists on their own clock`() {
    val invocation = loopingInvocationFor(loopingTrack())
    val paths = invocation.inputs.map { LOOPED_PATH }

    val previewed = invocation.previewArguments(TOOLCHAIN, FfmpegConfig(), paths, emptyList(), Duration.ZERO)

    previewed shouldNotContain "-start_at_zero"
    previewed.count { it == "concat" } shouldBe invocation.inputs.size
  }

  // A clip's frames are cut to the slots its span covers on the output grid, and its last frame is
  // cloned ahead of the cut so a span that runs past the source still has a frame for every slot.
  // A branch ending on its last frame's own time has that end moved a slot on ahead of fps.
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

  // Three clips of 1.010 s meet on either side of a half slot, so the middle one covers a slot more
  // than the two either side of it. Rounding each clip's own length instead gives all three the same
  // count and loses a slot by the end of the third.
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

  // A branch's frames come out of pools ffmpeg keeps until the graph closes, each as large as the most frames it had
  // out at once. Frames waiting on the encoder would size every branch's pools, so the join copies them into one.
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

  // A clip between two others that reaches no point half way between two slots covers none of them,
  // so it lays no picture at all. Its sound is exact rather than snapped, so the audio still joins it.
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

  // A looping pass the run cuts to under half a slot lays no picture, so it has no entry on the list and no window,
  // and the split its passes read their pictures from has one outlet fewer than the one they read their sound from.
  // An outlet nothing reads is a graph ffmpeg refuses to run. The short pass still plays its own window of the sound.
  @Test
  fun `lays a looping clip's picture only on the passes that lay one`() {
    val passes =
      passesCovering(listOf(1.seconds), 2.seconds + UNDER_HALF_SLOT).map { pass ->
        loopedClip(start = Duration.ZERO, length = pass.length, offset = pass.offset, sourceIndex = pass.index)
      }
    val laid = ResolvedTrack(TrackContent.AudioAndVideo, looping = true, start = Duration.ZERO, clips = passes)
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

  // The gap ahead of a late track is the slots its start covers, the count the browser encodes and
  // Apple inserts, rather than a duration ffmpeg rounds for itself. Half a slot rounds up onto one.
  @Test
  fun `leads a late track with the slots its start covers`() {
    val graph = gridInvocationFor(gridTrack(listOf(1.seconds), start = HALF_SLOT_START)).filterGraph

    graph shouldContain "tpad=start=${outputSlotOf(HALF_SLOT_START, FrameRate.of(GRID_RATE))}:color=0x000000"
  }

  // A start short of half a slot rounds down onto the first slot, so there is no gap to lay.
  @Test
  fun `lays no lead for a start short of half a slot`() {
    outputSlotOf(SHORT_START, FrameRate.of(GRID_RATE)) shouldBe 0L

    val graph = gridInvocationFor(gridTrack(listOf(1.seconds), start = SHORT_START)).filterGraph

    graph shouldNotContain "tpad=start"
  }

  private companion object {
    const val LOOP_RATE = 30

    // An entry that seeks a second into its source and stops two seconds on.
    val SEEKING_PASS: PassRead =
      PassListing.seeking(Duration.ZERO, relInOf(B_START)).read(ProvenEntry(landed = true, 2.seconds))
  }
}
