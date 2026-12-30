package com.illusion.app.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** Largest frame the "old video" enhancement is meant for - PAL DVD height, and wide enough for anamorphic/odd SD rips. */
const val OLD_VIDEO_MAX_WIDTH = 1280
const val OLD_VIDEO_MAX_HEIGHT = 720

/**
 * What [OldVideoEnhanceEffect] measured, for the player's diagnostic overlay. Written on Media3's
 * GL thread, read on the main thread - hence volatile fields rather than a data class.
 */
class OldVideoEnhanceStats {
    @Volatile var inputWidth = 0
    @Volatile var inputHeight = 0
    @Volatile var outputWidth = 0
    @Volatile var outputHeight = 0

    /** The program refused this frame size / HDR and only copies the frame - see [OldVideoEnhanceEffect]. */
    @Volatile var passthrough = false
    @Volatile var framesDrawn = 0L

    /** Running average over the timed frames only (one in [TIMING_INTERVAL_FRAMES]); 0 until the first one. */
    @Volatile var averageDrawMs = 0f
    @Volatile var timedFrames = 0
}

/**
 * Experimental "old video" enhancement: outputs the frame at twice its size through a single-pass
 * edge-preserving upscaler with sharpening built in, instead of leaving the whole enlargement to
 * the plain bilinear stretch the display path does.
 *
 * The shader is THIS APP'S OWN, not Qualcomm's Snapdragon GSR: Catmull-Rom bicubic over the 4x4
 * neighbourhood, an unsharp term against a cubic B-spline of the same 16 taps (scaled down in flat
 * areas, where it would only raise compression blocks, and on edges that are already hard), and a
 * clamp to the min/max of the nearest 2x2 texels so neither step can overshoot into a halo.
 *
 * Written in GLSL ES 1.00 on purpose, like [SharpenEffect]: that is the dialect already proven to
 * compile in Media3's effects context on the target phone; nothing here needs textureGather.
 *
 * All three providers are read on every drawn frame (same reason as [SharpenEffect]'s
 * amountProvider - the effect LIST of a live player must never change, see its KDoc):
 * [modeProvider] 0 = plain bilinear for the whole frame, 1 = enhanced, 2 = enhanced for drawn animation, 3 = plain sharpen at [sharpenAmountProvider] strength; [splitProvider] 0..1 is
 * where the enhanced part ends, counted from the left edge (1 = whole frame, 0.5 = the half-screen
 * comparison: left enhanced, right exactly the bilinear sample); [sharpnessProvider] 0..1.
 *
 * Guards itself as well as being attached selectively: the list stays on the player when the next
 * episode starts on the same instance, so for the few frames before PlayerViewModel notices a
 * frame that is HDR or larger than SD, the program copies it unchanged at its own size instead of
 * doubling a 4K frame.
 */
@UnstableApi
class OldVideoEnhanceEffect(
    private val stats: OldVideoEnhanceStats,
    private val modeProvider: () -> Int,
    private val splitProvider: () -> Float,
    private val sharpnessProvider: () -> Float,
    private val sharpenAmountProvider: () -> Float = { 0f }
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        OldVideoEnhanceShaderProgram(useHdr, stats, modeProvider, splitProvider, sharpnessProvider, sharpenAmountProvider)
}

/** One frame in this many is timed with glFinish() around it - see [OldVideoEnhanceShaderProgram.drawFrame]. */
private const val TIMING_INTERVAL_FRAMES = 30

