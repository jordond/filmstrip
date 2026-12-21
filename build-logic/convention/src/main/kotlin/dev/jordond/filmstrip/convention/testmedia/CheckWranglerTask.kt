package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.DefaultTask
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction

abstract class CheckWranglerTask : DefaultTask() {
  @get:Internal
  abstract val noUpload: Property<Boolean>

  @get:Internal
  abstract val searchPath: Property<String>

  @TaskAction
  fun check() {
    if (noUpload.getOrElse(false)) return
    requireOnPath(WRANGLER, searchPath.get())
  }
}

internal const val WRANGLER: String = "wrangler"
