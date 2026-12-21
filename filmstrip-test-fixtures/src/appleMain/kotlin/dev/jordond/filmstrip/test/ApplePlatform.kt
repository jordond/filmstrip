package dev.jordond.filmstrip.test

import kotlin.experimental.ExperimentalNativeApi

internal enum class ApplePlatform(
  val label: String,
) {
  MacOs("macOS"),
  Simulator("the iOS simulator"),
  Iphone("iOS hardware"),
  ;

  companion object {
    @OptIn(ExperimentalNativeApi::class)
    fun current(): ApplePlatform =
      when {
        Platform.osFamily == OsFamily.MACOSX -> MacOs
        isSimulator() -> Simulator
        else -> Iphone
      }
  }
}
