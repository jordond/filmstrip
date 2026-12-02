package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectResolver
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.PlatformEffect
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.HueRotate
import dev.jordond.filmstrip.effects.color.Invert
import dev.jordond.filmstrip.effects.color.RgbAdjustment
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.color.Sepia
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.color.isDiagonal
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.retainedRect
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.effects.overlay.AnimatedGraph
import dev.jordond.filmstrip.effects.overlay.HeldBytes
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.LoweringPictures
import dev.jordond.filmstrip.effects.overlay.LoweringShare
import dev.jordond.filmstrip.effects.overlay.OverlayPictureDecoder
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.effects.overlay.encodedRead
import dev.jordond.filmstrip.effects.overlay.filterGraphOverlay
import dev.jordond.filmstrip.effects.overlay.filterGraphText
import dev.jordond.filmstrip.effects.spatial.GaussianBlur
import dev.jordond.filmstrip.effects.spatial.Vignette
import dev.jordond.filmstrip.effects.spatial.blurFragment
import dev.jordond.filmstrip.effects.spatial.vignetteFragment
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import java.util.Locale
import kotlin.math.PI

/**
 * Lowers the built-in catalogue onto a filter graph.
 *
 * Every lowering is a pure function of the spec and the resolved [Attributes], and needs no
 * toolchain installed. An overlay is the one lowering that reads anything. An image overlay needs the picture's own
 * pixel size to place it. One on an HDR grade decodes the picture to carry it onto the grade's signal, and one on an
 * SDR grade decodes a picture that describes its color, or a JPEG XL, to draw it in that color. A text overlay is
 * drawn to a picture with the JVM's own fonts and placed the same way.
 * The backend's [OverlayPictureDecoder] decodes and sizes every picture when there is one, and the
 * JDK reads them when there is none.
 */
