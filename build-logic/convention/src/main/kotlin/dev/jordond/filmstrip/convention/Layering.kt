package dev.jordond.filmstrip.convention

import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.kotlin.dsl.listProperty
import org.gradle.kotlin.dsl.register

internal enum class Layer(
  val mayDependOn: Set<Layer>,
  val mayTestWith: Set<Layer> = emptySet(),
) {
  Core(emptySet()),
  Effects(setOf(Core)),

  Filters(setOf(Core, Effects)),
  Transform(setOf(Core, Effects), mayTestWith = setOf(Filters)),
  Backend(setOf(Core, Effects, Transform), mayTestWith = setOf(Filters)),

  Player(setOf(Core, Effects, Transform, Backend), mayTestWith = setOf(Filters)),

  Binaries(setOf(Core, Effects, Transform, Backend), mayTestWith = setOf(Player)),

  Testing(setOf(Core)),
  Compose(setOf(Core, Effects, Transform, Backend, Player), mayTestWith = setOf(Testing)),
  ComposeUi(setOf(Core, Effects, Transform, Backend, Player, Compose)),
  Umbrella(setOf(Core, Effects, Transform, Backend, Player)),

  Io(setOf(Core)),
  IoCompose(setOf(Core, Io)),
  Fixtures(setOf(Core)),
}

private val UNLAYERED: Set<String> = setOf(":filmstrip-bom")

private val LAYERS: Map<String, Layer> =
  mapOf(
    ":filmstrip-core" to Layer.Core,
    ":filmstrip-effects" to Layer.Effects,
    ":filmstrip-effects-filters" to Layer.Filters,
    ":filmstrip-transform" to Layer.Transform,
    ":filmstrip-transform-media3" to Layer.Backend,
    ":filmstrip-transform-avfoundation" to Layer.Backend,
    ":filmstrip-transform-webcodecs" to Layer.Backend,
    ":filmstrip-transform-ffmpeg" to Layer.Backend,
    ":filmstrip-transform-ffmpeg-bundled" to Layer.Binaries,
    ":filmstrip-player" to Layer.Player,
    ":filmstrip-compose" to Layer.Compose,
    ":filmstrip-compose-ui" to Layer.ComposeUi,
    ":filmstrip" to Layer.Umbrella,
    ":filmstrip-io-filekit" to Layer.Io,
    ":filmstrip-io-filekit-compose" to Layer.IoCompose,
    ":filmstrip-io-kotlinx" to Layer.Io,
    ":filmstrip-io-okio" to Layer.Io,
    ":filmstrip-test-fixtures" to Layer.Fixtures,
    ":filmstrip-testing" to Layer.Testing,
  )

private val COMPOSE = setOf("org.jetbrains.compose", "androidx.compose")

private val MEDIA3_RUNTIMES = setOf("androidx.media3:media3-transformer", "androidx.media3:media3-exoplayer")

private val COMPOSE_ANNOTATIONS = setOf("androidx.compose.runtime:runtime-annotation")

private val MEDIA3_EFFECT_TYPES =
  setOf(
    "androidx.media3:media3-common",
    "androidx.media3:media3-effect",
    "androidx.media3:media3-datasource",
    "androidx.media3:media3-database",
  )

private val COMPOSE_ANNOTATION_IMPORTS = setOf("androidx.compose.runtime.Immutable", "androidx.compose.runtime.Stable")

private val FORBIDDEN_EXTERNALS: Map<Layer, Set<String>> =
  mapOf(
    Layer.Core to COMPOSE + "androidx.media3",
    Layer.Effects to COMPOSE + MEDIA3_RUNTIMES,
    Layer.Filters to COMPOSE + MEDIA3_RUNTIMES,
    Layer.Transform to COMPOSE + MEDIA3_RUNTIMES,
    Layer.Backend to COMPOSE,
    Layer.Binaries to COMPOSE,
    Layer.Player to COMPOSE,
    Layer.Umbrella to COMPOSE,
    Layer.Io to COMPOSE + "androidx.media3",
    Layer.IoCompose to setOf("androidx.media3"),
    Layer.Fixtures to COMPOSE,
    Layer.Testing to COMPOSE + "androidx.media3",
  )

