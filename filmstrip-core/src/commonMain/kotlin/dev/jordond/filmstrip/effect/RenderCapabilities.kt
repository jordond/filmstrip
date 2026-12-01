package dev.jordond.filmstrip.effect

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.ColorSpace

/**
 * What the platform can actually render, on this device, right now.
 *
 * Handed to every [EffectResolver], which advertises what it can resolve against it. Constructed by
 * filmstrip only.
 *
 * @property api Which rendering API is behind the pipeline.
 * @property supportsFragmentShader True when fragment shaders can run here.
 * @property supportsComputeShader True when compute shaders can run here.
 * @property supportsHdr True when HDR can be rendered without tone-mapping.
 * @property colorSpaces The color spaces this device can render into.
 * @property maxTextureSize The longest texture edge the pipeline accepts, in pixels.
 * @property features The additive capabilities present here.
 */
public class RenderCapabilities
  @InternalFilmstripApi
  constructor(
    public val api: RenderApi,
    public val supportsFragmentShader: Boolean,
    public val supportsComputeShader: Boolean,
    public val supportsHdr: Boolean,
    public val colorSpaces: Set<ColorSpace>,
    public val maxTextureSize: Int,
    public val features: Set<RenderFeature>,
  ) {
    /**
     * Checks for one capability.
     *
     * @return true when [feature] is available here.
     */
    public fun has(feature: RenderFeature): Boolean = feature in features

    override fun toString(): String = "RenderCapabilities(api=$api, maxTextureSize=$maxTextureSize, features=$features)"
  }

/**
 * Which rendering API is behind the effect pipeline.
 *
 * Every resolver gates on the one it was written for and declines the rest, which is what keeps a new
 * member from silently routing effects into a resolver that cannot render them.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface RenderApi {
  /**
   * Android's Media3 effect pipeline.
   */
  public data object OpenGlEs : RenderApi

  /**
   * Apple, with a Metal-backed context.
   */
  public data object Metal : RenderApi

  /**
   * Apple, with a CPU or unspecified Core Image context.
   */
  public data object CoreImage : RenderApi

  /**
   * No GPU path available.
   */
  public data object Software : RenderApi

  /**
   * A browser, with a WebGL 2 context on an `OffscreenCanvas`.
   */
  public data object WebGl : RenderApi

  /**
   * A declarative filter graph, run by an external toolchain rather than in this process.
   */
  public data object FilterGraph : RenderApi

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [RenderApi]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : RenderApi

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<RenderApi> = listOf(OpenGlEs, Metal, CoreImage, Software, WebGl, FilterGraph)
  }
}

/**
 * Additive capability flags.
 *
 * Ask [RenderCapabilities.has] for the ones a resolver needs. A resolver that does not recognize a
 * flag never asks for it, so new ones can be added without breaking it.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface RenderFeature {
  /**
   * Tone-mapping between HDR and SDR is available.
   */
  public data object HdrToneMapping : RenderFeature

  /**
   * YUV frames can be sampled directly.
   */
  public data object YuvSampling : RenderFeature

  /**
   * Decoder output can be sampled directly as an external texture.
   */
  public data object ExternalTexture : RenderFeature

  /**
   * An effect may render in more than one pass.
   */
  public data object MultipassRender : RenderFeature

  /**
   * Text can be rasterized into a frame.
   */
  public data object TextRendering : RenderFeature

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [RenderFeature]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : RenderFeature

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<RenderFeature> =
      listOf(HdrToneMapping, YuvSampling, ExternalTexture, MultipassRender, TextRendering)
  }
}
