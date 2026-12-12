package com.example.scanner

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * 60 FPS OpenGL ES 2.0 real-time 3D mesh painter rendered directly over the live ARCore camera feed.
 *
 * Draws scanned surfaces exactly like Polycam:
 * 1. Semi-transparent real-RGB surface triangles locked in 3D world space (depth-tested)
 * 2. Crisp glowing cyan wireframe mesh lines outlining every captured triangle in true perspective
 */
class ArLiveMeshRenderer {

    private var surfaceProgram = 0
    private var uMvpSurface = -1
    private var aPosSurface = -1
    private var aColSurface = -1

    private var wireProgram = 0
    private var uMvpWire = -1
    private var uColorWire = -1
    private var aPosWire = -1

    private var cachedVersion = -1
    private var vertexBuffer: FloatBuffer? = null
    private var vertexCapFloats = 0
    private var colorBuffer: FloatBuffer? = null
    private var colorCapFloats = 0

    // GLES 2.0 drawElements reliably supports unsigned short (<= 65535 vertices)
    private var triIndexBuffer: ShortBuffer? = null
    private var triCapShorts = 0
    private var triIndexCount = 0
    private var triScratch = ShortArray(0)

    private var edgeIndexBuffer: ShortBuffer? = null
    private var edgeCapShorts = 0
    private var edgeIndexCount = 0
    private var edgeScratch = ShortArray(0)

    fun createOnGlThread() {
        cachedVersion = -1
        val vsSurface = compileShader(GLES20.GL_VERTEX_SHADER, SURFACE_VS)
        val fsSurface = compileShader(GLES20.GL_FRAGMENT_SHADER, SURFACE_FS)
        surfaceProgram = linkProgram(vsSurface, fsSurface)
        GLES20.glDeleteShader(vsSurface)
        GLES20.glDeleteShader(fsSurface)
        uMvpSurface = GLES20.glGetUniformLocation(surfaceProgram, "u_Mvp")
        aPosSurface = GLES20.glGetAttribLocation(surfaceProgram, "a_Position")
        aColSurface = GLES20.glGetAttribLocation(surfaceProgram, "a_Color")

        val vsWire = compileShader(GLES20.GL_VERTEX_SHADER, WIRE_VS)
        val fsWire = compileShader(GLES20.GL_FRAGMENT_SHADER, WIRE_FS)
        wireProgram = linkProgram(vsWire, fsWire)
        GLES20.glDeleteShader(vsWire)
        GLES20.glDeleteShader(fsWire)
        uMvpWire = GLES20.glGetUniformLocation(wireProgram, "u_Mvp")
        uColorWire = GLES20.glGetUniformLocation(wireProgram, "u_Color")
        aPosWire = GLES20.glGetAttribLocation(wireProgram, "a_Position")
    }

    fun draw(vpMatrix: FloatArray, accumulator: LiveMeshAccumulator, showOverlay: Boolean) {
        if (!showOverlay || surfaceProgram == 0 || wireProgram == 0) return

        val curVer = accumulator.version
        if (curVer != cachedVersion) {
            uploadSnapshot(accumulator.snapshotForGl())
            cachedVersion = curVer
        }

        val vBuf = vertexBuffer ?: return
        val cBuf = colorBuffer ?: return
        if (triIndexCount == 0 && edgeIndexCount == 0) return

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        // Pass 1: Semi-transparent colored 3D mesh blanket painted on scanned walls/floor/objects
        if (triIndexCount > 0 && triIndexBuffer != null) {
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(1.0f, 1.0f)
            GLES20.glDepthMask(true)

            GLES20.glUseProgram(surfaceProgram)
            GLES20.glUniformMatrix4fv(uMvpSurface, 1, false, vpMatrix, 0)

            vBuf.position(0)
            cBuf.position(0)
            GLES20.glVertexAttribPointer(aPosSurface, 3, GLES20.GL_FLOAT, false, 0, vBuf)
            GLES20.glVertexAttribPointer(aColSurface, 4, GLES20.GL_FLOAT, false, 0, cBuf)
            GLES20.glEnableVertexAttribArray(aPosSurface)
            GLES20.glEnableVertexAttribArray(aColSurface)

            triIndexBuffer!!.position(0)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, triIndexCount, GLES20.GL_UNSIGNED_SHORT, triIndexBuffer)

            GLES20.glDisableVertexAttribArray(aPosSurface)
            GLES20.glDisableVertexAttribArray(aColSurface)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        }

