package dev.jordond.filmstrip.convention

import java.io.File

/**
 * The first line every klib ABI dump starts with.
 */
private const val KLIB_HEADER = "// Klib ABI Dump"

/**
 * Whether [dump] is a klib dump rather than one in the JVM format.
 */
internal fun isKlibDump(dump: String): Boolean = dump.startsWith(KLIB_HEADER)

/**
 * Reads a JVM format dump into its classes, keyed by the class's binary name with each member line trimmed.
 *
 * A class line is any line outside a block that ends in `{`. Its name is the last word before an optional ` : `
 * supertype list.
 */
internal fun jvmClasses(dump: String): Map<String, List<String>> {
  val classes = linkedMapOf<String, MutableList<String>>()
  var current: MutableList<String>? = null
  dump.lineSequence().forEach { line ->
    when {
      current == null && line.endsWith("{") -> {
        val name =
          line
            .removeSuffix("{")
            .trim()
            .substringBefore(" : ")
            .substringAfterLast(' ')
        current = classes.getOrPut(name) { mutableListOf() }
      }
      line.trim() == "}" -> {
        current = null
      }
      line.isNotBlank() -> {
        current?.add(line.trim())
      }
    }
  }
  return classes
}

/**
 * The klib declarations of [dump], one per line, each trimmed and carrying its signature comment.
 *
 * Headers, target lists, aliases and closing braces are left out, since none of them is a declaration.
 */
internal fun klibDeclarations(dump: String): Set<String> =
  dump
    .lineSequence()
    .map(String::trim)
    .filter { !it.startsWith("//") && " // " in it && '|' in it }
    .toSet()

/**
 * The klib class a declaration line belongs to, read off its signature comment.
 *
 * `// pkg/Outer.Inner.member|...` gives `pkg/Outer.Inner`, and a top level function gives its package.
 */
internal fun klibOwner(declaration: String): String =
  declaration.substringAfter(" // ").substringBefore('|').substringBeforeLast('.')

/**
 * Every dump under each `<module>/api` directory of [root], skipping the `released` copies.
 */
internal fun abiDumps(root: File): List<File> =
  root
    .listFiles()
    .orEmpty()
    .map { File(it, "api") }
    .filter(File::isDirectory)
    .flatMap { api ->
      api
        .walkTopDown()
        .onEnter { it.name != RELEASED_DIR }
        .filter { it.isFile && it.name.endsWith(".api") }
        .toList()
    }.sortedBy(File::getPath)

/**
 * The directory under a module's `api` that holds the dumps of its last release.
 */
internal const val RELEASED_DIR = "released"
