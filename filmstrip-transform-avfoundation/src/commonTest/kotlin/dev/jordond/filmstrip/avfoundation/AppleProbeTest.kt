package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.avfoundation.internal.toNSURL
import dev.jordond.filmstrip.avfoundation.internal.urlOf
import dev.jordond.filmstrip.internal.AppleScratch
import dev.jordond.filmstrip.internal.RemoteLimits
import dev.jordond.filmstrip.internal.SourceLeases
import dev.jordond.filmstrip.internal.SourceRemuxFailure
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.NtscClip
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.test.ThreeAudio
import dev.jordond.filmstrip.test.ThreeAudioGapped
import dev.jordond.filmstrip.test.ThreeAudioMatroska
import dev.jordond.filmstrip.test.ThreeAudioTs
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeDirectory
import platform.posix.RLIMIT_FSIZE
import platform.posix.SIGXFSZ
import platform.posix.SIG_IGN
import platform.posix.getrlimit
import platform.posix.rlimit
import platform.posix.setrlimit
import platform.posix.signal
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AppleProbeTest {
  private val filmstrip = Filmstrip { avFoundationBackend() }
  private val leases = SourceLeases()

  @AfterTest
  fun giveBackClaims() {
    leases.close()
  }

  @Test
  fun `reads ten bit BT2020 PQ off an HDR clip`() =
    runTest(timeout = TIMEOUT) {
      val video = probe(HDR_FIXTURE).video.shouldNotBeNull()

      withClue("codec: ${video.codec}") { video.codec.kind shouldBe CodecKind.Hevc }
      withClue("AVFoundation names a codec by its four-character code") { video.codec.name shouldBe "hvc1" }
      video.bitDepth shouldBe 10
      video.colorSpace shouldBe ColorSpace.Bt2020
      video.hdrTransfer shouldBe HdrTransfer.Pq
    }

  @Test
  fun `says nothing about the depth of an H264 clip`() =
    runTest(timeout = TIMEOUT) {
      val video = probe(SDR_FIXTURE).video.shouldNotBeNull()

      video.codec.kind shouldBe CodecKind.H264
      withClue("H.264 carries no depth CoreMedia will report") { video.bitDepth.shouldBeNull() }
    }

  @Test
  fun `reads an NTSC clip at its own rate`() =
    runTest(timeout = TIMEOUT) {
      probe(NtscClip.FILE_NAME).video.shouldNotBeNull().frameRate shouldBe NtscClip.RATE
    }

  @Test
  fun `reads the channels and sample rate off the audio track`() =
    runTest(timeout = TIMEOUT) {
      val audio = probe(SDR_FIXTURE).audio.shouldNotBeNull()

      withClue("codec: ${audio.codec}") { audio.codec.kind shouldBe CodecKind.Aac }
      audio.channelCount shouldBe 2
      audio.sampleRate shouldBe 48_000
    }

  @Test
  fun `names the tracks of a gapped fixture by their track headers`() =
    runTest(timeout = TIMEOUT) {
      ThreeAudioGapped.assertProbed(probe(ThreeAudioGapped.fileName))
    }

  @Test
  fun `lists every audio track with its id language and default flag`() =
    runTest(timeout = TIMEOUT) {
      ThreeAudio.assertProbed(probe(ThreeAudio.FILE_NAME))
    }

  @Test
  fun `names the tracks of a transport stream by their place`() =
    runTest(timeout = TIMEOUT) {
      ThreeAudioTs.assertProbed(probe(ThreeAudioTs.fileName), readsLanguage = false)
    }

  @Test
  fun `names the tracks of an mp4 it streams by their track ids`() =
    runTest(timeout = TIMEOUT) {
      RangeServer(readBytes(fixture(ThreeAudio.FILE_NAME)), ThreeAudio.FILE_NAME).use { server ->
        val info = filmstrip.probe(MediaSource.ofUri(server.url)).shouldBeInstanceOf<ProbeResult.Success>().info

        info.audioTracks.map { it.id } shouldBe ThreeAudio.tracks.map { it.id }
      }
    }

  @Test
  fun `lists the audio tracks of a matroska file by their place`() =
    runTest(timeout = TIMEOUT) {
      ThreeAudioMatroska.assertProbed(probe(ThreeAudioMatroska.fileName))
    }

  @Test
  fun `reads a matroska file it streams`() =
    runTest(timeout = TIMEOUT) {
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val info = filmstrip.probe(MediaSource.ofUri(server.url)).shouldBeInstanceOf<ProbeResult.Success>().info

        ThreeAudioMatroska.assertProbed(info)
      }
    }

  @Test
  fun `deletes the download once it is remuxed`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-root/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        AppleScratch.openableUrl(MediaSource.ofUri(server.url), leases, root).shouldNotBeNull()

        filesUnder(root).map { it.substringAfterLast('.') }.distinct() shouldBe listOf("mp4")
      }
    }

  @Test
  fun `refuses a file cut short at the content length a server states`() =
    runTest(timeout = TIMEOUT) {
      val failure = refusedFrom(RangeServer.Mode.Overrun, RemoteLimits.Standard)

      failure.message.contains("truncated") shouldBe true
    }

  @Test
  fun `refuses a server with no length that sends past the limit`() =
    runTest(timeout = TIMEOUT) {
      val failure =
        refusedFrom(RangeServer.Mode.NoLength, RemoteLimits(maxBytes = SMALL_LIMIT, idle = 30.seconds, total = 1.hours))

      failure.message.contains("limit") shouldBe true
    }

  @Test
  fun `gives up on a server that stops sending`() =
    runTest(timeout = TIMEOUT) {
      val failure =
        refusedFrom(RangeServer.Mode.Stall, RemoteLimits(maxBytes = Long.MAX_VALUE, idle = 1.seconds, total = 1.hours))

      failure.message.contains("nothing") shouldBe true
    }

  @Test
  fun `remuxes again only when the etag changes`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-etag/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val source = MediaSource.ofUri(server.url)
        server.etag = "first"

        AppleScratch.openableUrl(source, leases, root, revalidate = true).shouldNotBeNull()
        AppleScratch.openableUrl(source, leases, root, revalidate = true).shouldNotBeNull()
        server.fullDownloads shouldBe 1

        server.etag = "second"
        AppleScratch.openableUrl(source, leases, root, revalidate = true).shouldNotBeNull()
        server.fullDownloads shouldBe 2
      }
    }

  @Test
  fun `drops the stale file once its consumer lets go and keeps the fresh one`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-lease/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val source = MediaSource.ofUri(server.url)
        val reader = SourceLeases()
        val newcomer = SourceLeases()
        server.etag = "first"
        val before =
          AppleScratch
            .openableUrl(
              source,
              reader,
              root,
              revalidate = true,
            ).shouldNotBeNull()
            .path
            .shouldNotBeNull()
        server.etag = "second"
        val after =
          AppleScratch
            .openableUrl(
              source,
              newcomer,
              root,
              revalidate = true,
            ).shouldNotBeNull()
            .path
            .shouldNotBeNull()
        val files = NSFileManager.defaultManager

        files.fileExistsAtPath(before) shouldBe true

        reader.close()

        files.fileExistsAtPath(before) shouldBe false
        files.fileExistsAtPath(after) shouldBe true

        newcomer.close()
      }
    }

  @Test
  fun `keeps the file it handed out when the etag changes`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-keep/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val source = MediaSource.ofUri(server.url)
        server.etag = "first"
        val before =
          AppleScratch
            .openableUrl(source, leases, root, revalidate = true)
            .shouldNotBeNull()
            .path
            .shouldNotBeNull()

        server.etag = "second"
        val after =
          AppleScratch
            .openableUrl(source, leases, root, revalidate = true)
            .shouldNotBeNull()
            .path
            .shouldNotBeNull()

        after shouldNotBe before
        NSFileManager.defaultManager.fileExistsAtPath(before) shouldBe true
        server.etag = "first"
        AppleScratch.openableUrl(source, leases, root, revalidate = true).shouldNotBeNull().path shouldBe before
        server.fullDownloads shouldBe 2
      }
    }

  @Test
  fun `a consumer keeps reading the file it acquired when the etag changes`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-acquired/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val source = MediaSource.ofUri(server.url)
        val holder = SourceLeases()
        val bystander = SourceLeases()
        server.etag = "first"
        val acquired = holder.urlOf(source, root).path.shouldNotBeNull()

        server.etag = "second"
        AppleScratch.openableUrl(source, bystander, root, revalidate = true).shouldNotBeNull().path shouldNotBe acquired

        source.toNSURL(holder, root).path shouldBe acquired
        holder.close()
        bystander.close()
      }
    }

  @Test
  fun `keeps the file when the server answers a revalidation with an error`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-unnamed/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val source = MediaSource.ofUri(server.url)
        server.etag = "first"
        val before = AppleScratch.openableUrl(source, leases, root, revalidate = true).shouldNotBeNull().path

        server.unavailable = true
        AppleScratch.openableUrl(source, leases, root, revalidate = true).shouldNotBeNull().path shouldBe before
        server.fullDownloads shouldBe 1
      }
    }

  @Test
  fun `asks for the bytes as the server holds them`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-identity/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        AppleScratch.openableUrl(MediaSource.ofUri(server.url), leases, root).shouldNotBeNull()

        server.encodings shouldBe listOf("identity")
      }
    }

  @Test
  fun `refuses a download that needs more space than the disk has`() =
    runTest(timeout = TIMEOUT) {
      val failure = refusedFrom(RangeServer.Mode.Huge, RemoteLimits(Long.MAX_VALUE, 30.seconds, 1.hours))

      failure.message.contains("free space") shouldBe true
    }

  @Test
  fun `gives up on a server that keeps sending past the total time`() =
    runTest(timeout = TIMEOUT) {
      val failure = refusedFrom(RangeServer.Mode.Trickle, RemoteLimits(Long.MAX_VALUE, 30.seconds, 2.seconds))

      failure.message.contains("took longer") shouldBe true
    }

  @Test
  fun `asks again after a probe the server answered with an error`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-retry/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val source = MediaSource.ofUri(server.url)
        server.unavailable = true
        AppleScratch.openableUrl(source, leases, root).shouldNotBeNull().absoluteString shouldBe server.url

        server.unavailable = false
        AppleScratch.openableUrl(source, leases, root).shouldNotBeNull().pathExtension shouldBe "mp4"
      }
    }

  @Test
  fun `names a remux it cannot write instead of leaking the file error`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remux-blocked"
      SystemFileSystem.sink(Path(root)).buffered().use { it.writeByte(1) }
      val source = MediaSource.ofPath(fixture(ThreeAudioMatroska.fileName))

      runCatching { AppleScratch.openableUrl(source, leases, root) }
        .exceptionOrNull()
        .shouldBeInstanceOf<SourceRemuxFailure>()
    }

  @OptIn(ExperimentalForeignApi::class)
  @Test
  fun `fails a download whose file cannot be written instead of ending the process`() =
    runTest(timeout = TIMEOUT) {
      val root = TestScratch.directory + "filmstrip-remote-full/"
      RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName).use { server ->
        val failure =
          withFileSizeLimit(FULL_DISK_BYTES) {
            runCatching { AppleScratch.openableUrl(MediaSource.ofUri(server.url), leases, root) }.exceptionOrNull()
          }

        failure.shouldBeInstanceOf<SourceRemuxFailure>()
      }
    }

  private suspend fun refusedFrom(
    mode: RangeServer.Mode,
    limits: RemoteLimits,
  ): SourceRemuxFailure =
    RangeServer(readBytes(fixture(ThreeAudioMatroska.fileName)), ThreeAudioMatroska.fileName, mode).use { server ->
      val root = TestScratch.directory + "filmstrip-remote-$mode/"
      runCatching { AppleScratch.openableUrl(MediaSource.ofUri(server.url), leases, root, remote = limits) }
        .exceptionOrNull()
        .shouldBeInstanceOf<SourceRemuxFailure>()
    }

  @OptIn(ExperimentalForeignApi::class)
  private fun filesUnder(root: String): List<String> {
    val files = NSFileManager.defaultManager
    return (files.subpathsAtPath(root) ?: emptyList<Any?>()).map { "$it" }.filter {
      val flag = files.attributesOfItemAtPath(root + it, error = null)?.get(NSFileType)
      flag != NSFileTypeDirectory
    }
  }

  private suspend fun probe(name: String): MediaInfo =
    filmstrip.probe(MediaSource.ofPath(fixture(name))).shouldBeInstanceOf<ProbeResult.Success>().info

  @OptIn(ExperimentalForeignApi::class)
  private suspend fun <T> withFileSizeLimit(
    bytes: Long,
    block: suspend () -> T,
  ): T =
    memScoped {
      val before = alloc<rlimit>()
      getrlimit(RLIMIT_FSIZE, before.ptr)
      val previous = signal(SIGXFSZ, SIG_IGN)
      val limit = alloc<rlimit>()
      limit.rlim_cur = bytes.convert()
      limit.rlim_max = before.rlim_max
      setrlimit(RLIMIT_FSIZE, limit.ptr)
      try {
        block()
      } finally {
        setrlimit(RLIMIT_FSIZE, before.ptr)
        signal(SIGXFSZ, previous)
      }
    }

  private companion object {
    const val FULL_DISK_BYTES = 64L * 1024

    val TIMEOUT = 5.minutes

    const val SMALL_LIMIT = 10_000L

    const val SDR_FIXTURE = "apple_export_a.mp4"
  }
}
