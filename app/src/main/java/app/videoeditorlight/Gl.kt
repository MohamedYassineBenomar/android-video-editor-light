package app.videoeditorlight

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20.*
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Hands pictures from the decoder to the encoder on the graphics chip. Stays on one thread. */
class Gl(window: Surface) : AutoCloseable {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val surface: android.opengl.EGLSurface
    private val program: Int
    private val place: Int
    private val matrixAt: Int
    private val pieceAt: Int
    /** GL only remembers where these lie. Kept here, or the memory clean-up takes them away in the middle of a film and the picture freezes. */
    private val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    val picture: Int

    init {
        EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val wish = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, 0x3142 /* recordable */, 1, EGL14.EGL_NONE)
        check(EGL14.eglChooseConfig(display, wish, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { "no EGL config" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surface = EGL14.eglCreateWindowSurface(display, configs[0], window, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "no GL: ${EGL14.eglGetError()}" }
        picture = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(OES, picture)
        glTexParameteri(OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)

        program = glCreateProgram()
        for ((kind, text) in listOf(
            GL_VERTEX_SHADER to "attribute vec2 place; uniform mat4 film; uniform vec4 piece; varying vec2 at; void main() { gl_Position = vec4(place, 0., 1.); at = (film * vec4(piece.xy + (place * .5 + .5) * piece.zw, 0., 1.)).xy; }",
            GL_FRAGMENT_SHADER to "#extension GL_OES_EGL_image_external : require\nprecision highp float; varying vec2 at; uniform samplerExternalOES picture; void main() { gl_FragColor = vec4(texture2D(picture, at).rgb, 1.); }"))
            glAttachShader(program, glCreateShader(kind).also { glShaderSource(it, text); glCompileShader(it) })
        glLinkProgram(program)
        val linked = IntArray(1); glGetProgramiv(program, GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "shader: " + glGetProgramInfoLog(program) }
        glUseProgram(program)
        matrixAt = glGetUniformLocation(program, "film")
        pieceAt = glGetUniformLocation(program, "piece")
        place = glGetAttribLocation(program, "place")
        glEnableVertexAttribArray(place)
    }

    /** Draws [piece] of the current picture over the whole new one and hands it to the encoder. */
    fun draw(matrix: FloatArray, piece: Frame, w: Int, h: Int, micros: Long) {
        glViewport(0, 0, w, h)
        glUniformMatrix4fv(matrixAt, 1, false, matrix, 0)
        glUniform4f(pieceAt, piece.l, 1 - piece.b, piece.w, piece.h)   // GL counts from the bottom
        glVertexAttribPointer(place, 2, GL_FLOAT, false, 0, corners)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glGetError().let { check(it == GL_NO_ERROR) { "GL error $it" } }
        EGLExt.eglPresentationTimeANDROID(display, surface, micros * 1000)
        check(EGL14.eglSwapBuffers(display, surface)) { "the encoder took no picture: ${EGL14.eglGetError()}" }
    }

    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, context); EGL14.eglReleaseThread()
    }

    private companion object { const val OES = GLES11Ext.GL_TEXTURE_EXTERNAL_OES }
}
