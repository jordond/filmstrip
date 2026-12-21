-keepclassmembers class androidx.media3.effect.DefaultGlFrameProcessor$Factory$Builder {
    androidx.media3.effect.DefaultGlFrameProcessor$Factory$Builder setFrameToGlTextureConverterFactory(androidx.media3.effect.FrameToGlTextureConverter$Factory);
    androidx.media3.effect.DefaultGlFrameProcessor$Factory$Builder setGlTextureFrameCompositorFactory(androidx.media3.effect.GlTextureFrameCompositor$Factory);
}
-keepclassmembers class androidx.media3.effect.DefaultGlTextureFrameCompositor$Factory {
    public <init>(androidx.media3.effect.GlTextureFrameCompositor$CompositorGlProgram$Factory);
}
