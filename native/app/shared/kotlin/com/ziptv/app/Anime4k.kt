package com.ziptv.app

/**
 * v9's Anime4K mode (src/components/upscaler.js) as one runtime shader, for Skia on PC and AGSL on Android 13+
 * (same language). The picture is already scaled to the screen when this runs, so:
 *  - [px] = one *video* pixel in screen pixels (2.0 for 960 wide on a 1920 screen): the line pass works at the
 *    video's resolution like v9's pass 1;
 *  - CAS (v9's last pass) works one screen pixel around.
 * ponytail: v9's 3 passes folded into 1 (CAS sees the unrefined neighbours); split into passes if lines halo.
 */
const val ANIME4K_SKSL = """
uniform shader image;
uniform float2 px;
uniform float sharp;

float luma(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }
float3 at(float2 p) { return float3(image.eval(p).rgb); }

half4 main(float2 p) {
    float3 c = at(p);
    float tl = luma(at(p + float2(-px.x, -px.y)));
    float t  = luma(at(p + float2(0.0, -px.y)));
    float tr = luma(at(p + float2(px.x, -px.y)));
    float l  = luma(at(p + float2(-px.x, 0.0)));
    float r  = luma(at(p + float2(px.x, 0.0)));
    float bl = luma(at(p + float2(-px.x, px.y)));
    float b  = luma(at(p + float2(0.0, px.y)));
    float br = luma(at(p + float2(px.x, px.y)));
    float gx = (tr + 2.0 * r + br) - (tl + 2.0 * l + bl);
    float gy = (bl + 2.0 * b + br) - (tl + 2.0 * t + tr);
    float g = sqrt(gx * gx + gy * gy);
    // Line art: pull edge pixels toward the side with more contrast (thinner, crisper lines).
    if (g > 0.02) {
        float2 d = normalize(float2(gx, gy)) * px * (0.5 + sharp * 0.75);
        float3 pPos = at(p + d);
        float3 pNeg = at(p - d);
        float lp = luma(pPos);
        float ln = luma(pNeg);
        if (abs(lp - ln) > 0.04) {
            c = mix(c, lp > ln ? pPos : pNeg, clamp(g * (0.8 + sharp * 0.8), 0.0, 0.85));
        }
    }
    // CAS: contrast-adaptive sharpening.
    float3 n = at(p + float2(0.0, -1.0));
    float3 w = at(p + float2(-1.0, 0.0));
    float3 e = at(p + float2(1.0, 0.0));
    float3 s = at(p + float2(0.0, 1.0));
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
