package com.multistream.cam.gl

import android.graphics.RectF
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws the camera's external OES texture into the current EGL surface.
 * The caller chooses which part of the (upright) camera frame to show via [crop],
 * expressed in normalized coordinates with the origin at the top-left.
 */
class FrameRenderer {
    private val program: Int
    private val aPos: Int
    private val aTex: Int
    private val uStMatrix: Int
    private val uTexMatrix: Int
    val textureId: Int

    private val quad: FloatBuffer = floatBuffer(
        // x, y, u, v
        -1f, -1f, 0f, 0f,
        1f, -1f, 1f, 0f,
        -1f, 1f, 0f, 1f,
        1f, 1f, 1f, 1f,
    )

    private val texMatrix = FloatArray(16)
    private val tmp = FloatArray(16)
    private val tmp2 = FloatArray(16)

    init {
        program = createProgram(VERTEX, FRAGMENT)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uStMatrix = GLES20.glGetUniformLocation(program, "uStMatrix")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")

        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        textureId = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    /**
     * @param stMatrix transform from SurfaceTexture.getTransformMatrix
     * @param rotation degrees (0/90/180/270) needed to make the sensor image upright
     * @param crop normalized rect (top-left origin) of the upright frame to draw
     * @param flipY draw upside-down (used for glReadPixels, whose rows start at the bottom)
     */
    fun draw(stMatrix: FloatArray, rotation: Int, crop: RectF, flipY: Boolean, viewW: Int, viewH: Int) {
        // C: output uv -> upright image uv (GL origin bottom-left)
        Matrix.setIdentityM(texMatrix, 0)
        Matrix.setIdentityM(tmp, 0)
        // R: rotate around center
        Matrix.translateM(tmp, 0, 0.5f, 0.5f, 0f)
        Matrix.rotateM(tmp, 0, rotation.toFloat(), 0f, 0f, 1f)
        Matrix.translateM(tmp, 0, -0.5f, -0.5f, 0f)

        Matrix.setIdentityM(tmp2, 0)
        val y0 = 1f - crop.bottom
        Matrix.translateM(tmp2, 0, crop.left, y0, 0f)
        Matrix.scaleM(tmp2, 0, crop.width(), crop.height(), 1f)
        if (flipY) {
            Matrix.translateM(tmp2, 0, 0f, 1f, 0f)
            Matrix.scaleM(tmp2, 0, 1f, -1f, 1f)
        }
        Matrix.multiplyMM(texMatrix, 0, tmp, 0, tmp2, 0)

        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniformMatrix4fv(uStMatrix, 1, false, stMatrix, 0)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)

        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
    }

    fun release() {
        GLES20.glDeleteProgram(program)
        GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
    }

    companion object {
        private const val VERTEX = """
            uniform mat4 uStMatrix;
            uniform mat4 uTexMatrix;
            attribute vec4 aPos;
            attribute vec4 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uStMatrix * uTexMatrix * aTex).xy;
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """

        private fun floatBuffer(vararg v: Float): FloatBuffer =
            ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(v); position(0)
            }

        private fun loadShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(s)
                GLES20.glDeleteShader(s)
                throw IllegalStateException("shader compile failed: $log")
            }
            return s
        }

        private fun createProgram(vs: String, fs: String): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, loadShader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, loadShader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "program link failed: " + GLES20.glGetProgramInfoLog(p) }
            return p
        }
    }
}
