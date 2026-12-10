package dev.jordond.filmstrip.convention.testmedia

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

abstract class PublishTestMediaTask
  @Inject
  constructor(
    private val exec: ExecOperations,
  ) : DefaultTask() {
    @get:Input
    abstract val specs: ListProperty<FixtureSpec>

    @get:Input
    abstract val kept: ListProperty<String>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fixtures: DirectoryProperty

    @get:Internal
    abstract val manifest: RegularFileProperty

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val generated: RegularFileProperty

    @get:Internal
    @get:Option(option = "no-upload", description = "Write the manifest and print the keys without uploading.")
    abstract val noUpload: Property<Boolean>

    @get:Internal
    @get:Option(option = "account", description = "Cloudflare account that owns the bucket.")
    abstract val account: Property<String>

    @get:Internal
    abstract val repin: Property<Boolean>

    @TaskAction
    fun publish() {
      val upload = !noUpload.getOrElse(false)
      val directory = fixtures.get().asFile
      val declared = specs.get().map { it.fileName }.toSet() + kept.get()
      val generatedName = generated.orNull?.asFile?.name
      directory
        .listFiles { file -> file.isFile && file.name !in declared && file.name != generatedName }
        ?.sortedBy { it.name }
        ?.forEach { logger.lifecycle("ignoring ${it.name}, no declared fixture has that name") }

      val entries =
        publishFixtures(
          specs = specs.get(),
          directory = directory,
          manifest = manifest.get().asFile,
          generated = generated.orNull?.asFile,
          repin = repin.getOrElse(false),
          upload = if (upload) ::put else null,
          kept = kept.get(),
        )

      if (!upload) {
        entries.forEach {
          logger.lifecycle("${it.fileName}  ${it.bytes} bytes  ${TestMediaManifest.urlFor(it)}")
        }
        return
      }
      logger.lifecycle("published ${entries.size} fixtures, ${manifest.get().asFile.name} written")
    }

    private fun put(
      entry: TestMediaEntry,
      file: File,
    ) {
      logger.lifecycle("publishing ${entry.fileName}")
      exec.exec {
        commandLine(
          WRANGLER,
          "r2",
          "object",
          "put",
          "${TestMediaManifest.BUCKET}/${TestMediaManifest.keyFor(entry)}",
          "--file",
          file.absolutePath,
          "--content-type",
          MEDIA_TYPES.getValue(entry.extension),
          "--remote",
        )
        account.orNull?.let { environment("CLOUDFLARE_ACCOUNT_ID", it) }
      }
    }
  }

internal fun publishFixtures(
  specs: List<FixtureSpec>,
  directory: File,
  manifest: File,
  generated: File?,
  repin: Boolean,
  upload: ((TestMediaEntry, File) -> Unit)?,
  kept: List<String> = emptyList(),
): List<TestMediaEntry> {
  requireEveryFixture(specs, directory)
  requireVerifiedFixtures(specs, directory, manifest, generated)

  val files = specs.map { it.fileName }.sorted().map(directory::resolve)
  if (files.isEmpty()) throw GradleException("no fixtures declared for $directory, nothing to publish")

  val keptEntries = keptEntries(kept, directory, manifest)
  val entries =
    files.map { TestMediaEntry(fileName = it.name, sha256 = TestMediaManifest.digestOf(it), bytes = it.length()) }
  val build = generated?.let(TestMediaManifest::readBuild)
  requireSameBuild(manifest, build, entries, repin)

  upload?.let { put -> entries.forEach { put(it, directory.resolve(it.fileName)) } }
  TestMediaManifest.write(manifest, entries + keptEntries, build)
  return entries
}

internal fun keptEntries(
  kept: List<String>,
  directory: File,
  pinned: File,
): List<TestMediaEntry> {
  if (kept.isEmpty()) return emptyList()
  val pins = if (pinned.isFile) TestMediaManifest.read(pinned).associateBy { it.fileName } else emptyMap()

  val missing = kept.filter { it !in pins }
  if (missing.isNotEmpty()) {
    throw GradleException(
      "not publishing, ${missing.joinToString(", ")} is kept by hand but ${pinned.name} has no row for it. " +
        "Upload the clip and pin its row first.",
    )
  }

  val changed =
    kept.filter { name ->
      val file = directory.resolve(name)
      file.isFile && TestMediaManifest.digestOf(file) != pins.getValue(name).sha256
    }
  if (changed.isNotEmpty()) {
    throw GradleException(
      "not publishing, ${changed.joinToString(", ")} in $directory no longer hashes to its pin in ${pinned.name}.",
    )
  }
  return kept.map { pins.getValue(it) }
}

internal fun requireSameBuild(
  pinned: File,
  build: String?,
  entries: List<TestMediaEntry>,
  repin: Boolean,
) {
  if (repin || !pinned.isFile) return
  val pinnedBuild = TestMediaManifest.readBuild(pinned)
  if (build != null && build == pinnedBuild) return

  val pins = TestMediaManifest.read(pinned).associate { it.fileName to it.sha256 }
  val changed = entries.filter { entry -> pins[entry.fileName]?.let { it != entry.sha256 } == true }
  if (changed.isEmpty()) return

  throw GradleException(
    "not publishing, ${changed.size} fixtures changed on ffmpeg ${build ?: "of an unknown build"} where " +
      "${pinned.name} was pinned on ffmpeg ${pinnedBuild ?: "of an unknown build"}: " +
      "${changed.joinToString(", ") { it.fileName }}. Another build encodes the same spec to other bytes. Publish " +
      "from the pinned build, or pass -PrepinFixtures to re-pin every changed fixture on this one.",
  )
}

internal fun requireOnPath(
  tool: String,
  path: String,
) {
  val found =
    path
      .split(File.pathSeparatorChar)
      .filter { it.isNotEmpty() }
      .any { File(it, tool).canExecute() }
  if (!found) {
    throw GradleException(
      "$tool is not on the PATH. Install it, or pass --no-upload to only write the manifest.",
    )
  }
}

private val MEDIA_TYPES: Map<String, String> =
  mapOf("mp4" to "video/mp4", "mkv" to "video/x-matroska", "ts" to "video/mp2t", "webm" to "video/webm")
