package dev.jordond.filmstrip.test

public sealed interface HeifPicture {
  public val name: String
  public val nclx: CicpTag?
  public val profile: ByteArray?
  public val ycbcr: List<Int>

  public fun codestream(): ByteArray

  public fun bytes(thumbnail: HeifThumbnail? = null): ByteArray

  public fun gridBytes(thumbnail: HeifThumbnail? = null): ByteArray

  public fun thumbnail(): HeifThumbnail
}
