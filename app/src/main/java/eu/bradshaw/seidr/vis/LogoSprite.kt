package eu.bradshaw.seidr.vis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.GLES30
import android.opengl.GLUtils
import androidx.core.content.ContextCompat
import eu.bradshaw.seidr.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The app's ð over the preset, in the spirit of MilkDrop's sprites: it
 * drifts and swells on the bass, always upright. It's made of the preset's own light:
 * where it sits, the picture beneath is brightened and warmed towards the
 * icon's gold, so it takes the preset's colours and textures (and all but
 * vanishes where the preset is dark), and a gold glow flares in on the beats.
 * (MilkDrop could also burn a sprite into the next frame's feedback; projectM
 * has no way in for that without changing it.)
 *
 * [draw]'s luke255 swaps it for luke255's logo, whoever made this: three overlapping
 * circles of red, green and blue light, each following its own part of the
 * music ([LogoMotion]), still in the middle, in their own colours, so drawn over the preset (which
 * shows through a little, and tints them a little).
 *
 * GL thread only. [create] in each new context, then [draw] straight after
 * projectM's frame, into the same framebuffer.
 */
class LogoSprite(private val context: Context) {
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var texture = 0
    private var uRect = 0
    private var uColour = 0
    private var uOpacity = 0

    private var circlesProgram = 0
    private var uCirclesRect = 0
    private var uCircles = 0
    private var uShade = 0
    private var uPixel = 0
    private var uCirclesOpacity = 0
    private val motion = LogoMotion()

    /** How shown it is, 0..1, easing towards the page's wish. */
    private var shown = 0f
    /** Between the two logos, 0..1: 1 is luke255's. */
    private var swapped = 0f
    private var lastNs = 0L
    private var t = 0.0

    // Bass: a low-passed signal's energy against its own slow average.
    private var lp = 0f
    private var slow = 1e-4f
    private var beat = 0f

