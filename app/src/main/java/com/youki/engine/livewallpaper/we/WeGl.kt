package com.youki.engine.livewallpaper.we

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import com.youki.engine.livewallpaper.gl.GLProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Tiny textured-quad drawer shared by the SCENE and WEB content. GL thread only. */
class WeQuad {
    private object Src {
        const val VS = """
            attribute vec2 aPos;
            attribute vec2 aUV;
            varying vec2 vUV;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); vUV = aUV; }
        """
        const val FS = """
            precision mediump float;
            varying vec2 vUV;
            uniform sampler2D uTex;
            uniform vec3 uColor;
            uniform float uAlpha;
            void main() {
                vec4 c = texture2D(uTex, vUV);
                c.rgb *= uColor;
                gl_FragColor = vec4(c.rgb * c.a, c.a) * uAlpha;   // straight → premultiplied for blending
            }
        """
    }

    private var program = 0
    private var aPos = 0
    private var aUV = 0
    private var uTex = 0
    private var uColor = 0
    private var uAlpha = 0
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun reset() { program = 0 }                 // context lost: the old program id is dead

    fun release() { if (program != 0) { GLES20.glDeleteProgram(program); program = 0 } }

    private fun ensure(): Boolean {
        if (program != 0) return true
        return try {
            program = GLProgram.build(Src.VS, Src.FS)
            aPos = GLES20.glGetAttribLocation(program, "aPos")
            aUV = GLES20.glGetAttribLocation(program, "aUV")
            uTex = GLES20.glGetUniformLocation(program, "uTex")
            uColor = GLES20.glGetUniformLocation(program, "uColor")
            uAlpha = GLES20.glGetUniformLocation(program, "uAlpha")
            true
        } catch (_: Throwable) { program = 0; false }
    }

    /**
     * Draws one quad. [xy] = 4 corners in NDC, order: bottom-left, bottom-right, top-left, top-right.
     * The picture's top edge is v=0 (bitmaps are top-down).
     */
    fun draw(tex: Int, xy: FloatArray, r: Float, g: Float, b: Float, alpha: Float, additive: Boolean) {
        if (!ensure()) return
        buf.clear()
        buf.put(xy[0]).put(xy[1]).put(0f).put(1f)
        buf.put(xy[2]).put(xy[3]).put(1f).put(1f)
        buf.put(xy[4]).put(xy[5]).put(0f).put(0f)
        buf.put(xy[6]).put(xy[7]).put(1f).put(0f)

        GLES20.glEnable(GLES20.GL_BLEND)
        if (additive) GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        else GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform3f(uColor, r, g, b)
        GLES20.glUniform1f(uAlpha, alpha)

        buf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUV)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    /**
     * Draws an indexed triangle mesh with the same shader. [verts] = x, y (NDC), u, v per vertex
     * (stride 16 bytes); [idx] = unsigned 16-bit indices.
     */
    fun drawMesh(
        tex: Int, verts: FloatBuffer, idx: java.nio.ShortBuffer, indexCount: Int,
        r: Float, g: Float, b: Float, alpha: Float, additive: Boolean
    ) {
        if (!ensure()) return
        GLES20.glEnable(GLES20.GL_BLEND)
        if (additive) GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        else GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform3f(uColor, r, g, b)
        GLES20.glUniform1f(uAlpha, alpha)
        verts.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, verts)
        verts.position(2)
        GLES20.glEnableVertexAttribArray(aUV)
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, 16, verts)
        idx.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, idx)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUV)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    companion object Tex {
        /** Creates a texture from a bitmap (clamped, linear). */
        fun upload(bmp: Bitmap): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            return ids[0]
        }

        fun delete(id: Int) { if (id != 0) GLES20.glDeleteTextures(1, intArrayOf(id), 0) }
    }
}

/** The framebuffer the current content must draw to: 0 = the screen, otherwise the composer's off-screen picture. */
object WeTarget {
    @JvmField var fbo: Int = 0
}
