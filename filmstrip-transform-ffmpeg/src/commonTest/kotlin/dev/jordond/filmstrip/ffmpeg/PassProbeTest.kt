package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ffmpeg.internal.probe.MAX_REORDER
import dev.jordond.filmstrip.ffmpeg.internal.probe.PASS_PROBE_MARGIN
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassListing
import dev.jordond.filmstrip.ffmpeg.internal.probe.PassStream
import dev.jordond.filmstrip.ffmpeg.internal.probe.ProvenEntry
import dev.jordond.filmstrip.ffmpeg.internal.probe.parsePassPackets
import dev.jordond.filmstrip.ffmpeg.internal.probe.passProbeArguments
import dev.jordond.filmstrip.ffmpeg.internal.probe.provenEntry
import dev.jordond.filmstrip.ffmpeg.internal.process.FfmpegVersion
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PassProbeTest {
  @Test
  fun `reads packets with a trailing field and ones that name no time`() {
    val packets =
      parsePassPackets(
        "video,0,0.021333,-0.045333,0.033333,K__,\naudio,1,0.000000,0.000000,0.021333,K__\nvideo,0,N/A,N/A,N/A,___\n",
      )

    packets.map { it.isVideo } shouldBe listOf(true, false, true)
    packets.map { it.stream } shouldBe listOf(0, 1, 0)
    packets.map { it.isKey } shouldBe listOf(true, true, false)
    packets[0].pts shouldBe 21_333.microseconds
    packets[0].dts shouldBe (-45_333).microseconds
    packets[2].pts shouldBe null
    packets[2].dts shouldBe null
    packets[0].duration shouldBe 33_333.microseconds
    packets[2].duration shouldBe null
  }

  // A file ends its picture where the last frame stops showing, in display order, whatever is read after it.
  @Test
  fun `a picture that stops under the end ends where its last packet stops showing`() {
    val short = listing(video(0, 0, key = true), video(80, 40), video(40, 80), audio(500), audio(1_500))

    proven(short).pictureEnd shouldBe 80.milliseconds + FRAME
    proven(short, end = 80.milliseconds + FRAME).pictureEnd shouldBe 80.milliseconds + FRAME
  }

  @Test
  fun `a picture showing at or past the end has no end to hold`() {
    val running = listing(video(0, 0, key = true), video(40, 40), video(80, 80))

    proven(running, end = 80.milliseconds).pictureEnd shouldBe null
    proven(running, end = 60.milliseconds).pictureEnd shouldBe null
  }

  @Test
  fun `a last packet that names no length proves no end`() {
    proven(listing(video(0, 0, key = true), video(40, 40, lasts = null))).pictureEnd shouldBe null
  }

  @Test
  fun `a first picture packet that is a key frame at or before the opening lands`() {
    proven(listing(video(0, 0, key = true), video(40, 40)), opening = 20.milliseconds).landed shouldBe true
    proven(listing(video(0, 0, key = true), video(40, 40)), opening = Duration.ZERO).landed shouldBe true
  }

  @Test
  fun `a first picture packet that is not a key frame does not land`() {
    proven(listing(audio(0), video(0, 0), video(40, 40, key = true)), opening = 80.milliseconds).landed shouldBe false
  }

  @Test
  fun `a key frame after the opening does not land`() {
    proven(listing(video(40, 40, key = true), video(80, 80)), opening = 20.milliseconds).landed shouldBe false
  }

  @Test
  fun `a listing with no picture proves nothing`() {
    val entry = proven(listing(audio(0), audio(20)), opening = Duration.ZERO)

    entry.landed shouldBe false
    entry.outpoint shouldBe null
  }

  // The list stops an entry at the first packet at or past its outpoint, so the last packet kept sits just under it.
  @Test
  fun `a later packet decoding at or past the end proves the last one and the outpoint sits just past it`() {
    val text = listing(video(0, 0, key = true), video(40, 40), video(80, 80), video(120, 120))
    val entry = proven(text, end = 80.milliseconds)

    entry.outpoint shouldBe LAST_KEPT + 1.microseconds
    entry.outpoint!! shouldBeGreaterThan LAST_KEPT
  }

  // A picture held back shows under the end after a packet that shows past it was read, and both are kept.
  @Test
  fun `a held back picture under the end keeps the packet read ahead of it`() {
    val text =
      listing(
        video(0, -80, key = true),
        video(120, -40),
        video(40, 0),
        video(80, 40),
        video(160, 80),
        video(200, 120),
      )
    val entry = proven(text, end = 100.milliseconds)

    entry.outpoint shouldBe LAST_KEPT + 1.microseconds
  }

  @Test
  fun `audio read ahead of the last picture packet lifts the outpoint above it`() {
    val text = listing(video(0, 0, key = true), audio(1_000), video(40, 40), audio(1_020), video(80, 80))
    val entry = proven(text, end = 80.milliseconds)

    entry.outpoint shouldBe 1_000.milliseconds + 1.microseconds
  }

  @Test
  fun `a window at the end of the file has no packet past it and no outpoint`() {
    proven(listing(video(0, 0, key = true), video(40, 40)), end = 80.milliseconds).outpoint shouldBe null
  }

  @Test
  fun `a stream with no decode times is proven by the reorder ceiling of packets and not by one fewer`() {
    fun untimed(following: Int): ProvenEntry {
      val pictures = listOf(video(0, null, key = true), video(40, null)) + List(following) { video(80 + it * 40, null) }
      return proven(listing(audio(0), *pictures.toTypedArray(), audio(20)), end = 80.milliseconds)
    }

    untimed(MAX_REORDER).outpoint shouldBe 1.microseconds
    untimed(MAX_REORDER - 1).outpoint shouldBe null
  }

  @Test
  fun `a stream with no decode times and no other stream has nothing to stop on`() {
    val pictures = listOf(video(0, null, key = true)) + List(MAX_REORDER) { video(80 + it * 40, null) }

    proven(listing(*pictures.toTypedArray()), end = 80.milliseconds).outpoint shouldBe null
  }

  @Test
  fun `only the first picture stream counts`() {
    val text = listing("video,2,0.000000,0.000000,___", video(0, 0, key = true), video(40, 40))

    proven(text, opening = Duration.ZERO).landed shouldBe true
  }

  @Test
  fun `a sound lands on its first packet at or before the opening`() {
    val text = listing(video(0, 0, key = true), audio(500), audio(520))

    proven(text, opening = 500.milliseconds, stream = SOUND).landed shouldBe true
    proven(text, opening = 510.milliseconds, stream = SOUND).landed shouldBe true
    proven(text, opening = 499.milliseconds, stream = SOUND).landed shouldBe false
  }

  // A picture packet read after the sound's last one is cut, which costs nothing since only the sound is read.
  @Test
  fun `a later sound packet at or past the end proves the last one and the outpoint sits just past it`() {
    val text = listing(audio(0), video(0, 0, key = true), audio(980), video(990, 990), audio(1_000), audio(1_020))
    val entry = proven(text, end = 1.seconds, stream = SOUND)

    entry.outpoint shouldBe 980.milliseconds + 1.microseconds
    entry.pictureEnd shouldBe null
  }

  @Test
  fun `a sound with no packet at or past the end proves no outpoint`() {
    proven(listing(audio(0), audio(980)), end = 1.seconds, stream = SOUND).outpoint shouldBe null
  }

  @Test
  fun `a listing with no packet of the sound's stream proves nothing`() {
    val entry = proven(listing(video(0, 0, key = true), audio(0)), stream = PassStream.Sound(index = 2))

    entry.landed shouldBe false
    entry.outpoint shouldBe null
  }

  @Test
  fun `a picture listing ignores the sound`() {
    val text = listing(audio(0), video(40, 40, key = true), video(80, 80), audio(2_000))

    proven(text, opening = 20.milliseconds).landed shouldBe false
    proven(text, opening = 40.milliseconds).landed shouldBe true
  }

  @Test
  fun `a seeking entry counts from its inpoint and a whole one from the format's start`() {
    val seeking = PassListing.seeking(EFFECTIVE, REL_IN)
    val whole = PassListing.whole(FORMAT, EFFECTIVE)
    val proven = ProvenEntry(landed = true, outpoint = 3.seconds)

    seeking.inpoint shouldBe EFFECTIVE + REL_IN
    seeking.listed(REL_IN + 1.seconds) shouldBe 1.seconds
    seeking.read(proven).outpoint shouldBe seeking.inpoint!! + proven.outpoint!!
    seeking.read(proven).origin shouldBe REL_IN

    whole.inpoint shouldBe null
    whole.listed(Duration.ZERO) shouldBe EFFECTIVE - FORMAT
    whole.read(proven).outpoint shouldBe FORMAT + proven.outpoint!!
    whole.read(proven).origin shouldBe FORMAT - EFFECTIVE
    whole.read(null).outpoint shouldBe null
    val short = ProvenEntry(landed = true, outpoint = null, pictureEnd = 2.seconds)
    seeking.read(short).pictureEnd shouldBe REL_IN + 2.seconds
    whole.read(short).pictureEnd shouldBe FORMAT - EFFECTIVE + 2.seconds
    whole.read(proven).pictureEnd shouldBe null
  }

  @Test
  fun `the listing reads through the concat demuxer to the margin past the end`() {
    val toolchain = Toolchain("ffmpeg", "ffprobe", FfmpegVersion("ffmpeg version 9.0.1", 9, 0), emptySet(), emptySet())
    val arguments = passProbeArguments(toolchain, "/tmp/pass.ffconcat", 2.seconds)

    arguments.first() shouldBe "ffprobe"
    arguments.last() shouldBe "/tmp/pass.ffconcat"
    arguments shouldContainInOrder listOf("-f", "concat", "-safe", "0")
    arguments shouldContainInOrder listOf("-read_intervals", "%" + secondsOf(2.seconds + PASS_PROBE_MARGIN))
  }

  private companion object {
    val LAST_KEPT = 40.milliseconds
    val FRAME = 40.milliseconds
    val FORMAT = 1_445_333.microseconds
    val EFFECTIVE = 1_466_667.microseconds
    val REL_IN = 4.seconds
    val SOUND = PassStream.Sound(index = 1)

    fun proven(
      text: String,
      opening: Duration = Duration.ZERO,
      end: Duration = 1.seconds,
      stream: PassStream = PassStream.Picture,
    ): ProvenEntry = provenEntry(parsePassPackets(text), opening, end, stream)

    fun listing(vararg lines: String): String = lines.joinToString("\n")

    fun video(
      pts: Int,
      dts: Int?,
      key: Boolean = false,
      lasts: Duration? = FRAME,
    ): String =
      listOf(
        "video",
        "0",
        secondsOf(pts.milliseconds),
        dts?.let { secondsOf(it.milliseconds) } ?: "N/A",
        lasts?.let { secondsOf(it) } ?: "N/A",
        if (key) "K__" else "___",
      ).joinToString(",")

    fun audio(at: Int): String = "audio,1,${secondsOf(at.milliseconds)},${secondsOf(at.milliseconds)},0.021333,K__"

    fun secondsOf(time: Duration): String {
      val micros = time.absoluteValue.inWholeMicroseconds
      val sign = if (time.isNegative()) "-" else ""
      return "$sign${micros / 1_000_000}.${(micros % 1_000_000).toString().padStart(6, '0')}"
    }
  }
}
