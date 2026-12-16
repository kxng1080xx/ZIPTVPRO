package com.ziptv.app

import kotlin.test.Test

/** The player swallows a shader that doesn't compile (Anime4K would just do nothing): compile it here instead. */
class Anime4kShaderTest {
    @Test fun shaderCompiles() {
        org.jetbrains.skia.RuntimeEffect.makeForShader(ANIME4K_SKSL).close()
    }
}
