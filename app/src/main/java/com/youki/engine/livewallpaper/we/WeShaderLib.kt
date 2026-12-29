package com.youki.engine.livewallpaper.we

import org.json.JSONObject

/**
 * Turns a Wallpaper Engine shader (the project's own .vert / .frag files) into GLSL ES 1.00 that an
 * Android GPU can compile. WE shaders are written in a desktop-GLSL / HLSL-flavoured dialect:
 *  • `// [COMBO] {…}` comments and texture annotations define compile-time switches → `#define`s,
 *  • `#include "common.h"` etc. → our own re-implementation of those helper headers,
 *  • integer literals used in float maths (`1 - x`, `M_PI * 2`) → floats (ES has no implicit conversion).
 */
object WeShaderLib {

    private const val COMMON_H = """
#define M_PI 3.14159265359
#define M_PI_2 6.28318530718
#define SQRT_2 1.41421356237
#define texSample2D texture2D
#define texSample2DLod(s, uv, l) texture2D(s, uv)
#define mul(x, y) ((y) * (x))
#define frac fract
#define atan2 atan
#define lerp mix
#define saturate(x) clamp(x, 0.0, 1.0)
#define fmod(x, y) ((x) - (y) * floor((x) / (y)))
#define float2 vec2
#define float3 vec3
#define float4 vec4
#define float3x3 mat3
#define float4x4 mat4
#define CAST2(x) (vec2(x))
#define CAST3(x) (vec3(x))
#define CAST4(x) (vec4(x))
#define CAST3X3(x) (mat3(x))
vec2 rotateVec2(vec2 v, float r) {
    float c = cos(r);
    float s = sin(r);
    return vec2(v.x * c - v.y * s, v.x * s + v.y * c);
}
float greyscale(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
vec3 rgb2hsv(vec3 c) {
    vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
    vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
    vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
    float d = q.x - min(q.w, q.y);
    float e = 1.0e-10;
    return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}
vec3 hsv2rgb(vec3 c) {
    vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
    vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
    return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
}
"""

    private const val PERSPECTIVE_H = """
mat3 inverse(mat3 m) {
    float a00 = m[0][0], a01 = m[0][1], a02 = m[0][2];
    float a10 = m[1][0], a11 = m[1][1], a12 = m[1][2];
    float a20 = m[2][0], a21 = m[2][1], a22 = m[2][2];
    float b01 = a22 * a11 - a12 * a21;
    float b11 = -a22 * a10 + a12 * a20;
    float b21 = a21 * a10 - a11 * a20;
    float det = a00 * b01 + a01 * b11 + a02 * b21;
    return mat3(b01, (-a22 * a01 + a02 * a21), (a12 * a01 - a02 * a11),
                b11, (a22 * a00 - a02 * a20), (-a12 * a00 + a02 * a10),
                b21, (-a21 * a00 + a01 * a20), (a11 * a00 - a01 * a10)) / det;
}
mat3 squareToQuad(vec2 p0, vec2 p1, vec2 p2, vec2 p3) {
    float dx1 = p1.x - p2.x;
    float dx2 = p3.x - p2.x;
    float dx3 = p0.x - p1.x + p2.x - p3.x;
    float dy1 = p1.y - p2.y;
    float dy2 = p3.y - p2.y;
    float dy3 = p0.y - p1.y + p2.y - p3.y;
    float det = dx1 * dy2 - dx2 * dy1;
    float g = (dx3 * dy2 - dx2 * dy3) / det;
    float h = (dx1 * dy3 - dx3 * dy1) / det;
    return mat3(p1.x - p0.x + g * p1.x, p1.y - p0.y + g * p1.y, g,
                p3.x - p0.x + h * p3.x, p3.y - p0.y + h * p3.y, h,
                p0.x, p0.y, 1.0);
}
"""