public actual class BuiltInEffectResolver : EffectResolver {
  private val pictureDecoder: OverlayPictureDecoder?
  private val pictures = LoweringPictures<HeldBytes> { it.encodedRead() }
  private val atlases = LoweringShare<HdrTransfer?, AnimatedGraph>()

  public actual constructor() {
    pictureDecoder = null
  }

  /**
   * Creates the catalogue for a backend that reads overlay pictures the JDK cannot.
   *
   * The ffmpeg backend builds its catalogue this way when it finds a [BuiltInEffectResolver] in the resolver list it
   * was given. It matches that type exactly, so a resolver of your own that wraps a [BuiltInEffectResolver] keeps the
   * JDK-only reads unless it builds the one it wraps with this constructor. Without a decoder, a picture the JDK
   * cannot decode is refused, such as a WebP or JPEG XL, and on every grade so is an AVIF, HEIC, GIF or any other
   * format the graph cannot repeat from its bytes alone.
   *
   * With a decoder, a URL only ffmpeg opens, such as an `https` one, is drawn from its decode, and refused when that
   * decode describes its color, since this process cannot read the description its container carries.
   *
   * @param pictureDecoder Decodes and sizes every overlay picture the catalogue reads.
   */
  @InternalFilmstripApi
  public constructor(pictureDecoder: OverlayPictureDecoder) {
    this.pictureDecoder = pictureDecoder
  }

  /**
   * Reads every overlay picture [composition] names by path or URI, so one named twice is one read for this lowering,
   * and holds the atlas of every animated picture it names, so one named twice is composited and decoded once.
   */
  override suspend fun prepare(composition: Composition) {
    pictures.readFor(composition)
    atlases.readFor(composition)
  }

  actual override fun resolve(
    spec: EffectSpec,
    capabilities: RenderCapabilities,
    attributes: Attributes,
  ): EffectResolution? {
    if (capabilities.api != RenderApi.FilterGraph) return null

    return when (spec) {
      is Rotate -> {
        fragment(rotate(spec, attributes.inputSize))
      }
      is Flip -> {
        fragment(listOf(FilterNode(if (spec.axis == FlipAxis.Horizontal) "hflip" else "vflip")))
      }
      is Crop -> {
        fragment(
          if (spec.fit ==
            Fit.Crop
          ) {
            listOf(spec.retainedRect(attributes.inputSize).cropNode(attributes.inputSize))
          } else {
            emptyList()
          },
        )
      }
      is CropRect -> {
        fragment(listOf(spec.rect.cropNode(attributes.inputSize)))
      }
      is KenBurns -> {
        EffectResolution.Unsupported(spec.id, PAN_PENDING)
      }
      is Scale -> {
        fragment(emptyList())
      }
      is Brightness,
      is RgbAdjustment,
      is Contrast,
      is Saturation,
      is HueRotate,
      is Sepia,
      is Invert,
      is ColorMatrix,
      -> {
        colorMatrix(spec, attributes.hdrTransfer)
      }
      is GaussianBlur -> {
        EffectResolution.Resolved(
          PlatformEffect(blurFragment(spec, attributes.inputSize, attributes.storedSize, attributes.hdrTransfer)),
        )
      }
      is Vignette -> {
        EffectResolution.Resolved(
          PlatformEffect(vignetteFragment(spec, attributes.inputSize, attributes.storedSize, attributes.hdrTransfer)),
        )
      }
      is ImageOverlay -> {
        filterGraphOverlay(spec, attributes, pictureDecoder, pictures[spec.image], atlases = atlases)
      }
      is TextOverlay -> {
        filterGraphText(spec, capabilities, attributes)
      }
      else -> {
        null
      }
    }
  }

  private fun fragment(chain: List<FilterNode>): EffectResolution =
    EffectResolution.Resolved(PlatformEffect(FilterFragment(chain = chain)))

  private fun rotate(
    spec: Rotate,
    inputSize: Size,
  ): List<FilterNode> =
    when (((spec.degrees % FULL_TURN) + FULL_TURN) % FULL_TURN) {
      QUARTER_TURN -> {
        listOf(FilterNode("transpose", "dir" to "cclock"))
      }
      HALF_TURN -> {
        listOf(FilterNode("hflip"), FilterNode("vflip"))
      }
      THREE_QUARTER_TURN -> {
        listOf(FilterNode("transpose", "dir" to "clock"))
      }
      else -> {
        val frame = spec.turnedFrame(inputSize)
        listOf(
          FilterNode(
            "rotate",
            "a" to (-spec.degrees * PI / HALF_TURN).toString(),
            "ow" to frame.width.toString(),
            "oh" to frame.height.toString(),
            "c" to "black",
          ),
        )
      }
    }

  private fun colorMatrix(
    spec: EffectSpec,
    transfer: HdrTransfer?,
  ): EffectResolution {
    val matrix = checkNotNull(colorMatrixOf(spec)) { "${spec.id} has no matrix to lower." }
    return when {
      transfer != null -> EffectResolution.Resolved(PlatformEffect(gradedOnTables(matrix, transfer)))
      !matrix.isDiagonal -> cubeLut(matrix)
      else -> fragment(listOf(diagonalLut(matrix)))
    }
  }

  private fun diagonalLut(matrix: ColorMatrix): FilterNode =
    FilterNode(
      "lutrgb",
      "r" to channelExpression(matrix.rr, matrix.rBias),
      "g" to channelExpression(matrix.gg, matrix.gBias),
      "b" to channelExpression(matrix.bb, matrix.bBias),
    )

  private fun channelExpression(
    scale: Float,
    bias: Float,
  ): String = "clip(round(val*$scale+$bias*maxval),minval,maxval)"

  private fun cubeLut(matrix: ColorMatrix): EffectResolution {
    val sidecar = Sidecar(cube(matrix).encodeToByteArray(), "cube")

    return EffectResolution.Resolved(
      PlatformEffect(
        FilterFragment(
          chain = listOf(FilterNode("lut3d", "file" to sidecar.placeholder)),
          sidecars = listOf(sidecar),
        ),
      ),
    )
  }

  private fun cube(matrix: ColorMatrix): String =
    buildString {
      appendLine("LUT_3D_SIZE $CUBE_SIZE")
      for (blue in 0..1) {
        for (green in 0..1) {
          for (red in 0..1) {
            val r = corner(matrix.rr, matrix.rg, matrix.rb, matrix.rBias, red, green, blue)
            val g = corner(matrix.gr, matrix.gg, matrix.gb, matrix.gBias, red, green, blue)
            val b = corner(matrix.br, matrix.bg, matrix.bb, matrix.bBias, red, green, blue)
            appendLine("${entry(r)} ${entry(g)} ${entry(b)}")
          }
        }
      }
    }

  private fun corner(
    fromRed: Float,
    fromGreen: Float,
    fromBlue: Float,
    bias: Float,
    red: Int,
    green: Int,
    blue: Int,
  ): Double =
    (fromRed.toDouble() * red + fromGreen.toDouble() * green + fromBlue.toDouble() * blue + bias)
      .coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble())

  private fun entry(value: Double): String = String.format(Locale.ROOT, CUBE_ENTRY_FORMAT, value)
}

private const val CUBE_SIZE = 2
private const val CUBE_ENTRY_FORMAT = "%.7f"

private const val FULL_TURN = 360
private const val QUARTER_TURN = 90
private const val HALF_TURN = 180
private const val THREE_QUARTER_TURN = 270

private const val PAN_PENDING =
  "A pan moves the region it shows on every frame, and this backend resolves a crop to whole " +
    "pixels once at plan time so that the plan and the export cannot disagree about the frame. " +
    "The time-varying form has not landed here yet."