private val NATIVE_PLAYBACK_AND_EXPORT =
  setOf(
    "platform.AVKit",
    "platform.AVFoundation.AVPlayer*",
    "platform.AVFoundation.AVAssetExportSession*",
    "platform.AVFoundation.AVAssetWriter*",
    "platform.AVFoundation.AVAssetReader*",
    "platform.VideoToolbox",
  )

private val PLAYER_PACKAGES: Map<String, Set<String>> =
  mapOf(
    "avfoundation" to setOf("composition", "failure", "interop", "time"),
    "media3" to setOf("bounds", "failure", "preview", "route", "still"),
    "ffmpeg" to setOf("failure", "preview"),
    "webcodecs" to setOf("failure", "preview"),
  )

private val BACKEND_INTERNALS = PLAYER_PACKAGES.keys.map { "dev.jordond.filmstrip.$it.internal" }.toSet()

private val PLAYER_IMPORTS =
  PLAYER_PACKAGES
    .flatMap { (backend, packages) -> packages.map { "dev.jordond.filmstrip.$backend.internal.$it" } }
    .toSet()

private val FORBIDDEN_IMPORTS: Map<Layer, Set<String>> =
  mapOf(
    Layer.Core to NATIVE_PLAYBACK_AND_EXPORT,
    Layer.Transform to NATIVE_PLAYBACK_AND_EXPORT,
    Layer.Backend to setOf("androidx.media3.exoplayer"),
    Layer.Player to BACKEND_INTERNALS,
    Layer.ComposeUi to setOf("androidx.compose.material"),
    Layer.Io to NATIVE_PLAYBACK_AND_EXPORT,
    Layer.IoCompose to NATIVE_PLAYBACK_AND_EXPORT,
  )

private val MEDIA3_TRACK_CHOICE_IMPORTS =
  setOf(
    "androidx.media3.exoplayer.trackselection",
    "androidx.media3.exoplayer.source.MediaSource",
    "androidx.media3.exoplayer.source.DefaultMediaSourceFactory",
    "androidx.media3.exoplayer.drm.DrmSessionManagerProvider",
    "androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy",
    "androidx.media3.exoplayer.upstream.CmcdConfiguration",
    "androidx.media3.exoplayer.util.ReleasableExecutor",
  )

private val MEDIA3_KEY_SEEK_IMPORTS =
  setOf(
    "androidx.media3.exoplayer.FormatHolder",
    "androidx.media3.exoplayer.LoadingInfo",
    "androidx.media3.exoplayer.SeekParameters",
    "androidx.media3.exoplayer.source.MediaPeriod",
    "androidx.media3.exoplayer.source.SampleStream",
    "androidx.media3.exoplayer.source.TrackGroupArray",
    "androidx.media3.exoplayer.source.WrappingMediaSource",
    "androidx.media3.exoplayer.upstream.Allocator",
  )

private val MEDIA3_STILL_DECODE_IMPORTS =
  setOf(
    "androidx.media3.exoplayer.RendererCapabilities",
    "androidx.media3.exoplayer.image",
  )

private val FIRST_FRAME_READ_IMPORTS =
  setOf(
    "platform.AVFoundation.AVAssetReader",
    "platform.AVFoundation.AVAssetReaderTrackOutput",
  )

private val ALLOWED_IMPORTS: Map<Layer, Set<String>> =
  mapOf(
    Layer.Core to FIRST_FRAME_READ_IMPORTS,
    Layer.Backend to MEDIA3_TRACK_CHOICE_IMPORTS + MEDIA3_KEY_SEEK_IMPORTS + MEDIA3_STILL_DECODE_IMPORTS,
    Layer.Player to PLAYER_IMPORTS,
  )