    /** Gaussian blur helpers of WE's common_blur.h (blur3/5/7/9/13 and the alpha-aware "a" variants). */
    private fun blurFn(name: String, radius: Int, sigma: String, alpha: Boolean): String {
        val acc = if (alpha)
            "float a = c.a * w; rgb += c.rgb * a; sa += a; ws += w;"
        else "acc += c * w; ws += w;"
        val res = if (alpha) "return vec4(rgb / max(sa, 0.00001), sa / ws);" else "return acc / ws;"
        return """
vec4 $name(vec2 coord, vec2 step) {
    vec4 acc = vec4(0.0); vec3 rgb = vec3(0.0); float sa = 0.0; float ws = 0.0;
    for (int i = -$radius; i <= $radius; i++) {
        float x = float(i);
        float w = exp(-0.5 * x * x / ($sigma * $sigma));
        vec4 c = texSample2D(g_Texture0, coord + step * x);
        $acc
    }
    $res
}
"""
    }
    private val COMMON_BLUR_H: String by lazy {
        val k = listOf("3" to (1 to "0.7"), "5" to (2 to "1.0"), "7" to (3 to "1.3"), "9" to (4 to "1.7"), "13" to (6 to "2.5"))
        k.joinToString("") { (n, rs) -> blurFn("blur$n", rs.first, rs.second, false) + blurFn("blur${n}a", rs.first, rs.second, true) }
    }

    /**
     * ApplyBlending of common_blending.h. The maths are the standard Photoshop formulas. The numbering of
     * BLENDMODE follows the usual Photoshop list (WE's own header is not public) – see BLEND_MODE_NAMES.
     */
    private const val COMMON_BLENDING_H = """
float YkDodge(float b, float s) { return s >= 1.0 ? s : min(b / (1.0 - s), 1.0); }
float YkBurn(float b, float s) { return s <= 0.0 ? s : max(1.0 - (1.0 - b) / s, 0.0); }
float YkOverlay(float b, float s) { return b < 0.5 ? 2.0 * b * s : 1.0 - 2.0 * (1.0 - b) * (1.0 - s); }
float YkSoft(float b, float s) { return s < 0.5 ? 2.0 * b * s + b * b * (1.0 - 2.0 * s) : sqrt(b) * (2.0 * s - 1.0) + 2.0 * b * (1.0 - s); }
float YkVivid(float b, float s) { return s < 0.5 ? YkBurn(b, 2.0 * s) : YkDodge(b, 2.0 * (s - 0.5)); }
float YkPin(float b, float s) { return s < 0.5 ? min(b, 2.0 * s) : max(b, 2.0 * (s - 0.5)); }
float YkHardMix(float b, float s) { return YkVivid(b, s) < 0.5 ? 0.0 : 1.0; }
#define YK_CH(f) vec3(f(A.r, B.r), f(A.g, B.g), f(A.b, B.b))
vec3 BlendNormal(vec3 A, vec3 B, float o) { return mix(A, B, o); }
vec3 YkBlend(int mode, vec3 A, vec3 B) {
    if (mode == 1) return min(A, B);                                   // darken
    if (mode == 2) return A * B;                                       // multiply
    if (mode == 3) return YK_CH(YkBurn);                               // colour burn
    if (mode == 4) return max(A + B - 1.0, 0.0);                       // linear burn
    if (mode == 5) return max(A, B);                                   // lighten
    if (mode == 6) return 1.0 - (1.0 - A) * (1.0 - B);                 // screen
    if (mode == 7) return YK_CH(YkDodge);                              // colour dodge
    if (mode == 8) return min(A + B, 1.0);                             // linear dodge (add)
    if (mode == 9) return YK_CH(YkOverlay);                            // overlay
    if (mode == 10) return YK_CH(YkSoft);                              // soft light
    if (mode == 11) return vec3(YkOverlay(B.r, A.r), YkOverlay(B.g, A.g), YkOverlay(B.b, A.b)); // hard light
    if (mode == 12) return YK_CH(YkVivid);                             // vivid light
    if (mode == 13) return clamp(A + 2.0 * B - 1.0, 0.0, 1.0);         // linear light
    if (mode == 14) return YK_CH(YkPin);                               // pin light
    if (mode == 15) return YK_CH(YkHardMix);                           // hard mix
    if (mode == 16) return abs(A - B);                                 // difference
    if (mode == 17) return A + B - 2.0 * A * B;                        // exclusion
    if (mode == 18) return max(A - B, 0.0);                            // subtract
    if (mode == 19) return A / max(B, vec3(0.0001));                   // divide
    return B;                                                          // normal
}
vec3 ApplyBlending(int mode, vec3 A, vec3 B, float o) { return mix(A, clamp(YkBlend(mode, A, B), 0.0, 1.0), o); }
"""