        // Pass 2: Glowing Polycam-style cyan 3D wireframe overlay showing exact triangle structure
        if (edgeIndexCount > 0 && edgeIndexBuffer != null) {
            GLES20.glDepthMask(false)
            GLES20.glLineWidth(2.2f)

            GLES20.glUseProgram(wireProgram)
            GLES20.glUniformMatrix4fv(uMvpWire, 1, false, vpMatrix, 0)
            GLES20.glUniform4f(uColorWire, 0.16f, 0.92f, 1.0f, 0.72f)

            vBuf.position(0)
            GLES20.glVertexAttribPointer(aPosWire, 3, GLES20.GL_FLOAT, false, 0, vBuf)
            GLES20.glEnableVertexAttribArray(aPosWire)

            edgeIndexBuffer!!.position(0)
            GLES20.glDrawElements(GLES20.GL_LINES, edgeIndexCount, GLES20.GL_UNSIGNED_SHORT, edgeIndexBuffer)

            GLES20.glDisableVertexAttribArray(aPosWire)
            GLES20.glDepthMask(true)
        }

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun ensureFloatBuffer(current: FloatBuffer?, currentCap: Int, needed: Int): Pair<FloatBuffer, Int> {
        if (current != null && currentCap >= needed) return current to currentCap
        val newCap = maxOf(needed, (currentCap * 3) / 2, 4096)
        val buf = ByteBuffer.allocateDirect(newCap * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        return buf to newCap
    }

    private fun ensureShortBuffer(current: ShortBuffer?, currentCap: Int, needed: Int): Pair<ShortBuffer, Int> {
        if (current != null && currentCap >= needed) return current to currentCap
        val newCap = maxOf(needed, (currentCap * 3) / 2, 8192)
        val buf = ByteBuffer.allocateDirect(newCap * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        return buf to newCap
    }

    private fun uploadSnapshot(snap: LiveMeshGlSnapshot) {
        if (snap.vertexCount == 0) {
            triIndexCount = 0
            edgeIndexCount = 0
            return
        }

        val safeVerts = snap.vertexCount.coerceAtMost(65_000)
        val neededVertFloats = safeVerts * 3
        val neededColFloats = safeVerts * 4

        val (vBuf, vCap) = ensureFloatBuffer(vertexBuffer, vertexCapFloats, neededVertFloats)
        vertexBuffer = vBuf
        vertexCapFloats = vCap
        vBuf.position(0)
        vBuf.put(snap.vertices, 0, neededVertFloats)
        vBuf.position(0)

        val (cBuf, cCap) = ensureFloatBuffer(colorBuffer, colorCapFloats, neededColFloats)
        colorBuffer = cBuf
        colorCapFloats = cCap
        cBuf.position(0)
        cBuf.put(snap.colors, 0, neededColFloats)
        cBuf.position(0)

        // Filter indices safely under unsigned short limit (65000) using reusable scratch array
        val validTriCount = snap.triIndices.size
        if (triScratch.size < validTriCount) {
            triScratch = ShortArray(maxOf(validTriCount, triScratch.size * 2))
        }
        var tWrite = 0
        var t = 0
        while (t + 2 < validTriCount) {
            val a = snap.triIndices[t]
            val b = snap.triIndices[t + 1]
            val c = snap.triIndices[t + 2]
            if (a in 0 until safeVerts && b in 0 until safeVerts && c in 0 until safeVerts) {
                triScratch[tWrite++] = a.toShort()
                triScratch[tWrite++] = b.toShort()
                triScratch[tWrite++] = c.toShort()
            }
            t += 3
        }
        triIndexCount = tWrite
        if (tWrite > 0) {
            val (tBuf, tCap) = ensureShortBuffer(triIndexBuffer, triCapShorts, tWrite)
            triIndexBuffer = tBuf
            triCapShorts = tCap
            tBuf.position(0)
            tBuf.put(triScratch, 0, tWrite)
            tBuf.position(0)
        }

        val validEdgeCount = snap.edgeIndices.size
        if (edgeScratch.size < validEdgeCount) {
            edgeScratch = ShortArray(maxOf(validEdgeCount, edgeScratch.size * 2))
        }
        var eWrite = 0
        var e = 0
        while (e + 1 < validEdgeCount) {
            val a = snap.edgeIndices[e]
            val b = snap.edgeIndices[e + 1]
            if (a in 0 until safeVerts && b in 0 until safeVerts) {
                edgeScratch[eWrite++] = a.toShort()
                edgeScratch[eWrite++] = b.toShort()
            }
            e += 2
        }
        edgeIndexCount = eWrite
        if (eWrite > 0) {
            val (eBuf, eCap) = ensureShortBuffer(edgeIndexBuffer, edgeCapShorts, eWrite)
            edgeIndexBuffer = eBuf
            edgeCapShorts = eCap
            eBuf.position(0)
            eBuf.put(edgeScratch, 0, eWrite)
            eBuf.position(0)
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        return shader
    }

    private fun linkProgram(vs: Int, fs: Int): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        return p
    }

    companion object {
        private const val SURFACE_VS = """
            uniform mat4 u_Mvp;
            attribute vec3 a_Position;
            attribute vec4 a_Color;
            varying vec4 v_Color;
            void main() {
                gl_Position = u_Mvp * vec4(a_Position, 1.0);
                v_Color = a_Color;
            }
        """

        private const val SURFACE_FS = """
            precision mediump float;
            varying vec4 v_Color;
            void main() {
                gl_FragColor = v_Color;
            }
        """

        private const val WIRE_VS = """
            uniform mat4 u_Mvp;
            attribute vec3 a_Position;
            void main() {
                gl_Position = u_Mvp * vec4(a_Position, 1.0);
            }
        """

        private const val WIRE_FS = """
            precision mediump float;
            uniform vec4 u_Color;
            void main() {
                gl_FragColor = u_Color;
            }
        """
    }
}