internal val TEST_FORBIDDEN_IMPORTS: Set<String> = setOf("platform.Foundation.NSTemporaryDirectory")

internal val Layer.forbiddenImports: Set<String>? get() = FORBIDDEN_IMPORTS[this]

internal val Layer.allowedImports: Set<String> get() = COMPOSE_ANNOTATION_IMPORTS + ALLOWED_IMPORTS[this].orEmpty()

private val CHECKED_SUFFIXES =
  listOf(
    "CompileClasspath",
    "RuntimeClasspath",
    "CompileKlibraries",
  )

fun Project.configureArchitectureGuards() {
  require(this == rootProject) { "configureArchitectureGuards() must be applied to the root project" }

  val missing = subprojects.map { it.path }.filter { it.startsWith(":filmstrip") && it !in LAYERS && it !in UNLAYERED }
  require(missing.isEmpty()) {
    "Missing from LAYERS in build-logic Layering.kt: ${missing.sorted().joinToString()}"
  }

  LAYERS.forEach { (path, module) ->
    val target = project(path)

    val importsTask =
      target.tasks.register<ForbiddenImportsTask>("checkForbiddenImports") {
        group = "verification"
        description = "Verifies $path contains no forbidden imports."
        moduleName.set(path)
        forbiddenPrefixes.set(module.forbiddenImports.orEmpty())
        testForbiddenPrefixes.set(TEST_FORBIDDEN_IMPORTS)
        allowedPrefixes.set(module.allowedImports)
        sources.from(target.layout.projectDirectory.dir("src"))
      }

    target.pluginManager.withPlugin("base") { target.tasks.named("check") { dependsOn(importsTask) } }

    val layeringTask =
      target.tasks.register<CheckLayeringTask>("checkLayering") {
        group = "verification"
        description = "Verifies $path obeys the filmstrip layering contract."
        moduleName.set(path)
        layer.set(module.name)
        layers.set(LAYERS.mapValues { it.value.name })
        unlayered.set(UNLAYERED)
        allowedLayers.set(module.mayDependOn.map(Layer::name))
        allowedTestLayers.set((module.mayDependOn + module.mayTestWith + Layer.Fixtures).map(Layer::name))
        forbiddenExternals.set(FORBIDDEN_EXTERNALS[module].orEmpty())
        allowedExternals.set(COMPOSE_ANNOTATIONS + MEDIA3_EFFECT_TYPES)
      }

    target.afterEvaluate {
      val checked = configurations.filter { it.isCanBeResolved && CHECKED_SUFFIXES.any(it.name::endsWith) }
      val mainRoots = objects.listProperty<ResolvedComponentResult>()
      val testRoots = objects.listProperty<ResolvedComponentResult>()
      checked.forEach {
        val roots = if (it.name.contains("Test")) testRoots else mainRoots
        roots.add(it.incoming.resolutionResult.rootComponent)
      }

      layeringTask.configure {
        inspectedConfigurations.set(checked.map { it.name }.toSet())
        mainIds.set(mainRoots.map { roots -> roots.flatMap(::flattenIds).toSet() })
        testIds.set(testRoots.map { roots -> roots.flatMap(::flattenIds).toSet() })
      }
    }

    target.pluginManager.withPlugin("base") { target.tasks.named("check") { dependsOn(layeringTask) } }
  }
}

private fun flattenIds(root: ResolvedComponentResult): Set<String> {
  val seen = mutableSetOf<ResolvedComponentResult>()
  val ids = mutableSetOf<String>()
  val queue = ArrayDeque(listOf(root))

  while (queue.isNotEmpty()) {
    val component = queue.removeFirst()
    if (!seen.add(component)) continue

    ids +=
      when (val id = component.id) {
        is ProjectComponentIdentifier -> id.projectPath
        is ModuleComponentIdentifier -> "${id.group}:${id.module}"
        else -> id.displayName
      }

    component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue.addLast(it.selected) }
  }

  return ids
}