    /** common_composite.h: how an effect's result is combined with the layer it came from (COMPOSITE combo). */
    private const val COMMON_COMPOSITE_H = """
vec2 ApplyCompositeOffset(vec2 coord, vec2 res) { return coord; }
vec4 ApplyComposite(vec4 old, vec4 nw) {
#if COMPOSITEMONO
    float g = dot(nw.rgb, vec3(0.299, 0.587, 0.114));
    nw.rgb = vec3(g);
#endif
#if COMPOSITE == 1
    float oa = nw.a + old.a * (1.0 - nw.a);
    return vec4(ApplyBlending(BLENDMODE, old.rgb, nw.rgb, nw.a), oa);
#elif COMPOSITE == 2
    float ua = old.a + nw.a * (1.0 - old.a);
    return vec4(mix(nw.rgb, old.rgb, old.a), ua);
#elif COMPOSITE == 3
    return vec4(nw.rgb, nw.a * old.a);
#else
    return nw;
#endif
}
"""

    private const val BLENDING_GUARDED = "#ifndef YK_BLENDING_BODY\n#define YK_BLENDING_BODY\n" + COMMON_BLENDING_H + "#endif\n"

    /** Headers that use globals (g_Texture0) and therefore must come after the shader's own uniforms. */
    private val lateHeaders = setOf("common_blur.h")

    private val headers: Map<String, String> by lazy {
        mapOf("common.h" to COMMON_H, "common_perspective.h" to PERSPECTIVE_H,
              "common_blur.h" to COMMON_BLUR_H, "common_blending.h" to BLENDING_GUARDED,
              "common_composite.h" to BLENDING_GUARDED + COMMON_COMPOSITE_H)
    }
    private val defineRe = Regex("^\\s*#\\s*define\\s+([A-Za-z_]\\w*)", RegexOption.MULTILINE)
    private val mainRe = Regex("\\bvoid\\s+main\\s*\\(")

    private val comboRe = Regex("//\\s*\\[COMBO]\\s*(\\{.*\\})")
    private val samplerRe = Regex("uniform\\s+sampler2D\\s+g_Texture(\\d+)\\s*;\\s*//\\s*(\\{.*\\})")
    private val includeRe = Regex("^\\s*#include\\s+\"([^\"]+)\"", RegexOption.MULTILINE)
    private val ifRe = Regex("^\\s*#\\s*(?:if|elif)\\b(.*)$", RegexOption.MULTILINE)
    private val skipLineRe = Regex("\\bfor\\s*\\(|\\bint\\b|\\bivec\\d\\b|\\bwhile\\b")
    private val bracketRe = Regex("\\[[^\\]]*]")
    private val intLiteralRe = Regex("(?<![\\w.])(?<![eE][+-])(\\d+)(?![\\w.])")

    /** One `uniform` of a shader, with the editor annotation WE puts after it. */
    class Uniform(val type: String, val name: String, val meta: JSONObject?, val arrayLen: Int = 0)

    private val uniformRe = Regex("uniform\\s+(float|int|vec2|vec3|vec4|mat3|mat4|sampler2D)\\s+(\\w+)\\s*(?:\\[(\\d+)])?\\s*;\\s*(?://\\s*(\\{.*\\}))?")

    fun uniforms(vararg sources: String): List<Uniform> {
        val seen = LinkedHashMap<String, Uniform>()
        for (src in sources) for (line in norm(src).split('\n')) {
            val m = uniformRe.find(line) ?: continue
            val meta = m.groupValues[4].takeIf { it.isNotBlank() }?.let { try { JSONObject(it) } catch (_: Throwable) { null } }
            val name = m.groupValues[2]
            if (!seen.containsKey(name) || (seen[name]?.meta == null && meta != null))
                seen[name] = Uniform(m.groupValues[1], name, meta, m.groupValues[3].toIntOrNull() ?: 0)
        }
        return seen.values.toList()
    }

