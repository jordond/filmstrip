package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.diagnostics.DiagnosticListener
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.LayerPlacement
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.export.HdrMode
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionFeed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionPass
import dev.jordond.filmstrip.ffmpeg.internal.motion.NutStream
import dev.jordond.filmstrip.ffmpeg.internal.motion.rawFormatNamed
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionChannels
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionFeeds
import dev.jordond.filmstrip.ffmpeg.internal.process.MotionRun
import dev.jordond.filmstrip.ffmpeg.internal.process.ProcessSecret
import dev.jordond.filmstrip.ffmpeg.internal.process.Scratch
import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.ffmpeg.internal.process.bindLoopbackMotion
import dev.jordond.filmstrip.ffmpeg.internal.process.bindMotionChannels
import dev.jordond.filmstrip.ffmpeg.internal.process.bindUnixMotion
import dev.jordond.filmstrip.ffmpeg.internal.process.openMotionFeeds
import dev.jordond.filmstrip.ffmpeg.support.FilterFrames
import dev.jordond.filmstrip.ffmpeg.support.Moves
import dev.jordond.filmstrip.ffmpeg.support.MovingFootage
import dev.jordond.filmstrip.ffmpeg.support.alphaRampClip
import dev.jordond.filmstrip.ffmpeg.support.hostFfmpeg
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.StandardProtocolFamily
import java.net.URI
import java.net.UnixDomainSocketAddress
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class FfmpegMotionFeedMediaTest {
  private val fixtures = File(System.getProperty("filmstrip.fixtures").orEmpty())
  private val draw = FilterFrames(Moves.RESOLVER)
  private val opened = mutableListOf<Scratch>()

  @AfterTest
  fun clean() = opened.forEach { it.delete() }

  @Test
  fun `a feed hands on the frames and times it read`() {
    val clip = fixture("ntsc_2997.mp4")
    listOf("yuv420p", "yuv444p12le", "gbrp", "yuva420p10le", "gray").forEach { format ->
      val file = File.createTempFile("motion", ".nut").apply { deleteOnExit() }
      val command = listOf(hostFfmpeg, "-nostdin", "-y", "-v", "error", "-i", clip.path, "-map", "0:v")
      run(
        command + listOf("-pix_fmt", format, "-fps_mode", "passthrough", "-enc_time_base", "demux") +
          listOf("-c:v", "rawvideo", "-f", "nut", file.path),
      )
      val raw = output(command + listOf("-pix_fmt", format, "-fps_mode", "passthrough", "-f", "rawvideo", "-"))
      val stamps =
        output(
          listOf(hostFfprobe(), "-v", "error", "-select_streams", "v", "-show_entries", "packet=pts_time") +
            listOf("-of", "csv=p=0", file.path),
        ).decodeToString().lines().mapNotNull { it.trim(',', ' ').toDoubleOrNull() }

      val stream = NutStream(file.inputStream().buffered())
      val parts = generateSequence { stream.next() }.toList()
      val copy = ByteArrayOutputStream()
      parts.forEach { part ->
        copy.write(part.head)
        part.frame?.let { copy.write(it) }
      }
      val frames = parts.filter { it.frame != null }

      withClue(format) {
        stream.size shouldBe Size(320, 240)
        copy.toByteArray().contentEquals(file.readBytes()) shouldBe true
        frames.map { it.elided + it.frame.shouldNotBeNull() }.reduce(ByteArray::plus).contentEquals(raw) shouldBe true
        frames.map { it.time.inWholeMilliseconds } shouldBe stamps.map { (it * 1000 + 1e-6).toLong() }
      }
    }
  }

  @Test
  fun `a feed with nothing to blur draws what the file draws`() =
    runBlocking<Unit> {
      val rotated = File.createTempFile("rotated", ".mp4").apply { deleteOnExit() }
      run(
        listOf(hostFfmpeg, "-y", "-v", "error", "-display_rotation", "90", "-i", fixture("export_landscape.mp4").path) +
          listOf("-c", "copy", rotated.path),
      )
      val uneven =
        MovingFootage(List(20) { listOf(20, 55, 33, 130)[it % 4] }.runningFold(0, Int::plus).map { it.milliseconds })
      val files =
        listOf("ntsc_2997.mp4", "export_portrait.mp4", "vp9_opus_webm.webm")
          .map { MediaSource.ofPath(fixture(it).path) }
      listOf("ntsc_bframes_ts.ts", "three_audio_ts.ts").forEach { name ->
        withClue(name) {
          assertSame(opens = listOf(Duration.ZERO)) {
            Clip(MediaSource.ofPath(fixture(name).path), effects = listOf(it))
          }
        }
      }
      (files + MediaSource.ofPath(rotated.path) + uneven.sharp).forEach { source ->
        withClue(source) {
          assertSame { Clip(source, effects = listOf(it)) }
          assertSame {
            Clip(source, trim = TimeRange(300.milliseconds, 1.seconds), effects = listOf(it))
          }
          assertSame { Clip(source, speed = ClipSpeed.Constant(0.7), effects = listOf(it)) }
        }
      }
    }

  @Test
  fun `a feed keeps the depth and the alpha of its source`() =
    runBlocking<Unit> {
      listOf("yuv422p10le" to "tv", "yuv444p" to "pc").forEach { (format, range) ->
        val source =
          draw
            .clipOf(
              320,
              180,
              { x -> doubleArrayOf(x, 0.5 + 0.4 * sin(x * 20), 1 - x) },
              pixelFormat = format,
              range = range,
            ).source
        withClue(format) { assertSame(count = 6) { Clip(source, effects = listOf(it)) } }
      }
      val sd = draw.clipOf(320, 180, { x -> doubleArrayOf(x, 0.5, 1 - x) }, onSmpteC = true).source
      assertSame(count = 6) { Clip(sd, effects = listOf(it)) }
      val translucent = draw.alphaRampClip(320, 180).source
      assertSame(count = 6) { Clip(translucent, effects = listOf(it)) }
    }

  @Test
  fun `a feed tone maps and keeps hdr the way the file does`() =
    runBlocking<Unit> {
      listOf("export_hdr.mp4", "export_hdr_hlg.mp4").forEach { name ->
        listOf(HdrMode.ToneMapToSdr, HdrMode.KeepHdr).forEach { hdr ->
          withClue("$name $hdr") {
            assertSame(count = 4, spec = ExportSpec(hdr = hdr)) {
              Clip(MediaSource.ofPath(fixture(name).path), effects = listOf(it))
            }
          }
        }
      }
    }

  @Test
  fun `a transport stream's sound and picture stay together`() =
    runBlocking<Unit> {
      listOf("three_audio_ts.ts", "ntsc_bframes_ts.ts").forEach { name ->
        val written =
          listOf(Moves.STILL, Moves.HARDLY).map { look ->
            val out = File.createTempFile("together", ".mp4").apply { deleteOnExit() }
            val clip = Clip(MediaSource.ofPath(fixture(name).path), effects = listOf(look))
            draw.exportStatuses(draw.composition(listOf(clip)), out).last().shouldBeInstanceOf<ExportStatus.Success>()
            out
          }
        withClue(name) {
          val (still, fed) = written.map { packetsOf(it, "v") to packetsOf(it, "a") }
          fed shouldBe still
        }
      }
    }

  @Test
  fun `a transport stream's late sound stays late`() =
    runBlocking<Unit> {
      val late = File.createTempFile("late", ".ts").apply { deleteOnExit() }
      run(
        listOf(hostFfmpeg, "-nostdin", "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=320x180:r=25:d=2") +
          listOf("-itsoffset", "0.5", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=1.5") +
          listOf("-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-ac", "2", late.path),
      )
      val (still, fed) =
        listOf(Moves.STILL, Moves.HARDLY).map { look ->
          val out = File.createTempFile("late", ".mp4").apply { deleteOnExit() }
          val clip = Clip(MediaSource.ofPath(late.path), effects = listOf(look))
          draw.exportStatuses(draw.composition(listOf(clip)), out).last().shouldBeInstanceOf<ExportStatus.Success>()
          output(listOf(hostFfmpeg, "-v", "error", "-i", out.path, "-map", "0:a", "-f", "framemd5", "-"))
        }

      fed shouldBe still
    }

  @Ignore
  @Test
  fun `footage blurs the same over a loopback port`() =
    runBlocking<Unit> {
      val looped = FilterFrames(Moves.RESOLVER, bindMotion = { _, count -> bindLoopbackMotion(count) })
      val footage = MovingFootage(MovingFootage.timesAt(25, 25))
      val composition = draw.composition(listOf(Clip(footage.sharp, effects = listOf(Moves.FULL))))

      listOf(Duration.ZERO, 400.milliseconds).forEach { at ->
        val sent = draw.frames(composition, at, 6)
        looped.frames(composition, at, 6).forEachIndexed { slot, frame ->
          withClue("$slot past $at") { frame.contentEquals(sent[slot]) shouldBe true }
        }
      }
      val translucent = Clip(draw.alphaRampClip(320, 180).source, effects = listOf(Moves.FULL))
      looped.frames(draw.composition(listOf(translucent)), Duration.ZERO, 3) shouldHaveSize 3
      val out = File.createTempFile("looped", ".mp4").apply { deleteOnExit() }
      val before = scratches()
      looped.exportStatuses(composition, out).last().shouldBeInstanceOf<ExportStatus.Success>()
      (scratches() - before).shouldBeEmpty()
    }

  @Test
  fun `a build with no unix sockets reads its clips off the loopback past any proxy`() =
    runBlocking<Unit> {
      val proxied =
        FilterFrames(
          Moves.RESOLVER,
          bindMotion = ::bindMotionChannels,
          config =
            wrapped(
              "case \"$*\" in *-protocols*) $hostFfmpeg \"$@\" | grep -v unix; exit 0;; esac\n" +
                "export http_proxy=http://127.0.0.1:9\nunset no_proxy\n",
            ),
        )
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      val composition = draw.composition(listOf(Clip(footage.sharp, effects = listOf(Moves.FULL))))
      val sent = draw.frames(composition, Duration.ZERO, 8)

      proxied.frames(composition, Duration.ZERO, 8).forEachIndexed { slot, frame ->
        withClue(slot) { frame.contentEquals(sent[slot]) shouldBe true }
      }
    }

  @Test
  fun `what lets ffmpeg in over the loopback is in no command, detail or error`() =
    runBlocking<Unit> {
      val secrets = mutableListOf<ProcessSecret>()
      val details = mutableListOf<String>()
      val spawned = File.createTempFile("spawned", ".txt").apply { deleteOnExit() }
      val frames =
        FilterFrames(
          Moves.RESOLVER,
          listener = DiagnosticListener { event -> event.detail.values.forEach { details += it } },
          bindMotion = { _, count ->
            bindLoopbackMotion(count).also { secrets += it.shouldNotBeNull().secret.shouldNotBeNull() }
          },
          config =
            wrapped(
              "case \"$*\" in *ipfs://*) echo \"$*\" >> ${spawned.path}; " +
                "echo \"could not open \${IPFS_GATEWAY}ipfs/0\" >&2; exit 7;; esac\n",
            ),
        )
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      val composition = frames.composition(listOf(Clip(footage.sharp, effects = listOf(Moves.FULL))))
      val out = File.createTempFile("secret", ".mp4").apply { deleteOnExit() }

      val failed = frames.exportStatuses(composition, out).last().shouldBeInstanceOf<ExportStatus.Failure>()
      val preview = frames.opened(composition)
      preview.next().shouldBeNull()
      preview.exitStatus() shouldBe 7
      val errors = listOf(failed.error.message.orEmpty(), preview.errors())
      preview.close()

      val commands = spawned.readLines()
      commands shouldHaveSize 2
      details.filter { "ipfs://0" in it } shouldHaveSize 2
      errors.forEach { it shouldContain "could not open http://127.0.0.1:" }
      val tokens = secrets.map { URI(it.value).path.trim('/') }
      tokens.toSet() shouldHaveSize 2
      tokens.forEach { token -> (commands + details + errors).filter { token in it }.shouldBeEmpty() }
    }

  @Test
  fun `a wrong caller on the loopback is refused without ending the feed`() =
    runBlocking<Unit> {
      val whole = nut(4)
      var secret: ProcessSecret? = null
      val (feeds, _) =
        opened(listOf("cat", whole.path), shutter = FULL_SHUTTER / 10_000) { count ->
          bindLoopbackMotion(count).also { secret = it?.secret }
        }
      val address = URI("${secret.shouldNotBeNull().value}ipfs/0")
      val client = HttpClient.newHttpClient()
      val ask = { path: String ->
        client.send(HttpRequest.newBuilder(address.resolve(path)).build(), BodyHandlers.ofByteArray())
      }

      ask("/${"0".repeat(64)}/ipfs/0").statusCode() shouldBe 404
      feeds.failure().shouldBeNull()
      val read = ask(address.path)

      read.statusCode() shouldBe 200
      read.body().contentEquals(whole.readBytes()) shouldBe true
      feeds.failure().shouldBeNull()
      feeds.close()
    }

  @Test
  fun `a build with no socket at all draws moving footage sharp and says so`() =
    runBlocking<Unit> {
      val bare =
        FilterFrames(
          Moves.RESOLVER,
          config =
            wrapped(
              "case \"$*\" in *-protocols*) printf 'Input:\\n  file\\nOutput:\\n  file\\n'; exit 0;; esac\n",
            ),
        )
      val source = MovingFootage(MovingFootage.timesAt(25, 4)).sharp
      val verdicts =
        listOf(Moves.FULL, Moves.STILL).map {
          bare.engine.plan(bare.composition(listOf(Clip(source, effects = listOf(it)))), ExportSpec())
        }

      verdicts[0]
        .shouldBeInstanceOf<Verdict.Degraded>()
        .adjustments
        .filter { it.kind == AdjustmentKind.EffectApproximated }
        .map { it.requested } shouldBe listOf(Moves.FULL.id.value)
      verdicts[1].shouldBeInstanceOf<Verdict.Capable>()
    }

  @Test
  fun `a clip whose sound outlasts its picture plays on past it`() =
    runBlocking<Unit> {
      val file = File.createTempFile("outlasts", ".mp4").apply { deleteOnExit() }
      run(
        listOf(hostFfmpeg, "-nostdin", "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=320x180:r=25:d=1") +
          listOf("-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2", "-c:v", "libx264") +
          listOf("-pix_fmt", "yuv420p", "-c:a", "aac", "-ac", "2", file.path),
      )
      val source = MediaSource.ofPath(file.path)
      val next = MovingFootage(MovingFootage.timesAt(25, 25)).sharp
      listOf(null, TimeRange(1.4.seconds, 2.seconds)).forEach { trim ->
        val (still, fed) =
          listOf(Moves.STILL, Moves.HARDLY).map { look ->
            draw.composition(
              listOf(Clip(source, trim = trim, effects = listOf(look)), Clip(next, effects = listOf(look))),
            )
          }
        val ats = if (trim == null) listOf(1.5.seconds, 1.8.seconds) else listOf(Duration.ZERO, 200.milliseconds)
        ats.forEach { at ->
          val expected = draw.frames(still, at, 20)
          draw.frames(fed, at, 20).forEachIndexed { slot, frame ->
            withClue("$trim, $slot past $at") { frame.contentEquals(expected[slot]) shouldBe true }
          }
        }
        val written =
          listOf(still, fed).map { composition ->
            val out = File.createTempFile("outlasts", ".mp4").apply { deleteOnExit() }
            draw.exportStatuses(composition, out).last().shouldBeInstanceOf<ExportStatus.Success>()
            packetsOf(out, "v")
          }
        written[1] shouldBe written[0]
      }
    }

  @Ignore
  @Test
  fun `many clips run few of their ffmpegs at once`() =
    runBlocking<Unit> {
      val source = pattern(rate = SLOW, seconds = 8)
      val (still, fed) =
        listOf(Moves.STILL, Moves.HARDLY).map { look ->
          draw.composition(List(CLIPS) { Clip(source, effects = listOf(look)) })
        }
      val expected = draw.framesAs(still, Duration.ZERO, SHOWN) { it.contentHashCode() }

      listOf(0, 60).forEach { slot ->
        val (frames, most) =
          countingChildren { draw.framesAs(fed, 1.seconds * slot / SLOW, SHOWN - slot) { it.contentHashCode() } }
        withClue("from slot $slot") {
          frames shouldBe expected.drop(slot)
          most shouldBeLessThan CLIPS / 2
        }
      }
      val looped = FilterFrames(Moves.RESOLVER, bindMotion = { _, count -> bindLoopbackMotion(count) })
      listOf("a unix socket" to draw, "the loopback" to looped).forEach { (route, frames) ->
        val out = File.createTempFile("many", ".mp4").apply { deleteOnExit() }
        val (finished, most) = countingChildren { frames.exportStatuses(fed, out).last() }
        finished.shouldBeInstanceOf<ExportStatus.Success>()
        withClue(route) { most shouldBeLessThan CLIPS / 2 }
        awaitNothingLeft()
      }
    }

  @Test
  fun `more moving clips on screen than run ahead all play out`() =
    runBlocking<Unit> {
      val source = pattern(rate = SLOW, seconds = 8)
      val layers =
        List(3) {
          Track(
            listOf(Clip(source, effects = listOf(Moves.HARDLY))),
            placement = LayerPlacement(NormalizedRect(0.3f * it, 0.1f, 0.3f * it + 0.2f, 0.4f)),
          )
        }

      assertExports(Composition(listOf(Track(listOf(Clip(source, effects = listOf(Moves.HARDLY))))) + layers))
    }

  @Test
  fun `a moving clip the encoder has yet to reach still plays out`() =
    runBlocking<Unit> {
      val source = pattern(rate = SLOW, seconds = 8, size = "1920x1080")
      val frames = FilterFrames(Moves.RESOLVER, config = FfmpegConfig(threads = ENCODER_THREADS))

      assertExports(
        draw.composition(List(2) { Clip(source, effects = listOf(Moves.HARDLY)) }),
        ExportSpec().withFrameRate(FrameRate.of(24)),
        frames,
      )
    }

  @Test
  fun `a clip from deep in its file is read up to its start only once`() =
    runBlocking<Unit> {
      val log = File.createTempFile("reads", ".txt").apply { deleteOnExit() }
      val frames =
        FilterFrames(
          Moves.RESOLVER,
          config = wrapped("case \"$*\" in *'-f nut pipe:1'*) echo \"$*\" >> ${log.path};; esac\n"),
        )
      val file = pattern(rate = SLOW, seconds = 60)
      val (still, fed) =
        listOf(Moves.STILL, Moves.HARDLY).map { look ->
          frames.composition(
            listOf(
              Clip(file, trim = TimeRange(Duration.ZERO, 3.seconds), effects = listOf(look)),
              Clip(file, trim = TimeRange(50.seconds, 58.seconds), effects = listOf(look)),
            ),
          )
        }

      val expected = frames.framesAs(still, Duration.ZERO, SLOW * 11) { it.contentHashCode() }
      frames.framesAs(fed, Duration.ZERO, SLOW * 11) { it.contentHashCode() } shouldBe expected

      val (seeking, whole) = log.readLines().partition { " -ss " in it }
      seeking shouldHaveSize 1
      whole shouldHaveSize 2
    }

  @Test
  fun `cancelling an export stops the second ffmpeg and leaves nothing behind`() =
    runBlocking<Unit> {
      listOf(
        draw,
        FilterFrames(Moves.RESOLVER, bindMotion = {
          _,
          count,
          ->
          bindLoopbackMotion(count)
        }),
      ).forEach { frames ->
        val before = scratches()
        val source = MediaSource.ofPath(fixture("export_long.mp4").path)
        val composition = frames.composition(listOf(Clip(source, effects = listOf(Moves.FULL))))
        val out = File.createTempFile("cancelled", ".mp4").apply { deleteOnExit() }
        val job = launch(Dispatchers.IO) { frames.exportStatuses(composition, out) }
        withTimeout(BOUND) { while (children().size < 2) delay(5) }

        withTimeout(BOUND) {
          job.cancel()
          job.join()
        }

        children().map { it.info().commandLine().orElse("") }.shouldBeEmpty()
        awaitNothingLeft()
        (scratches() - before).shouldBeEmpty()
      }
    }

  @Test
  fun `closing a preview stops the second ffmpeg`() =
    runBlocking<Unit> {
      val source = MediaSource.ofPath(fixture("export_long.mp4").path)
      val opened = draw.opened(draw.composition(listOf(Clip(source, effects = listOf(Moves.FULL)))))
      opened.next().shouldNotBeNull()
      children().size shouldBeGreaterThan 1

      withTimeout(BOUND) { opened.close() }

      awaitNothingLeft()
    }

  @Test
  fun `an export fails by name when the second ffmpeg does`() =
    runBlocking<Unit> {
      val config =
        wrapped("case \"$*\" in *'-f nut pipe:1'*) echo 'the second one broke' >&2; exit 7;; esac\n")
      val footage = MovingFootage(MovingFootage.timesAt(25, 12))
      listOf(null, { _: Toolchain, count: Int -> bindLoopbackMotion(count) }).forEach { bind ->
        val frames = FilterFrames(Moves.RESOLVER, bindMotion = bind, config = config)
        val composition = frames.composition(listOf(Clip(footage.sharp, effects = listOf(Moves.FULL))))
        val out = File.createTempFile("failed", ".mp4").apply { deleteOnExit() }

        val finished = frames.exportStatuses(composition, out).last()

        finished.shouldBeInstanceOf<ExportStatus.Failure>().error.message shouldContain "the second one broke"
      }
    }

  @Test
  fun `a feed nothing reads closes at once`() =
    runBlocking<Unit> {
      val (feeds, _) = opened(listOf("sleep", "60"))
      val started = TimeSource.Monotonic.markNow()
      feeds.close()

      (started.elapsedNow() < BOUND) shouldBe true
      feeds.failure().shouldBeNull()
      awaitNothingLeft()
    }

  @Test
  fun `a feed cut short fails by name and ends its stream`() =
    runBlocking<Unit> {
      val whole = nut(4)
      whole.writeBytes(whole.readBytes().let { it.copyOf(it.size * 7 / 8) })
      val (feeds, url) = opened(listOf("cat", whole.path))

      connect(url).use { Channels.newInputStream(it).readAllBytes().size shouldBeGreaterThan 0 }

      val deadline = TimeSource.Monotonic.markNow() + BOUND
      while (feeds.failure() == null && deadline.hasNotPassedNow()) delay(10)
      feeds.failure().shouldNotBeNull() shouldContain "cut short"
      feeds.close()
    }

  @Test
  fun `a feed stopped until its clip is reached goes on from the same byte`() =
    runBlocking<Unit> {
      val whole = nut(30)
      val other = nut(30, from = "export_long.mp4")
      val short = nut(1)
      listOf(null to 2, whole to 1, other to 2, short to 2).forEach { (resumes, reads) ->
        val log = File.createTempFile("reads", ".txt").apply { deleteOnExit() }
        val (feeds, url) =
          opened(
            listOf("sh", "-c", "echo read >> ${log.path}; exec cat ${whole.path}"),
            shutter = FULL_SHUTTER / 10_000,
            shownFrom = 1.hours,
            resumes = resumes?.let { listOf("cat", it.path) },
          )

        withClue("resuming from $resumes") {
          connect(url).use { socket ->
            val input = Channels.newInputStream(socket)
            val first = input.readNBytes(1)
            children().mapNotNull { it.info().commandLine().orElse(null) }.filter { whole.path in it }.shouldBeEmpty()
            (first + input.readAllBytes()).contentEquals(whole.readBytes()) shouldBe true
          }
          log.readLines() shouldHaveSize reads
          feeds.failure().shouldBeNull()
        }
        feeds.close()
      }
    }

  private suspend fun assertExports(
    composition: Composition,
    spec: ExportSpec = ExportSpec(),
    frames: FilterFrames = draw,
  ) {
    val out = File.createTempFile("moving", ".mp4").apply { deleteOnExit() }
    val finished = withTimeoutOrNull(FINISHES) { frames.exportStatuses(composition, out, spec).last() }
    finished.shouldBeInstanceOf<ExportStatus.Success>()
    awaitNothingLeft()
  }

  private fun pattern(
    rate: Int,
    seconds: Int,
    size: String = "640x360",
  ): MediaSource {
    val file = File.createTempFile("pattern", ".mp4").apply { deleteOnExit() }
    run(
      listOf(hostFfmpeg, "-nostdin", "-y", "-v", "error", "-f", "lavfi") +
        listOf("-i", "testsrc2=s=$size:r=$rate:d=$seconds", "-c:v", "libx264", "-g", "${rate * 2}") +
        listOf("-pix_fmt", "yuv420p", file.path),
    )
    return MediaSource.ofPath(file.path)
  }

  private fun nut(
    frames: Int,
    from: String = "ntsc_2997.mp4",
  ): File {
    val file = File.createTempFile("motion", ".nut").apply { deleteOnExit() }
    run(
      listOf(hostFfmpeg, "-nostdin", "-y", "-v", "error", "-i", fixture(from).path, "-map", "0:v") +
        listOf("-frames:v", "$frames", "-c:v", "rawvideo", "-f", "nut", file.path),
    )
    return file
  }

  private fun wrapped(script: String): FfmpegConfig {
    val wrapper = File.createTempFile("wrapped-ffmpeg", ".sh").apply { deleteOnExit() }
    wrapper.writeText("#!/bin/sh\n${script}exec $hostFfmpeg \"$@\"\n")
    wrapper.setExecutable(true)
    return FfmpegConfig(executablePath = wrapper.path, probePath = hostFfprobe())
  }

  private suspend fun <T> countingChildren(work: suspend () -> T): Pair<T, Int> {
    val most = AtomicInteger()
    val counting = AtomicBoolean(true)
    val counter =
      thread {
        while (counting.get()) {
          most.accumulateAndGet(children().size, ::maxOf)
          Thread.sleep(5)
        }
      }
    return try {
      work()
    } finally {
      counting.set(false)
      counter.join()
    } to most.get()
  }

  private fun opened(
    command: List<String>,
    shutter: Duration = FULL_SHUTTER,
    shownFrom: Duration = Duration.ZERO,
    resumes: List<String>? = null,
    bind: (Int) -> MotionChannels? = ::bindUnixMotion,
  ): Pair<MotionFeeds, String> {
    val source =
      InputSource.Moving(
        MotionFeed(
          input = 0,
          shutter = shutter,
          format = rawFormatNamed("yuv420p").shouldNotBeNull(),
          matrix = null,
          isFullRange = false,
          passes = listOf(MotionPass(Duration.ZERO, Duration.ZERO, List(60) { (it * 33).milliseconds })),
          end = null,
          prepares = emptyList(),
          sidecars = emptyList(),
          shownFrom = shownFrom,
        ),
      )
    val scratch = Scratch.create(draw.engine.scratchRoot).also { opened += it }
    val feeds = openMotionFeeds(listOf(source), scratch, bind)
    feeds.start(listOf(MotionRun(source, command, command, Duration.ZERO, resumes)), Duration.ZERO)
    return feeds to feeds.urlOf(source)
  }

  private suspend fun assertSame(
    count: Int = 12,
    spec: ExportSpec = ExportSpec(),
    opens: List<Duration> = listOf(Duration.ZERO, 250.milliseconds),
    clip: (EffectSpec) -> Clip,
  ) {
    val fed = Composition(listOf(Track(listOf(clip(Moves.HARDLY)))))
    val still = Composition(listOf(Track(listOf(clip(Moves.STILL)))))
    opens.forEach { at ->
      val expected = draw.frames(still, at, count, spec)
      draw.frames(fed, at, count, spec).forEachIndexed { slot, frame ->
        withClue("$slot past $at") { frame.contentEquals(expected[slot]) shouldBe true }
      }
    }
    draw.graphOf(fed, spec) shouldContain "trim=start=<motion-opens-1>"
  }

  private fun fixture(name: String): File =
    File(fixtures, name).also { assumeTrue("the fixtures are absent", it.isFile) }

  private fun packetsOf(
    file: File,
    stream: String,
  ): String =
    output(
      listOf(
        hostFfprobe(),
        "-v",
        "error",
        "-select_streams",
        stream,
        "-show_entries",
        "packet=pts_time,duration_time",
      ) +
        (
          if (stream ==
            "a"
          ) {
            listOf("-show_data_hash", "md5", "-show_entries", "packet=pts_time,data_hash")
          } else {
            emptyList()
          }
        ) +
        listOf("-of", "csv=p=0", file.path),
    ).decodeToString()

  private fun hostFfprobe(): String = System.getProperty("filmstrip.ffprobe") ?: "ffprobe"

  private fun run(command: List<String>) {
    ProcessBuilder(command).inheritIO().start().waitFor() shouldBe 0
  }

  private fun output(command: List<String>): ByteArray {
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    return process.inputStream.readAllBytes().also { process.waitFor() shouldBe 0 }
  }

  private fun connect(url: String): SocketChannel =
    SocketChannel.open(StandardProtocolFamily.UNIX).also {
      it.connect(UnixDomainSocketAddress.of(url.removePrefix("unix:")))
    }

  private fun children(): List<ProcessHandle> =
    ProcessHandle
      .current()
      .children()
      .filter { it.isAlive }
      .toList()

  private fun scratches(): Set<String> =
    File(draw.engine.scratchRoot.toString())
      .list()
      .orEmpty()
      .filter { it.startsWith("filmstrip") }
      .toSet()

  private suspend fun awaitNothingLeft() {
    val deadline = TimeSource.Monotonic.markNow() + BOUND
    val threads = {
      Thread.getAllStackTraces().keys.map { it.name }.filter {
        it.startsWith("filmstrip-ffmpeg-motion-read") || it.startsWith("filmstrip-ffmpeg-motion-write")
      }
    }
    while ((children().isNotEmpty() || threads().isNotEmpty()) && deadline.hasNotPassedNow()) delay(20)
    children().map { it.info().commandLine().orElse("") }.shouldBeEmpty()
    threads().shouldBeEmpty()
  }

  private companion object {
    val BOUND = 20.seconds
    val FINISHES = 60.seconds
    const val CLIPS = 20
    const val SHOWN = 100
    const val SLOW = 5
    const val ENCODER_THREADS = 48
  }
}
