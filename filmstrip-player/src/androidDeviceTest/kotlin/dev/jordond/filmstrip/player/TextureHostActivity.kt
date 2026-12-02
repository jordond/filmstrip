package dev.jordond.filmstrip.player

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.TextureView
import android.view.WindowManager
import android.widget.FrameLayout

class TextureHostActivity : Activity() {
  lateinit var textureView: TextureView
    private set

  private lateinit var root: FrameLayout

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

    textureView = TextureView(this)
    root = FrameLayout(this).apply { addView(textureView) }
    setContentView(root)
  }

  fun resizeTexture(
    width: Int,
    height: Int,
  ) {
    runOnUiThread {
      textureView.layoutParams = FrameLayout.LayoutParams(width, height)
      textureView.requestLayout()
    }
  }

  fun removeTexture() {
    runOnUiThread { root.removeView(textureView) }
  }

  fun restoreTexture() {
    runOnUiThread { root.addView(textureView) }
  }
}
