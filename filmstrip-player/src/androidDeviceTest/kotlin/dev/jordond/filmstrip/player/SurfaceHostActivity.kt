package dev.jordond.filmstrip.player

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SurfaceHostActivity : Activity() {
  lateinit var surfaceView: SurfaceView
    private set

  private val surfaceReady = CountDownLatch(1)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
      )
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

    surfaceView = SurfaceView(this)
    surfaceView.holder.addCallback(
      object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
          surfaceReady.countDown()
        }

        override fun surfaceChanged(
          holder: SurfaceHolder,
          format: Int,
          width: Int,
          height: Int,
        ) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
      },
    )
    setContentView(FrameLayout(this).apply { addView(surfaceView) })
  }

  fun resizeSurface(
    width: Int,
    height: Int,
  ) {
    runOnUiThread {
      surfaceView.layoutParams = FrameLayout.LayoutParams(width, height)
      surfaceView.requestLayout()
    }
  }

  fun resizeBuffer(
    width: Int,
    height: Int,
  ) {
    runOnUiThread { surfaceView.holder.setFixedSize(width, height) }
  }

  fun hideSurface() {
    runOnUiThread { surfaceView.visibility = View.GONE }
  }

  fun showSurface() {
    runOnUiThread { surfaceView.visibility = View.VISIBLE }
  }

  fun awaitSurface(): Boolean = surfaceReady.await(SURFACE_TIMEOUT_SECONDS, TimeUnit.SECONDS)

  private companion object {
    const val SURFACE_TIMEOUT_SECONDS = 10L
  }
}
