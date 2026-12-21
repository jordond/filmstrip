package dev.jordond.filmstrip.test

import java.io.File
import java.io.IOException
import java.io.OutputStream

public fun File.writeAtomically(write: (OutputStream) -> Unit) {
  val partial = File.createTempFile("$name.", ".partial", absoluteFile.parentFile)
  try {
    partial.outputStream().use(write)
    if (!partial.renameTo(this)) throw IOException("could not move $partial over $this")
  } finally {
    partial.delete()
  }
}
