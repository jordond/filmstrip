package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.process.ExecOperations
import javax.inject.Inject

abstract class FixtureBuildSource
  @Inject
  constructor(
    private val exec: ExecOperations,
  ) : ValueSource<String, FixtureBuildSource.Parameters> {
    interface Parameters : ValueSourceParameters {
      val executable: Property<String>
    }

    override fun obtain(): String {
      val ffmpeg = parameters.executable.getOrElse("ffmpeg")
      return TestMediaManifest.buildOf(
        versionLine = exec.capture(listOf(ffmpeg, "-version")).lineSequence().first(),
        x264Stream = exec.capture(encoderProbeArgs("libx264", "yuv420p", "h264", ffmpeg)),
        x265Stream = exec.capture(encoderProbeArgs("libx265", "yuv420p10le", "hevc", ffmpeg)),
        architecture = System.getProperty("os.arch"),
      )
    }
  }