@UnstableApi
private class OldVideoEnhanceShaderProgram(
    private val useHdr: Boolean,
    private val stats: OldVideoEnhanceStats,
    private val modeProvider: () -> Int,
    private val splitProvider: () -> Float,
    private val sharpnessProvider: () -> Float,
    private val sharpenAmountProvider: () -> Float
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

    private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
        setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
        )
        val identity = GlUtil.create4x4IdentityMatrix()
        setFloatsUniform("uTransformationMatrix", identity)
        setFloatsUniform("uTexTransformationMatrix", identity)
    }

    private var inputWidth = 1
    private var inputHeight = 1
    private var outputWidth = 1
    private var passthrough = false
    private var frameCount = 0L

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        this.inputWidth = inputWidth.coerceAtLeast(1)
        this.inputHeight = inputHeight.coerceAtLeast(1)
        passthrough = useHdr || inputWidth > OLD_VIDEO_MAX_WIDTH || inputHeight > OLD_VIDEO_MAX_HEIGHT
        val scale = if (passthrough) 1 else 2
        outputWidth = this.inputWidth * scale
        stats.inputWidth = inputWidth
        stats.inputHeight = inputHeight
        stats.outputWidth = inputWidth * scale
        stats.outputHeight = inputHeight * scale
        stats.passthrough = passthrough
        return Size(inputWidth * scale, inputHeight * scale)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        // GL calls only queue work, so the time around them says nothing about the GPU. glFinish()
        // before and after makes it real, at the price of stalling this thread - hence one frame
        // in TIMING_INTERVAL_FRAMES, and never the very first ones (shader warm-up).
        val timed = frameCount % TIMING_INTERVAL_FRAMES == TIMING_INTERVAL_FRAMES - 1L
        frameCount++
        var startNs = 0L
        if (timed) {
            GLES20.glFinish()
            startNs = System.nanoTime()
        }

        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, /* texUnitIndex= */ 0)
        glProgram.setFloatsUniform("uInputSize", floatArrayOf(inputWidth.toFloat(), inputHeight.toFloat()))
        glProgram.setFloatUniform("uOutputTexelX", 1f / outputWidth)
        // Mode 3 (plain sharpen) is the one mode a frame too large or too bright for the upscaler
        // still gets: it is SharpenEffect's kernel and needs no doubling.
        val mode = modeProvider()
        glProgram.setFloatUniform("uMode", if (passthrough && mode != 3) 0f else mode.toFloat())
        glProgram.setFloatUniform("uSharpenAmount", sharpenAmountProvider().coerceIn(0f, 1f))
        glProgram.setFloatUniform("uSplit", splitProvider().coerceIn(0f, 1f))
        glProgram.setFloatUniform("uSharpness", sharpnessProvider().coerceIn(0f, 1f))
        glProgram.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()

        if (timed) {
            GLES20.glFinish()
            val ms = (System.nanoTime() - startNs) / 1_000_000f
            val count = stats.timedFrames
            stats.averageDrawMs = if (count == 0) ms else stats.averageDrawMs * 0.8f + ms * 0.2f
            stats.timedFrames = count + 1
        }
        stats.framesDrawn = frameCount
    }

    override fun release() {
        super.release()
        glProgram.delete()
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            uniform mat4 uTransformationMatrix;
            uniform mat4 uTexTransformationMatrix;
            varying vec2 vTexSamplingCoord;
            void main() {
              gl_Position = uTransformationMatrix * aFramePosition;
              vec4 texturePosition = vec4(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5, 0.0, 1.0);
              vTexSamplingCoord = (uTexTransformationMatrix * texturePosition).xy;
            }
        """

        // No loops and no indexing by a variable: both are legal in ES 1.00 only in restricted
        // forms that drivers disagree about, so the 16 taps are written out.
        private const val FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D uTexSampler;
            uniform vec2 uInputSize;
            uniform float uOutputTexelX;
            uniform float uMode;
            uniform float uSplit;
            uniform float uSharpness;
            uniform float uSharpenAmount;
            varying vec2 vTexSamplingCoord;

            #define TAP(dx, dy) texture2D(uTexSampler, (base + vec2(dx, dy)) * texel).rgb

            vec4 catmullRomWeights(float f) {
              float f2 = f * f;
              float f3 = f2 * f;
              return vec4(-0.5 * f3 + f2 - 0.5 * f,
                          1.5 * f3 - 2.5 * f2 + 1.0,
                          -1.5 * f3 + 2.0 * f2 + 0.5 * f,
                          0.5 * f3 - 0.5 * f2);
            }

            vec4 bSplineWeights(float f) {
              float f2 = f * f;
              float f3 = f2 * f;
              float g = 1.0 - f;
              return vec4(g * g * g,
                          3.0 * f3 - 6.0 * f2 + 4.0,
                          -3.0 * f3 + 3.0 * f2 + 3.0 * f + 1.0,
                          f3) / 6.0;
            }

            void main() {
              // The input texture is sampled GL_LINEAR, so this is the plain bilinear stretch.
              vec3 plain = texture2D(uTexSampler, vTexSamplingCoord).rgb;
              // Mode 3: the sharpen button's own picture - SharpenEffect's unsharp mask, one source
              // texel each way, with no upscaler logic. Lives here so that going between "sharpen"
              // and the upscaler modes is a uniform, not another effect list (which needs a reload).
              if (uMode > 2.5) {
                vec2 st = 1.0 / uInputSize;
                vec3 around = texture2D(uTexSampler, vTexSamplingCoord - vec2(st.x, 0.0)).rgb
                            + texture2D(uTexSampler, vTexSamplingCoord + vec2(st.x, 0.0)).rgb
                            + texture2D(uTexSampler, vTexSamplingCoord - vec2(0.0, st.y)).rgb
                            + texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0, st.y)).rgb;
                gl_FragColor = vec4(clamp(plain + uSharpenAmount * (4.0 * plain - around), 0.0, 1.0), 1.0);
                return;
              }
              if (uMode < 0.5 || vTexSamplingCoord.x >= uSplit) {
                gl_FragColor = vec4(plain, 1.0);
                return;
              }
              if (uSplit < 1.0 && uSplit - vTexSamplingCoord.x < 1.5 * uOutputTexelX) {
                gl_FragColor = vec4(1.0);
                return;
              }

              vec2 texel = 1.0 / uInputSize;
              vec2 pos = vTexSamplingCoord * uInputSize - 0.5;
              vec2 base = floor(pos);
              vec2 f = pos - base;

              // Texel centres of the 4x4 block around the sample; t11/t21/t12/t22 are the nearest four.
              vec3 t00 = TAP(-0.5, -0.5); vec3 t10 = TAP(0.5, -0.5); vec3 t20 = TAP(1.5, -0.5); vec3 t30 = TAP(2.5, -0.5);
              vec3 t01 = TAP(-0.5, 0.5);  vec3 t11 = TAP(0.5, 0.5);  vec3 t21 = TAP(1.5, 0.5);  vec3 t31 = TAP(2.5, 0.5);
              vec3 t02 = TAP(-0.5, 1.5);  vec3 t12 = TAP(0.5, 1.5);  vec3 t22 = TAP(1.5, 1.5);  vec3 t32 = TAP(2.5, 1.5);
              vec3 t03 = TAP(-0.5, 2.5);  vec3 t13 = TAP(0.5, 2.5);  vec3 t23 = TAP(1.5, 2.5);  vec3 t33 = TAP(2.5, 2.5);

              vec4 cx = catmullRomWeights(f.x);
              vec4 cy = catmullRomWeights(f.y);
              vec3 sharp =
                  (t00 * cx.x + t10 * cx.y + t20 * cx.z + t30 * cx.w) * cy.x +
                  (t01 * cx.x + t11 * cx.y + t21 * cx.z + t31 * cx.w) * cy.y +
                  (t02 * cx.x + t12 * cx.y + t22 * cx.z + t32 * cx.w) * cy.z +
                  (t03 * cx.x + t13 * cx.y + t23 * cx.z + t33 * cx.w) * cy.w;

              vec4 bx = bSplineWeights(f.x);
              vec4 by = bSplineWeights(f.y);
              vec3 soft =
                  (t00 * bx.x + t10 * bx.y + t20 * bx.z + t30 * bx.w) * by.x +
                  (t01 * bx.x + t11 * bx.y + t21 * bx.z + t31 * bx.w) * by.y +
                  (t02 * bx.x + t12 * bx.y + t22 * bx.z + t32 * bx.w) * by.z +
                  (t03 * bx.x + t13 * bx.y + t23 * bx.z + t33 * bx.w) * by.w;

              vec3 lo = min(min(t11, t21), min(t12, t22));
              vec3 hi = max(max(t11, t21), max(t12, t22));

              // Edge direction from a structure tensor over the four nearest texels. The first
              // version only sharpened and clamped to those four texels: on a diagonal contour
              // that snaps every output pixel to one side or the other, i.e. it draws the source
              // pixel grid as a staircase that the plain stretch at least blurred away (the
              // owner's first reaction on a 480-line series). Averaging ALONG the contour is what
              // straightens it; across the contour nothing is blurred.
              const vec3 LUMA = vec3(0.299, 0.587, 0.114);
              float l01 = dot(t01, LUMA); float l02 = dot(t02, LUMA);
              float l10 = dot(t10, LUMA); float l20 = dot(t20, LUMA);
              float l11 = dot(t11, LUMA); float l21 = dot(t21, LUMA);
              float l12 = dot(t12, LUMA); float l22 = dot(t22, LUMA);
              float l31 = dot(t31, LUMA); float l32 = dot(t32, LUMA);
              float l13 = dot(t13, LUMA); float l23 = dot(t23, LUMA);
              vec2 g11 = vec2(l21 - l01, l12 - l10);
              vec2 g21 = vec2(l31 - l11, l22 - l20);
              vec2 g12 = vec2(l22 - l02, l13 - l11);
              vec2 g22 = vec2(l32 - l12, l23 - l21);
              float jxx = g11.x * g11.x + g21.x * g21.x + g12.x * g12.x + g22.x * g22.x;
              float jyy = g11.y * g11.y + g21.y * g21.y + g12.y * g12.y + g22.y * g22.y;
              float jxy = g11.x * g11.y + g21.x * g21.y + g12.x * g12.y + g22.x * g22.y;
              float spread = sqrt((jxx - jyy) * (jxx - jyy) + 4.0 * jxy * jxy);
              float energy = jxx + jyy;
              // 1 = one clear direction (a contour), 0 = none (texture, noise, flat).
              float coherence = spread / (energy + 1e-5);
              float lambda = 0.5 * (energy + spread);
              vec2 normal = abs(jxy) > 1e-6 ? vec2(lambda - jyy, jxy) : (jxx >= jyy ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
              normal = normalize(normal);
              vec2 tangent = vec2(-normal.y, normal.x) * texel;
              vec3 along = (texture2D(uTexSampler, vTexSamplingCoord + tangent * 0.6).rgb +
                            texture2D(uTexSampler, vTexSamplingCoord - tangent * 0.6).rgb +
                            texture2D(uTexSampler, vTexSamplingCoord + tangent * 1.6).rgb * 0.5 +
                            texture2D(uTexSampler, vTexSamplingCoord - tangent * 1.6).rgb * 0.5) / 3.0;
              float edge = coherence * coherence * smoothstep(0.004, 0.03, energy);
              vec3 result = mix(sharp, along, 0.85 * edge);

              // Sharpening goes only where there is no clear contour (it is what turned contours
              // into steps) and not on flat areas (there it only raises block edges and noise).
              float contrast = dot(hi - lo, LUMA);
              float adaptive = smoothstep(0.015, 0.06, contrast) * (1.0 - edge) * (1.0 - 0.8 * smoothstep(0.25, 0.6, contrast));
              result += (sharp - soft) * (1.2 * uSharpness * adaptive);

              // Cartoon mode (uMode 2). Drawn animation is flat fills and ink lines, and the general
              // path above has nothing to do on either (it deliberately leaves hard contours alone),
              // which is why a 720p cartoon looked the same with it on. Three things instead:
              // fills are cleaned of compression noise, the soft ramp a stretched contour becomes is
              // steepened back towards the two colours it separates, and ink is darkened below.
              if (uMode > 1.5) {
                // Only the truly flat: at the first thresholds (0.002..0.02, weight 0.7) faint
                // drawn texture - fur, cracks in glass, wall shading - counted as a fill and was
                // washed out, which the owner read as the whole mode being soapy.
                float flatness = 1.0 - smoothstep(0.0004, 0.004, energy);
                result = mix(result, soft, 0.3 * flatness);
                vec3 range = hi - lo;
                vec3 t = clamp((result - lo) / max(range, vec3(1e-4)), 0.0, 1.0);
                vec3 steep = lo + range * (t * t * (3.0 - 2.0 * t));
                result = mix(result, steep, 0.75 * smoothstep(0.06, 0.2, contrast));
              }

              // Anti-ringing: the nearest four source texels bound what the output may be, widened
              // a little so that the bound itself does not quantise a contour.
              vec3 margin = (hi - lo) * 0.15;
              lo -= margin;
              hi += margin;
              result = clamp(result, lo, hi);
              if (uMode > 1.5) {
                // Ink: a pixel darker than its surroundings (the cubic B-spline of the same taps).
                float ink = smoothstep(0.02, 0.12, dot(soft - result, LUMA));
                result *= 1.0 - 0.35 * ink;
              }
              // The sharpen slider on top, same kernel and strength as mode 3 - after the
              // anti-ringing clamp on purpose: that overshoot IS the crispness of plain sharpen,
              // and without it both upscaler modes looked softer than the mode below them.
              vec3 around = texture2D(uTexSampler, vTexSamplingCoord - vec2(texel.x, 0.0)).rgb
                          + texture2D(uTexSampler, vTexSamplingCoord + vec2(texel.x, 0.0)).rgb
                          + texture2D(uTexSampler, vTexSamplingCoord - vec2(0.0, texel.y)).rgb
                          + texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0, texel.y)).rgb;
              result = clamp(result + uSharpenAmount * (4.0 * plain - around), 0.0, 1.0);
              gl_FragColor = vec4(result, 1.0);
            }
        """
    }
}
