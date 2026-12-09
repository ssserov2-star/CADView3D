package com.cadview3d.app

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.sqrt

class StlSurfaceView(context: Context, mesh: MeshData) : GLSurfaceView(context) {
    private val modelRenderer = StlRenderer(mesh)
    private var oldX = 0f
    private var oldY = 0f
    private var oldDistance = 0f
    private var oldCenterX = 0f
    private var oldCenterY = 0f

    fun resetView() { modelRenderer.resetView(); requestRender() }
    fun setView(view: ModelView) { modelRenderer.setView(view); requestRender() }
    fun setComponentVisible(index: Int, visible: Boolean) { modelRenderer.setComponentVisible(index, visible); requestRender() }
    fun selectComponent(index: Int) { modelRenderer.selectComponent(index); requestRender() }

    init {
        setEGLContextClientVersion(2)
        setRenderer(modelRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                oldX = event.x
                oldY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                oldDistance = distance(event)
                oldCenterX = centerX(event)
                oldCenterY = centerY(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val current = distance(event)
                    val cx = centerX(event)
                    val cy = centerY(event)
                    if (oldDistance > 0f && current > 0f) modelRenderer.zoomBy(current / oldDistance)
                    modelRenderer.panBy(cx - oldCenterX, cy - oldCenterY, height.coerceAtLeast(1))
                    oldDistance = current
                    oldCenterX = cx
                    oldCenterY = cy
                } else {
                    modelRenderer.rotateBy((event.x - oldX) * 0.22f, (event.y - oldY) * 0.22f)
                    oldX = event.x
                    oldY = event.y
                }
                requestRender()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                oldDistance = 0f
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (remaining < event.pointerCount) {
                    oldX = event.getX(remaining)
                    oldY = event.getY(remaining)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                oldDistance = 0f
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun centerX(e: MotionEvent): Float = (e.getX(0) + e.getX(1)) / 2f
    private fun centerY(e: MotionEvent): Float = (e.getY(0) + e.getY(1)) / 2f

    private fun distance(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return sqrt(dx * dx + dy * dy)
    }
}

enum class ModelView { FRONT, TOP, SIDE, ISOMETRIC }

private class StlRenderer(private val mesh: MeshData) : GLSurfaceView.Renderer {
    private data class GpuComponent(
        val positions: FloatBuffer,
        val normals: FloatBuffer,
        val color: FloatArray,
        val vertexCount: Int
    )

    @Volatile private var angleX = -20f
    @Volatile private var angleY = 25f
    @Volatile private var zoom = 1f
    @Volatile private var panX = 0f
    @Volatile private var panY = 0f
    @Volatile private var componentVisibility = BooleanArray(mesh.components.size) { true }
    @Volatile private var selectedComponent = -1
    private var program = 0
    private val gpuComponents = mesh.components.map { part ->
        GpuComponent(
            positions = part.positions.toBuffer(),
            normals = part.normals.toBuffer(),
            color = part.color,
            vertexCount = part.positions.size / 3
        )
    }
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val mvp = FloatArray(16)

    fun setComponentVisible(index: Int, visible: Boolean) {
        if (index !in mesh.components.indices) return
        componentVisibility = componentVisibility.copyOf().also { it[index] = visible }
    }

    fun selectComponent(index: Int) {
        selectedComponent = if (index in mesh.components.indices) index else -1
    }

    fun rotateBy(dx: Float, dy: Float) {
        angleY = (angleY + dx) % 360f
        angleX = (angleX + dy).coerceIn(-89f, 89f)
    }

    fun zoomBy(factor: Float) { zoom = (zoom * factor).coerceIn(0.45f, 3.5f) }

    fun panBy(dx: Float, dy: Float, viewportHeight: Int) {
        val unitsPerPixel = 2.4f / viewportHeight.coerceAtLeast(1) / zoom
        panX = (panX + dx * unitsPerPixel).coerceIn(-4f, 4f)
        panY = (panY - dy * unitsPerPixel).coerceIn(-4f, 4f)
    }

    fun resetView() {
        angleX = -20f
        angleY = 25f
        zoom = 1f
        panX = 0f
        panY = 0f
    }

    fun setView(view: ModelView) {
        when (view) {
            ModelView.FRONT -> { angleX = 0f; angleY = 0f }
            ModelView.TOP -> { angleX = 90f; angleY = 0f }
            ModelView.SIDE -> { angleX = 0f; angleY = 90f }
            ModelView.ISOMETRIC -> { angleX = -35f; angleY = 45f }
        }
        panX = 0f
        panY = 0f
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.075f, 0.065f, 0.09f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        val ratio = width.toFloat() / height.coerceAtLeast(1)
        Matrix.frustumM(projection, 0, -ratio, ratio, -1f, 1f, 2f, 20f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if (program == 0) return
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, panX, panY, 0f)
        Matrix.rotateM(model, 0, angleX, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, angleY, 0f, 1f, 0f)
        Matrix.setLookAtM(view, 0, 0f, 0f, 4.5f / zoom, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPosition")
        val norm = GLES20.glGetAttribLocation(program, "aNormal")
        val colorLocation = GLES20.glGetUniformLocation(program, "uColor")
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uModel"), 1, false, model, 0)
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glEnableVertexAttribArray(norm)
        for ((index, part) in gpuComponents.withIndex()) {
            if (!componentVisibility[index]) continue
            part.positions.position(0)
            part.normals.position(0)
            GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, part.positions)
            GLES20.glVertexAttribPointer(norm, 3, GLES20.GL_FLOAT, false, 0, part.normals)
            val isSelected = selectedComponent == index
            val color = if (isSelected) floatArrayOf(
                (part.color[0] + 0.35f).coerceAtMost(1f),
                (part.color[1] + 0.35f).coerceAtMost(1f),
                (part.color[2] + 0.35f).coerceAtMost(1f)
            ) else part.color
            GLES20.glUniform3fv(colorLocation, 1, color, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, part.vertexCount)
        }
        GLES20.glDisableVertexAttribArray(pos)
        GLES20.glDisableVertexAttribArray(norm)
    }

    private fun FloatArray.toBuffer(): FloatBuffer =
        ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(this@toBuffer)
            position(0)
        }

    private fun createProgram(vertex: String, fragment: String): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
        }
    }

    private fun compile(type: Int, source: String): Int =
        GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, source)
            GLES20.glCompileShader(it)
        }

    companion object {
        private const val VERTEX_SHADER = """
            uniform mat4 uMvp;
            uniform mat4 uModel;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            varying float vLight;
            void main() {
                vec3 n = normalize(mat3(uModel) * aNormal);
                vec3 light = normalize(vec3(-0.4, 0.7, 1.0));
                vLight = 0.35 + 0.65 * max(dot(n, light), 0.0);
                gl_Position = uMvp * vec4(aPosition, 1.0);
            }
        """
        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec3 uColor;
            varying float vLight;
            void main() {
                gl_FragColor = vec4(uColor * vLight, 1.0);
            }
        """
    }
}
