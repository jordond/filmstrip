package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSpec
import dev.jordond.filmstrip.ffmpeg.internal.lowering.LoopedRead
import dev.jordond.filmstrip.ffmpeg.internal.lowering.STRIDE_GUARD
import dev.jordond.filmstrip.ffmpeg.internal.lowering.listSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.loopedReadOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.passArguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.passStrideOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.relInOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.soundRelInOf
import dev.jordond.filmstrip.ffmpeg.internal.probe.AudioStart
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassListing
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassRead
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.probe.ProvenEntry
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.resolve
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LoopedReadTest {
  @Test
  fun `three passes of a whole clip lay three entries a stride apart`() {
    val read = loopedReadOf(PATH, listOf(true, true, true), LENGTH, WHOLE)

    read.stride shouldBe passStrideOf(LENGTH, WHOLE.origin)
    read.entries.size shouldBe 3
    read.entries.forEach {
      it.path shouldBe PATH
      it.inpoint shouldBe null
      it.outpoint shouldBe null
      it.duration shouldBe read.stride
    }
    val middle = read.passWindow(1).shouldNotBeNull()
    middle.start shouldBe read.stride
    middle.end shouldBe read.stride * 2
    middle.shift shouldBe read.stride
    read.passWindow(3) shouldBe null
  }

  @Test
  fun `a window in the middle of a source seeks every entry and counts each pass back from the seek`() {
    val read = loopedReadOf(PATH, listOf(true, true, true), LENGTH, SEEKING)

    read.entries.forEach {
      it.inpoint shouldBe SEEKING.inpoint
      it.outpoint shouldBe SEEKING.outpoint
    }
    val first = read.passWindow(0).shouldNotBeNull()
    first.start shouldBe Duration.ZERO
    first.shift shouldBe -SEEKING.origin
    val middle = read.passWindow(1).shouldNotBeNull()
    middle.shift shouldBe read.stride - SEEKING.origin
    // A frame the list hands out at the seek reads as the source time the seek went to.
    (middle.start - middle.shift) shouldBe SEEKING.origin
  }

  // A pass the run cut before its picture has no entry, so the pass after it reads the entry the list holds next.
  // The end of a pass on the list is the next entry's first frame, so a picture that stops short of the pass has the
  // end the file gives it written into every pass, the last one included.
  @Test
  fun `a picture that ends short of its pass holds every pass to where the file ends it`() {
    val pictureEnd = 2.seconds
    val short = PassListing.whole(Duration.ZERO, Duration.ZERO).read(ProvenEntry(landed = false, null, pictureEnd))
    val read = loopedReadOf(PATH, listOf(true, true, true), LENGTH, short)

    for (pass in 0..2) {
      val window = read.passWindow(pass).shouldNotBeNull()
      val sourceTime = "PTS-(${listSeconds(read.stride * pass)})/TB"
      window.pictureEnd shouldBe pictureEnd
      window
        .nodes()
        .last()
        .arguments
        .single()
        .value shouldBe
        "round(min($sourceTime,${listSeconds(pictureEnd)}/TB))"
    }
    val whole = loopedReadOf(PATH, listOf(true, true), LENGTH, WHOLE).passWindow(1).shouldNotBeNull()
    whole
      .nodes()
      .last()
      .arguments
      .single()
      .value shouldBe "round(PTS-(${listSeconds(whole.shift)})/TB)"
  }

  @Test
  fun `a pass that lays no picture has no entry and no window`() {
    val read = loopedReadOf(PATH, listOf(true, false, true), LENGTH, WHOLE)

    read.entries.size shouldBe 2
    read.passWindow(1) shouldBe null
    val last = read.passWindow(2).shouldNotBeNull()
    last.start shouldBe read.stride
    last.end shouldBe read.stride * 2
  }

  // A pass that opens at the file's start counts from the format's start, which a discontinuous format puts ahead
  // of the source's own clock. Every frame sits later on the list by that much, and the stride has to hold them.
  @Test
  fun `a source whose seek did not land opens at the file's start and its stride covers the late frames`() {
    val unlanded = PassListing.whole(FORMAT_START, EFFECTIVE_START).read(null)
    val read = loopedReadOf(PATH, listOf(true, true), WHOLE_SECONDS, unlanded)

    unlanded.origin shouldBeLessThan Duration.ZERO
    read.entries.forEach { it.inpoint shouldBe null }
    read.stride shouldBeGreaterThanOrEqualTo WHOLE_SECONDS - unlanded.origin + STRIDE_GUARD
    val second = read.passWindow(1).shouldNotBeNull()
    second.shift shouldBe read.stride - unlanded.origin
    // The source's last tick still lands inside its own pass.
    (WHOLE_SECONDS - unlanded.origin) shouldBeLessThan read.stride
  }

  @Test
  fun `a stride is whole seconds and clears the source by the guard`() {
    listOf(LENGTH, WHOLE_SECONDS, 1.microseconds).forEach { length ->
      val stride = passStrideOf(length, Duration.ZERO)

      stride shouldBe stride.inWholeSeconds.seconds
      stride shouldBeGreaterThanOrEqualTo length + STRIDE_GUARD
      stride shouldBeLessThan length + STRIDE_GUARD + 1.seconds
    }
    passStrideOf(LENGTH, SEEKING.origin) shouldBe passStrideOf(LENGTH, Duration.ZERO)
  }

  @Test
  fun `the seek goes to the whole second at or below the opening`() {
    relInOf(4_500.milliseconds) shouldBe 4.seconds
    relInOf(4.seconds) shouldBe 4.seconds
    relInOf(999.milliseconds) shouldBe Duration.ZERO
    relInOf(Duration.ZERO) shouldBe Duration.ZERO
  }

  @Test
  fun `a sound's passes are cut with the audio filters on the same clock as the picture's`() {
    val sound = PassStream.Sound(index = 1)
    val read = loopedReadOf(PATH, listOf(true, true, true), LENGTH, SEEKING, sound)
    val picture = loopedReadOf(PATH, listOf(true, true, true), LENGTH, SEEKING)

    read.stream shouldBe sound
    read.entries.size shouldBe 3
    val window = read.passWindow(1).shouldNotBeNull()
    window.shift shouldBe picture.passWindow(1)!!.shift
    window.nodes().map { it.name } shouldBe listOf("atrim", "asetpts")
    window
      .nodes()
      .last()
      .arguments
      .single()
      .value shouldBe "round(PTS-(${listSeconds(window.shift)})/TB)"
    picture.passWindow(1)!!.nodes().map { it.name } shouldBe listOf("trim", "setpts")
  }

  // A millisecond clock names a packet's first sample to within 44 samples at 44.1 kHz, a 90 kHz one exactly.
  @Test
  fun `a sound seeks like the picture only when its clock counts every sample`() {
    soundRelInOf(AudioStart(1, Duration.ZERO, countsEverySample = true), 40_370.milliseconds) shouldBe 40.seconds
    soundRelInOf(AudioStart(1, Duration.ZERO, countsEverySample = true), 999.milliseconds) shouldBe Duration.ZERO
    soundRelInOf(AudioStart(1, Duration.ZERO, countsEverySample = false), 40_370.milliseconds) shouldBe null
  }

  @Test
  fun `a list of passes opens through the concat demuxer with its timestamps left alone`() {
    val passes = InputSpec(InputSource.OfPasses(PATH, PATH, loopedReadOf(PATH, listOf(true, true), LENGTH, WHOLE)))

    passes.passArguments() shouldBe listOf("-seek_timestamp", "1", "-f", "concat", "-safe", "0")
    InputSpec(InputSource.OfPath(PATH)).passArguments().shouldBeEmpty()
  }

  @Test
  fun `resolving a list of passes writes the list and still names the file it reads`() {
    val scratch = Scratch.create()
    try {
      val read: LoopedRead = loopedReadOf(QUOTED, listOf(true, true), LENGTH, SEEKING)
      val resolved = scratch.resolve(InputSource.OfPasses(QUOTED, "a clip", read))

      resolved.path shouldEndWith ".ffconcat"
      resolved.source shouldBe "a clip"
      resolved.file shouldBe QUOTED
      SystemFileSystem.source(Path(resolved.path)).buffered().use { it.readString() } shouldBe read.listText()
    } finally {
      scratch.delete()
    }
  }

  private companion object {
    const val PATH = "/clips/long.mp4"
    const val QUOTED = "/clips/it's a clip.mp4"
    val LENGTH = 12_033.milliseconds
    val WHOLE_SECONDS = 2.seconds
    val FORMAT_START = 1_445_333.microseconds
    val EFFECTIVE_START = 1_466_667.microseconds
    val WHOLE = PassListing.whole(Duration.ZERO, Duration.ZERO).read(null)
    val SEEKING: PassRead =
      PassListing.seeking(Duration.ZERO, relInOf(4_500.milliseconds)).read(ProvenEntry(landed = true, 2.seconds))
  }
}
