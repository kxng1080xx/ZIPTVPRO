package com.ziptv.app

/**
 * Anime4K-style line art sharpening as one runtime shader, for Skia on PC and AGSL on Android 13+ (same language).
 * The picture is already scaled to the screen when this runs, so [px] = one *video* pixel in screen pixels (2.0 for
 * 960 wide on a 1920 screen) and every tap is that far apart: on the screen's own (interpolated) pixels any
 * sharpening rings into outlines.
 * Five taps (pixel + 4 neighbours), shared by both steps: TV GPUs run this at 4K, 9 taps made playback hitch.
 *  1. Dark lines: line art is darker than its surroundings, so deepen exactly that (pixel below its local blur);
 *     differences under the noise floor are left alone, so grain and compression blocks aren't touched.
 *  2. CAS (contrast-adaptive sharpening) over the same taps: crisp edges, flat areas stay flat.
 * Nothing is moved: v9's "push toward the brighter side" pass dragged every noisy pixel about and smeared the picture.
 */
const val ANIME4K_SKSL = """
uniform shader image;
uniform float2 px;
uniform float sharp;

float luma(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }
float3 at(float2 p) { return float3(image.eval(p).rgb); }

half4 main(float2 p) {
    float2 o = max(px, float2(1.0)); // 4K on a 1080p screen: never between screen pixels (that only blurs)
    float3 c = at(p);
    float3 n = at(p + float2(0.0, -o.y));
    float3 s = at(p + float2(0.0, o.y));
    float3 w = at(p + float2(-o.x, 0.0));
    float3 e = at(p + float2(o.x, 0.0));
    float lc = luma(c);
    float blur = (4.0 * lc + luma(n) + luma(s) + luma(w) + luma(e)) / 8.0;
    // 1. Dark lines.
    float dark = min(lc - blur, 0.0);
    dark *= smoothstep(0.012, 0.05, -dark);
    c = c + dark * (0.5 + sharp);
    // 2. CAS.
    float3 mn = min(min(min(n, w), min(e, s)), c);
    float3 mx = max(max(max(n, w), max(e, s)), c);
    float3 amp = sqrt(clamp(min(mn, 1.0 - mx) / max(mx, float3(0.0001)), 0.0, 1.0));
    float3 wt = amp * (-1.0 / mix(8.0, 5.0, sharp));
    c = ((n + w + e + s) * wt + c) / (1.0 + 4.0 * wt);
    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
}
"""

/** v9's default strength. */
const val ANIME4K_SHARP = 0.5f

/** [ANIME4K_SKSL]'s px for a [vw]x[vh] video drawn into a [w]x[h] box at [size]. */
fun anime4kPx(vw: Int, vh: Int, w: Float, h: Float, size: PictureSize): Pair<Float, Float> {
    val sx = w / vw; val sy = h / vh
    return when (size) {
        PictureSize.Fit -> minOf(sx, sy).let { it to it }
        PictureSize.Fill -> maxOf(sx, sy).let { it to it }
        PictureSize.Stretch -> sx to sy
    }
}
