package dev.jordond.filmstrip.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.player.internal.BareSurfaceRouteHolder
import dev.jordond.filmstrip.player.internal.RouteSurfaceHolder
import dev.jordond.filmstrip.player.internal.SurfaceViewTarget
import dev.jordond.filmstrip.player.internal.previewProcessors
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import org.junit.Assume.assumeTrue
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test

@ExperimentalApi
class AndroidRouteSurfaceMediaTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun aSurfaceViewShowsTheFrameStretchedToItsBoundsThroughADestroyAndRecreateWhilePaused() {
    assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_MIN_SDK)
    val clip = boxClip()
    ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
      var host: SurfaceHostActivity? = null
      scenario.onActivity { host = it }
      val activity = checkNotNull(host)
      activity.awaitSurface().shouldBeTrue()
      val view = activity.surfaceView
      val holder = onMain { SurfaceViewTarget(view).routeHolder() }
      RoutePlayer(holder).use { rig ->
        rig.show(clip)
        val bounds = onMain { Size(view.width, view.height) }
        val expected = boxIn(bounds)
        val before = awaitScreen(view) { it.box.near(expected) }
        before.box shouldBeNear expected

        activity.hideSurface()
        awaitTrue { onMain { !view.holder.surface.isValid } }
        activity.showSurface()
        val after = awaitScreen(view) { it.box.near(expected) && it.ground == before.ground }

        after.box shouldBeNear expected
        after.ground shouldBe before.ground
        rig.errors.shouldBeEmpty()
      }
    }
  }

  @Test
  fun aBareSurfaceShowsTheFrameAtItsSizeThroughADestroyAndRecreateWhilePaused() {
    assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK)
    val clip = boxClip()
    val first = Reader()
    val second = Reader()
    val callbacks = HandlerThread("route-surface-test-holder").apply { start() }
    try {
      val holder = BareSurfaceRouteHolder(Handler(callbacks.looper))
      holder.create(first.reader.surface, FRAME)
      RoutePlayer(holder).use { rig ->
        rig.show(clip)
        val before = first.await { it.box.near(boxIn(FRAME)) }
        before.box shouldBeNear boxIn(FRAME)
        before.size shouldBe FRAME.text()

        holder.destroy()
        holder.create(second.reader.surface, FRAME)
        val after = second.await { it.box.near(boxIn(FRAME)) }

        after.box shouldBeNear boxIn(FRAME)
        after.ground shouldBe before.ground
        after.size shouldBe FRAME.text()
        rig.errors.shouldBeEmpty()
      }
    } finally {
      callbacks.quitSafely()
      first.close()
      second.close()
    }
  }

  @Test
  fun aSurfaceViewOnTheRouteShowsTheCodesItsBufferHolds() {
    assumeTrue(Build.VERSION.SDK_INT >= FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK)
    val clip = boxClip()
    val reader = Reader()
    val callbacks = HandlerThread("route-surface-test-codes").apply { start() }
    val buffer =
      try {
        val holder = BareSurfaceRouteHolder(Handler(callbacks.looper))
        holder.create(reader.reader.surface, FRAME)
        RoutePlayer(holder).use { rig ->
          rig.show(clip)
          reader.await { it.box.near(boxIn(FRAME)) }.ground
        }
      } finally {
        callbacks.quitSafely()
        reader.close()
      }

    ActivityScenario.launch(SurfaceHostActivity::class.java).use { scenario ->
      var host: SurfaceHostActivity? = null
      scenario.onActivity { host = it }
      val activity = checkNotNull(host)
      activity.awaitSurface().shouldBeTrue()
      val view = activity.surfaceView
      val holder = onMain { SurfaceViewTarget(view).routeHolder() }
      RoutePlayer(holder).use { rig ->
        rig.show(clip)
        val expected = boxIn(onMain { Size(view.width, view.height) })
        val shown = awaitScreen(view) { it.box.near(expected) && it.ground == buffer }

        shown.ground shouldBe buffer
        rig.errors.shouldBeEmpty()
      }
    }
  }

  private inner class RoutePlayer(
    private val holder: RouteSurfaceHolder,
  ) : AutoCloseable {
    private val thread = HandlerThread("route-surface-test-player").apply { start() }
    private val handler = Handler(thread.looper)
    private val frames = CopyOnWriteArrayList<Long>()
    val errors = CopyOnWriteArrayList<String>()

    private val player: CompositionPlayer =
      on {
        CompositionPlayer
          .Builder(context)
          .setLooper(thread.looper)
          .setFrameProcessorFactory(previewProcessors(context, RouteGrade.Sdr))
          .build()
          .also { built ->
            built.setVideoFrameMetadataListener { pts, _, _, _ -> frames += pts }
            built.addListener(
              object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                  errors += "${error.errorCodeName} ${error.cause}"
                }
              },
            )
          }
      }

    fun show(clip: File) {
      on {
        player.setVideoSurfaceHolder(holder)
        player.setComposition(composition(clip))
        player.prepare()
      }
      awaitTrue { frames.isNotEmpty() || errors.isNotEmpty() }
      errors.shouldBeEmpty()
      awaitTrue { on { player.playbackState } == Player.STATE_READY }
      val mark = frames.size
      on { player.seekTo(SEEK_MS) }
      awaitTrue { frames.size > mark }
      on { player.isPlaying } shouldBe false
    }

    fun <T> on(block: () -> T): T = post(handler, block)

    override fun close() {
      on {
        player.clearVideoSurfaceHolder(holder)
        player.release()
      }
      thread.quitSafely()
    }
  }

  private class Reader : AutoCloseable {
    private val thread = HandlerThread("route-surface-test-reader").apply { start() }
    private val latest = AtomicReference<Read?>(null)
    val reader: ImageReader =
      ImageReader
        .newInstance(
          FRAME.width,
          FRAME.height,
          PixelFormat.RGBA_8888,
          IMAGES,
          HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        ).also {
          it.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            val plane = image.planes[0]
            val bytes = plane.buffer
            val width = image.width
            val height = image.height

            fun at(
              x: Int,
              y: Int,
            ): Int = bytes.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xff
            latest.set(
              Read(
                box =
                  Size(
                    (0 until width).count { x -> at(x, height / 2) > WHITE },
                    (0 until height).count { y ->
                      at(width / 2, y) >
                        WHITE
                    },
                  ),
                ground = at(width / 8, height / 2),
                size = "${width}x$height",
              ),
            )
            image.close()
          }, Handler(thread.looper))
        }

    fun await(condition: (Read) -> Boolean): Read {
      poll { latest.get()?.let(condition) == true }
      return checkNotNull(latest.get()) { "no image reached the reader" }
    }

    override fun close() {
      reader.close()
      thread.quitSafely()
    }
  }

  private class Read(
    val box: Size,
    val ground: Int,
    val size: String = "",
  )

  private fun awaitScreen(
    view: View,
    condition: (Read) -> Boolean,
  ): Read {
    var read = screen(view)
    poll {
      read = screen(view)
      condition(read)
    }
    return read
  }

  private fun screen(view: View): Read {
    val at = IntArray(2)
    val bounds =
      onMain {
        view.getLocationOnScreen(at)
        Size(view.width, view.height)
      }
    val shot = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    val left = at[0]
    val top = at[1]
    val right = minOf(left + bounds.width, shot.width)
    val bottom = minOf(top + bounds.height, shot.height)
    val cx = left + bounds.width / 2
    val cy = top + bounds.height / 2

    fun red(
      x: Int,
      y: Int,
    ): Int = Color.red(shot.getPixel(x, y))
    return Read(
      box =
        Size(
          runThrough(cx, left until right) { red(it, cy) },
          runThrough(cy, top until bottom) { red(cx, it) },
        ),
      ground = red(left + bounds.width / 8, cy),
    ).also { shot.recycle() }
  }

  private fun runThrough(
    center: Int,
    span: IntRange,
    level: (Int) -> Int,
  ): Int {
    if (level(center) <= EDGE_LEVEL) return 0
    val first = (center downTo span.first).takeWhile { level(it) > EDGE_LEVEL }.last()
    val last = (center..span.last).takeWhile { level(it) > EDGE_LEVEL }.last()
    return last - first + 1
  }

  private class Box(
    val width: IntRange,
    val height: IntRange,
  )

  private fun boxIn(bounds: Size): Box = Box(spanIn(bounds.width, FRAME.width), spanIn(bounds.height, FRAME.height))

  private fun spanIn(
    shown: Int,
    frame: Int,
  ): IntRange {
    val span = BOX * shown / frame
    return span - EDGE_PIXELS..span + EDGE_PIXELS
  }

  private fun Size.near(expected: Box): Boolean = width in expected.width && height in expected.height

  private infix fun Size.shouldBeNear(expected: Box) {
    width shouldBeInRange expected.width
    height shouldBeInRange expected.height
  }

  private fun Size.text(): String = "${width}x$height"

  private fun composition(clip: File): Composition {
    val item =
      EditedMediaItem
        .Builder(MediaItem.fromUri(Uri.fromFile(clip)))
        .setRemoveAudio(true)
        .setDurationUs(CLIP_MS * 1_000)
        .build()
    return Composition.Builder(EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(item).build()).build()
  }

  private fun boxClip(): File {
    val file = File(context.cacheDir, "route-surface-box.mp4")
    if (file.exists()) return file
    val png = File(context.cacheDir, "route-surface-box.png")
    val bitmap = Bitmap.createBitmap(FRAME.width, FRAME.height, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply {
      drawColor(Color.rgb(GROUND, GROUND, GROUND))
      val left = (FRAME.width - BOX) / 2f
      val top = (FRAME.height - BOX) / 2f
      drawRect(left, top, left + BOX, top + BOX, Paint().apply { color = Color.WHITE })
    }
    FileOutputStream(png).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    val still =
      EditedMediaItem
        .Builder(
          MediaItem
            .Builder()
            .setUri(Uri.fromFile(png))
            .setImageDurationMs(CLIP_MS)
            .build(),
        ).setFrameRate(FPS)
        .setDurationUs(CLIP_MS * 1_000)
        .build()
    val part = File(file.path + ".part.mp4")
    val thread = HandlerThread("route-surface-test-export").apply { start() }
    val done = CountDownLatch(1)
    val failure = AtomicReference<String?>(null)
    Handler(thread.looper).post {
      Transformer
        .Builder(context)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setLooper(thread.looper)
        .addListener(
          object : Transformer.Listener {
            override fun onCompleted(
              composition: Composition,
              exportResult: ExportResult,
            ) {
              done.countDown()
            }

            override fun onError(
              composition: Composition,
              exportResult: ExportResult,
              exportException: ExportException,
            ) {
              failure.set(exportException.toString())
              done.countDown()
            }
          },
        ).build()
        .start(
          Composition
            .Builder(
              EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(still).build(),
            ).build(),
          part.path,
        )
    }
    done.await(EXPORT_SECONDS, TimeUnit.SECONDS).shouldBeTrue()
    thread.quitSafely()
    failure.get() shouldBe null
    part.renameTo(file).shouldBeTrue()
    return file
  }

  private fun <T> onMain(block: () -> T): T = post(Handler(Looper.getMainLooper()), block)

  private companion object {
    val FRAME = Size(640, 360)
    const val BOX = 120
    const val GROUND = 100
    const val WHITE = 220
    const val EDGE_LEVEL = (GROUND + 255) / 2
    const val EDGE_PIXELS = 2
    const val FPS = 30
    const val CLIP_MS = 2_000L
    const val SEEK_MS = 1_000L
    const val IMAGES = 4
    const val EXPORT_SECONDS = 120L
    const val AWAIT_MS = 5_000L
    const val POST_SECONDS = 30L
    const val TICK_MS = 20L

    fun awaitTrue(condition: () -> Boolean) {
      poll(condition).shouldBeTrue()
    }

    fun poll(condition: () -> Boolean): Boolean {
      val until = SystemClock.elapsedRealtime() + AWAIT_MS
      while (SystemClock.elapsedRealtime() < until) {
        if (condition()) return true
        Thread.sleep(TICK_MS)
      }
      return condition()
    }

    fun <T> post(
      target: Handler,
      block: () -> T,
    ): T {
      val done = CountDownLatch(1)
      val outcome = AtomicReference<Result<T>?>(null)
      target.post {
        outcome.set(runCatching(block))
        done.countDown()
      }
      done.await(POST_SECONDS, TimeUnit.SECONDS).shouldBeTrue()
      return checkNotNull(outcome.get()).getOrThrow()
    }
  }
}