    private fun norm(t: String) = t.replace("\r\n", "\n").replace('\r', '\n')

    /**
     * Compile-time switches. Defaults come from `[COMBO]` lines; a texture with a `combo` annotation is
     * ON when a texture is bound in that slot; [override] (scene / material `combos`) wins over everything.
     */
    fun collectCombos(sources: List<String>, override: Map<String, Int>, boundSlots: Set<Int>): Map<String, Int> {
        val combos = LinkedHashMap<String, Int>()
        for (src in sources) for (line in norm(src).split('\n')) {
            comboRe.find(line)?.let { m ->
                try {
                    val j = JSONObject(m.groupValues[1])
                    if (j.has("combo") && !combos.containsKey(j.getString("combo")))
                        combos[j.getString("combo")] = j.optInt("default", 0)
                } catch (_: Throwable) { }
            }
            samplerRe.find(line)?.let { m ->
                try {
                    val j = JSONObject(m.groupValues[2])
                    if (j.has("combo")) combos[j.getString("combo")] = if (m.groupValues[1].toInt() in boundSlots) 1 else 0
                } catch (_: Throwable) { }
            }
        }
        combos.putAll(override)
        return combos
    }

    private fun fixLiterals(code: String): String = code.split('\n').joinToString("\n") { line ->
        val s = line.trim()
        if (s.startsWith("#") || skipLineRe.containsMatchIn(s)) return@joinToString line
        val cm = line.indexOf("//")
        var body = if (cm < 0) line else line.substring(0, cm)
        val tail = if (cm < 0) "" else line.substring(cm)
        val held = ArrayList<String>()
        body = bracketRe.replace(body) { held.add(it.value); "\u0000k${held.size - 1}k\u0000" }   // array indices stay ints
        body = intLiteralRe.replace(body) { it.groupValues[1] + ".0" }
        body = Regex("\u0000k(\\d+)k\u0000").replace(body) { held[it.groupValues[1].toInt()] }
        body + tail
    }

    /** @param stage "vert" or "frag" */
    fun translate(stage: String, src: String, combos: Map<String, Int>, warn: ((String) -> Unit)? = null): String {
        var t = fixLiterals(norm(src))                       // only the shader's own code (headers are ES-safe)
        val hasCommon = Regex("#include\\s+\"common.h\"").containsMatchIn(t)
        val late = StringBuilder()
        t = includeRe.replace(t) {
            val name = it.groupValues[1]
            val body = headers[name]
            if (body == null) { warn?.invoke("unknown shader header \"$name\" (not supported)"); "" }
            else if (name in lateHeaders) { late.append(body); "" }
            else "#ifndef YK_H_${name.replace(Regex("\\W"), "_")}\n#define YK_H_${name.replace(Regex("\\W"), "_")}\n$body\n#endif\n"
        }
        if (late.isNotEmpty()) {
            val m = mainRe.find(t)
            t = if (m == null) t + "\n" + late else t.substring(0, m.range.first) + late + "\n" + t.substring(m.range.first)
        }
        if (combos["BLENDMODE"].let { it != null && it > 1 } && Regex("common_(blending|composite)\\.h").containsMatchIn(src))
            warn?.invoke("blend mode ${combos["BLENDMODE"]} uses the standard Photoshop numbering (WE's own list is not public) – check the look")
        val defs = LinkedHashMap(combos)
        val selfDefined = defineRe.findAll(t).map { it.groupValues[1] }.toSet()   // constants the shader defines itself
        for (m in ifRe.findAll(t)) {
            for (id in Regex("[A-Za-z_]\\w*").findAll(m.groupValues[1])) {
                val s = id.value
                if (s != "defined" && !defs.containsKey(s) && !s.startsWith("GL_") && s !in selfDefined) defs[s] = 0
            }
        }
        val sb = StringBuilder()
        if (stage == "frag")
            sb.append("#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n")
        for ((k, v) in defs) sb.append("#define ").append(k).append(' ').append(v).append('\n')
        if (!hasCommon) sb.append(COMMON_H)                  // WE adds its base header to every shader
        return sb.append(t).toString()
    }
}