    fun create() {
        program = link(VERTEX, FRAGMENT)
        uRect = GLES30.glGetUniformLocation(program, "rect")
        uColour = GLES30.glGetUniformLocation(program, "colour")
        uOpacity = GLES30.glGetUniformLocation(program, "opacity")
        circlesProgram = link(VERTEX, CIRCLES)
        uCirclesRect = GLES30.glGetUniformLocation(circlesProgram, "rect")
        uCircles = GLES30.glGetUniformLocation(circlesProgram, "circles")
        uShade = GLES30.glGetUniformLocation(circlesProgram, "shade")
        uPixel = GLES30.glGetUniformLocation(circlesProgram, "pixel")
        uCirclesOpacity = GLES30.glGetUniformLocation(circlesProgram, "opacity")

        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0); vao = ids[0]
        GLES30.glGenBuffers(1, ids, 0); vbo = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buf = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(quad).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        texture = upload(glyph())
    }

    private fun upload(bitmap: Bitmap): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        bitmap.recycle()
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    /**
     * Draws it, if it's [wanted] or still fading out, over a [width] x [height]
     * frame. [pcm] is this frame's audio ([frames] stereo frames at [rate] Hz).
     */
    fun draw(wanted: Boolean, luke255: Boolean, now: Long, width: Int, height: Int, pcm: FloatArray, frames: Int, rate: Int) {
        val dt = if (lastNs == 0L) 0f else ((now - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = now
        shown = if (wanted) (shown + dt / FADE_S).coerceAtMost(1f) else (shown - dt / FADE_S).coerceAtLeast(0f)
        // Faded across if it changes on screen, else simply the other one.
        swapped = when {
            shown <= 0f -> if (luke255) 1f else 0f
            luke255 -> (swapped + dt / FADE_S).coerceAtMost(1f)
            else -> (swapped - dt / FADE_S).coerceAtLeast(0f)
        }
        listen(pcm, frames, rate, dt)
        motion.step(pcm, frames, rate, dt)
        if (shown <= 0f || program == 0 || width <= 0 || height <= 0) return
        t += dt

        // Drifting about the middle, and swelling on the bass.
        val size = SIZE * (1f + 0.18f * beat) * (0.85f + 0.15f * shown)
        val aspect = height.toFloat() / width
        val x = 0.05f * sin(t * 0.31).toFloat()
        val y = 0.04f * sin(t * 0.47 + 1.0).toFloat()
        val glow = GLOW + BEAT_GLOW * beat

        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(vao)
        if (swapped < 1f) {
            GLES30.glUseProgram(program)
            GLES30.glUniform4f(uRect, x, y, size * aspect, size)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            drawGlyph(shown * (1f - swapped), glow)
        }
        if (swapped > 0f) drawCircles(shown * swapped, aspect, height)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glUseProgram(0)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawGlyph(opacity: Float, glow: Float) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1f(uOpacity, opacity)
        // The preset's light, lifted: what's there times (1 + gold).
        GLES30.glBlendFunc(GLES30.GL_DST_COLOR, GLES30.GL_ONE)
        GLES30.glUniform3f(uColour, GOLD_R * LIFT, GOLD_G * LIFT, GOLD_B * LIFT)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        // And a little gold of its own, more on the beat.
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        GLES30.glUniform3f(uColour, GOLD_R * glow, GOLD_G * glow, GOLD_B * glow)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawCircles(opacity: Float, aspect: Float, height: Int) {
        // The logo is SIZE for its 415 units; the quad reaches as far as the circles can fly.
        val unit = SIZE * (0.85f + 0.15f * shown) / 415f
        val half = unit * LogoMotion.REACH
        GLES30.glUseProgram(circlesProgram)
        GLES30.glUniform4f(uCirclesRect, 0f, 0f, half * aspect, half)
        GLES30.glUniform4fv(uCircles, 3, motion.circles, 0)
        GLES30.glUniform1f(uShade, motion.shade)
        GLES30.glUniform1f(uPixel, 2f / (height * unit))
        GLES30.glUniform1f(uCirclesOpacity, opacity)
        // Over the preset, not lifted from it, or its colours would be the preset's.
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Follows the bass: [beat] jumps on a kick and decays over a few tenths of a second. */
    private fun listen(pcm: FloatArray, frames: Int, rate: Int, dt: Float) {
        if (frames > 0) {
            val lowPass = LogoMotion.pole(BASS_HZ, rate)
            var sum = 0f
            for (i in 0 until frames) {
                val mono = (pcm[2 * i] + pcm[2 * i + 1]) * 0.5f
                lp += (mono - lp) * lowPass
                sum += lp * lp
            }
            val energy = sqrt(sum / frames)
            slow += (energy - slow) * (dt / 2f).coerceIn(0f, 1f)
            val level = ((energy / slow.coerceAtLeast(1e-4f)) - 1.1f).coerceIn(0f, 1.5f) / 1.5f
            if (level > beat) beat = level
        }
        beat = (beat - dt * 2.5f).coerceAtLeast(0f)
    }

    fun release() {
        if (program != 0) GLES30.glDeleteProgram(program)
        if (circlesProgram != 0) GLES30.glDeleteProgram(circlesProgram)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        program = 0; circlesProgram = 0; vao = 0; vbo = 0; texture = 0
    }

    /** The launcher's ð, cropped to the glyph (it sits within 30..78 of the icon's 108). */
    private fun glyph(): Bitmap {
        val px = 512
        val k = px / 48f
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground)!!
        val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        drawable.setBounds((-30 * k).toInt(), (-30 * k).toInt(), (78 * k).toInt(), (78 * k).toInt())
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    private fun link(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "logo shader: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
        val v = shader(GLES30.GL_VERTEX_SHADER, vs)
        val f = shader(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glBindAttribLocation(p, 0, "pos")
        GLES30.glLinkProgram(p)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        return p
    }

    private companion object {
        /** Half its height, as a share of the frame's. */
        const val SIZE = 0.24f
        /** How much it brightens the preset beneath (1: doubles it). */
        const val LIFT = 1.1f
        /** Its own gold, always and on top on a beat. */
        const val GLOW = 0.1f
        const val BEAT_GLOW = 0.35f
        const val FADE_S = 0.6f
        /** One-pole low-pass for the bass. */
        const val BASS_HZ = 154f
        // The icon's gold, #FFC93C.
        const val GOLD_R = 1f
        const val GOLD_G = 0.788f
        const val GOLD_B = 0.235f

        const val VERTEX = """#version 300 es
layout(location = 0) in vec2 pos;
uniform vec4 rect; // centre x, y; half width, height (clip space)
out vec2 uv;
void main() {
    uv = vec2(pos.x, -pos.y) * 0.5 + 0.5;
    gl_Position = vec4(pos * rect.zw + rect.xy, 0.0, 1.0);
}"""

        const val FRAGMENT = """#version 300 es
precision mediump float;
in vec2 uv;
uniform sampler2D logo;
uniform vec3 colour;
uniform float opacity;
out vec4 frag;
void main() {
    float a = texture(logo, uv).a;
    frag = vec4(colour * a, 0.0) * opacity;
}"""

        /**
         * luke255's logo, from its own measures: circles of light, which add up where they overlap, shaded
         * towards the edges by one gradient over all three, then their outlines.
         */
        const val CIRCLES = """#version 300 es
precision highp float;
in vec2 uv;
uniform vec4 circles[3]; // red, green, blue: x, y, radius, light
uniform float shade;     // how much of the gradient
uniform float pixel;     // one pixel, in the logo's units
uniform float opacity;
out vec4 frag;
const float COVER = 0.85; // how much of the preset it hides
void main() {
    vec2 p = (uv * 2.0 - 1.0) * ${LogoMotion.REACH};
    vec3 light = vec3(0.0);
    float sum = 0.0;
    float count = 0.0;
    float shape = 0.0;
    float line = 0.0;
    for (int i = 0; i < 3; i++) {
        float d = distance(p, circles[i].xy) - circles[i].z;
        float inside = clamp(0.5 - d / pixel, 0.0, 1.0);
        light[i] = inside;
        sum += inside * circles[i].w;
        count += inside;
        shape = max(shape, inside);
        line = max(line, clamp(0.5 - (abs(d) - 5.0) / pixel, 0.0, 1.0));
    }
    // Overlaps keep their true colour (white stays white) at the average of their circles' brightness.
    light *= sum / max(count, 0.001);
    // From clear, through a little white, to dark.
    float t = min(length(p / vec2(381.7, 361.6)), 1.0);
    float a = 0.404 * t * shade;
    light = light * (1.0 - a) + (1.0 - t) * a * shape;
    frag = vec4(light * (1.0 - line), max(shape, line) * COVER) * opacity;
}"""
    }
}
