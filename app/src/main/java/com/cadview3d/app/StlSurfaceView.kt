package com.cadview3d.app

import android.content.Context
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.sqrt
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.atan2
import kotlin.math.hypot

internal data class TechnicalPick(val component: Int, val origin: DoubleArray, val direction: DoubleArray, val lower: Double, val upper: Double)
class StlSurfaceView(context: Context) : GLSurfaceView(context) {
    @Volatile private var modelRenderer: StlRenderer? = null
    private var requestedMesh: MeshData? = null
    @Volatile private var meshGeneration = 0L
    @Volatile private var emptyBackground = 0xFFF3F5FA.toInt()
    // These fields are owned by the GL thread. The shader program belongs to the
    // EGL context, not to an individual model. Reuse it across file switches.
    private var sharedProgram = 0
    private var preparedRenderer: StlRenderer? = null
    private var glWidth = 0
    private var glHeight = 0
    private val surfaceRenderer = object : GLSurfaceView.Renderer {
        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            sharedProgram = 0
            preparedRenderer = null
        }
        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            glWidth = width
            glHeight = height
            preparedRenderer?.onSurfaceChanged(gl,width,height)
        }
        override fun onDrawFrame(gl: GL10?) {
            val current = modelRenderer
            if (current == null) {
                GLES20.glViewport(0,0,glWidth,glHeight)
                GLES20.glColorMask(true,true,true,true)
                GLES20.glDepthMask(true)
                val color = emptyBackground
                GLES20.glClearColor(Color.red(color)/255f,Color.green(color)/255f,Color.blue(color)/255f,1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
                return
            }
            if (preparedRenderer !== current) {
                sharedProgram = current.attachProgram(sharedProgram)
                current.onSurfaceChanged(gl,glWidth,glHeight)
                preparedRenderer = current
            }
            current.onDrawFrame(gl)
        }
    }

    fun setMesh(mesh: MeshData?) {
        if (requestedMesh === mesh) return
        requestedMesh = mesh
        technicalPickMode = false
        val generation = ++meshGeneration
        modelRenderer?.cancelAnalyticWork()
        sectionPlaneAxis = 0
        sectionPlaneAzimuth = 45f
        sectionPlaneElevation = 30f
        sectionPlanePosition = 0f
        sectionPlaneEnabled = false
        sectionPlaneBuilt = false
        requestedHatchAngle = null
        requestedHatchPitch = 1f
        requestedHatchPattern = 0
        oldDistance = 0f
        queueEvent {
            modelRenderer?.cancelAnalyticWork()
            preparedRenderer = null
            modelRenderer = null
            if (mesh != null) {
                val next = StlRenderer(mesh)
                next.onWarmupFrame = { token -> post { if (meshGeneration == generation) onWarmupFrame(token) } }
                next.onSectionSourceChanged = { source -> post { if (meshGeneration == generation) onSectionSourceChanged?.invoke(source) } }
                next.requestSectionRender = { if (meshGeneration == generation) requestRender() }
                modelRenderer = next
            }
            requestRender()
        }
        initialFramesRequested = false
        if (mesh != null) startWarmup()
        else {
            warmupGeneration++
            stopWarmup?.let { removeCallbacks(it) }
            stopWarmup = null
            renderMode = RENDERMODE_WHEN_DIRTY
            requestRender()
        }
    }
    private var oldX = 0f
    private var oldY = 0f
    private var oldDistance = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    var onComponentPicked: ((Int) -> Unit)? = null
    var onSectionPositionChanged: ((Float) -> Unit)? = null
    var onOrientationChanged: ((Float, Float) -> Unit)? = null
    var onMeasurementPointPicked: ((FloatArray) -> Unit)? = null
    internal var onTechnicalPicked: ((TechnicalPick) -> Unit)? = null
    @Volatile private var technicalPickMode = false
    fun setTechnicalPickMode(enabled: Boolean) { technicalPickMode = enabled }
    var onFramePresented: (() -> Unit)? = null
    var onSectionSourceChanged: ((String) -> Unit)? = null
    fun cancelAnalyticWork() { modelRenderer?.cancelAnalyticWork() }
    @Volatile private var measurementMode = false
    @Volatile private var sectionDragMode = false
    @Volatile private var sectionPlaneEnabled = false
    private var sectionPlaneAxis = 0
    private var sectionPlaneAzimuth = 45f
    private var sectionPlaneElevation = 30f
    private var sectionPlanePosition = 0f
    private var sectionPlaneBuilt = false
    private var oldCenterX = 0f
    private var oldCenterY = 0f

    private fun updateRenderer(notifyAngles: Boolean = false, action: () -> Unit) {
        val generation = meshGeneration
        queueEvent {
            if (generation != meshGeneration) return@queueEvent
            action()
            if (notifyAngles) {
                val angles = modelRenderer?.getAngles()
                if (angles != null) post { if (generation == meshGeneration) onOrientationChanged?.invoke(angles.first, angles.second) }
            }
            requestRender()
        }
    }

    fun resetView() = updateRenderer(notifyAngles = true) { modelRenderer?.resetView() }
    fun fitView() = updateRenderer(notifyAngles = true) { modelRenderer?.fitView() }
    fun setSceneBackgroundColor(color: Int) {
        emptyBackground = color
        updateRenderer { modelRenderer?.setBackgroundColor(color) }
    }
    fun setColorPalette(palette: Int) = updateRenderer { modelRenderer?.setColorPalette(palette) }
    fun setMonochromeColor(color: Int) = updateRenderer { modelRenderer?.setMonochromeColor(color) }
    fun setExplodeConfiguration(factor: Float, axis: Int, target: Int, manual: Map<Int, List<Float>>) =
        updateRenderer { modelRenderer?.setExplodeConfiguration(factor, axis, target, manual) }
    fun setMeasurementMode(enabled: Boolean) { measurementMode = enabled }
    fun setMeasurements(points: List<FloatArray>) {
        val snapshot = points.map { it.copyOf() }
        updateRenderer { modelRenderer?.setMeasurements(snapshot) }
    }
    fun setSectionPlane(axis: Int, position: Float, enabled: Boolean, buildGeometry: Boolean = false, azimuth: Float = 45f, elevation: Float = 30f) {
        if (sectionPlaneAxis == axis && sectionPlanePosition == position &&
            sectionPlaneEnabled == enabled && sectionPlaneBuilt == buildGeometry &&
            sectionPlaneAzimuth == azimuth && sectionPlaneElevation == elevation) return
        sectionPlaneAxis = axis
        sectionPlaneAzimuth = azimuth
        sectionPlaneElevation = elevation
        sectionPlanePosition = position
        sectionPlaneEnabled = enabled
        sectionPlaneBuilt = buildGeometry
        updateRenderer { modelRenderer?.setSectionPlane(axis, position, enabled, buildGeometry, azimuth, elevation) }
    }
    private var requestedHatchAngle: Float? = null
    private var requestedHatchPitch = 1f
    private var requestedHatchPattern = 0
    fun setSectionHatchStyle(angleDegrees: Float?, pitchScale: Float, pattern: Int) {
        if (requestedHatchAngle == angleDegrees && requestedHatchPitch == pitchScale && requestedHatchPattern == pattern) return
        requestedHatchAngle = angleDegrees
        requestedHatchPitch = pitchScale
        requestedHatchPattern = pattern
        updateRenderer { modelRenderer?.setSectionHatchStyle(angleDegrees, pitchScale, pattern) }
    }
    fun setSectionDragMode(enabled: Boolean) { sectionDragMode = enabled }
    fun setView(view: ModelView) = updateRenderer(notifyAngles = true) { modelRenderer?.setView(view) }
    fun setAxisView(direction: Int) = updateRenderer(notifyAngles = true) { modelRenderer?.setAxisView(direction) }
    fun flipAxisView() = updateRenderer(notifyAngles = true) { modelRenderer?.flipAxisView() }
    fun rotateBy(dx: Float, dy: Float) = updateRenderer(notifyAngles = true) { modelRenderer?.rotateBy(dx, dy) }
    fun setComponentVisible(index: Int, visible: Boolean) = updateRenderer { modelRenderer?.setComponentVisible(index, visible) }
    fun setComponentsVisible(visible: BooleanArray) = updateRenderer { modelRenderer?.setComponentsVisible(visible) }
    fun setSelectedComponent(index: Int) = updateRenderer { modelRenderer?.setSelectedComponent(index) }
    fun selectComponent(index: Int) = updateRenderer { modelRenderer?.selectComponent(index) }

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(surfaceRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    private var initialFramesRequested = false
    private var warmupGeneration = 0
    private var viewerPaused = false
    private var stopWarmup: Runnable? = null
    private fun refreshSurfaceHost() {
        postOnAnimation {
            if (!isAttachedToWindow || viewerPaused) return@postOnAnimation
            invalidate()
            var host = parent
            while (host is View) {
                host.invalidate()
                host = host.parent
            }
            onFramePresented?.invoke()
        }
    }
    private fun finishWarmup(generation: Int) {
        if (generation != warmupGeneration || viewerPaused || !isAttachedToWindow) return
        stopWarmup?.let { removeCallbacks(it) }
        stopWarmup = null
        renderMode = RENDERMODE_WHEN_DIRTY
        requestRender()
        refreshSurfaceHost()
    }
    private fun onWarmupFrame(generation: Int) {
        if (generation != warmupGeneration || viewerPaused || !isAttachedToWindow) return
        refreshSurfaceHost()
        stopWarmup?.let { removeCallbacks(it) }
        val stop = Runnable { finishWarmup(generation) }
        stopWarmup = stop
        // Keep presenting frames briefly after actual GL drawing, not after
        // an arbitrary UI timer that may fire before the EGL surface exists.
        postDelayed(stop, 750L)
    }
    private fun startWarmup() {
        if (requestedMesh == null || viewerPaused || !isAttachedToWindow || width <= 0 || height <= 0) return
        initialFramesRequested = true
        val generation = ++warmupGeneration
        stopWarmup?.let { removeCallbacks(it) }
        renderMode = RENDERMODE_CONTINUOUSLY
        queueEvent { modelRenderer?.requestWarmupFrame(generation) }
        // Safety bound if EGL cannot produce a frame. Normal stop is signaled by renderer.
        val fallback = Runnable { finishWarmup(generation) }
        stopWarmup = fallback
        postDelayed(fallback, 6000L)
        requestRender()
    }
    fun requestInitialFrames() {
        if (viewerPaused) return
        if (requestedMesh != null && !initialFramesRequested) startWarmup()
        requestRender()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        initialFramesRequested = false
        requestInitialFrames()
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        super.surfaceChanged(holder, format, w, h)
        if (w > 0 && h > 0) startWarmup()
    }
    override fun onDetachedFromWindow() {
        cancelAnalyticWork()
        warmupGeneration++
        stopWarmup?.let { removeCallbacks(it) }
        stopWarmup = null
        initialFramesRequested = false
        super.onDetachedFromWindow()
    }
    override fun onPause() {
        viewerPaused = true
        warmupGeneration++
        stopWarmup?.let { removeCallbacks(it) }
        stopWarmup = null
        initialFramesRequested = false
        renderMode = RENDERMODE_WHEN_DIRTY
        super.onPause()
    }
    override fun onResume() {
        super.onResume()
        viewerPaused = false
        initialFramesRequested = false
        requestInitialFrames()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (requestedMesh == null) return false
        val generation = meshGeneration
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                oldX = event.x
                oldY = event.y
                downX = event.x
                downY = event.y
                moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                oldDistance = distance(event)
                oldCenterX = centerX(event)
                oldCenterY = centerY(event)
                // Pinch start must not select or recenter the camera.
                moved = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    moved = true
                    val current = distance(event)
                    val cx = centerX(event)
                    val cy = centerY(event)
                    val zoomFactor = if (oldDistance > 0f && current > 0f) current / oldDistance else 1f
                    val previousX = oldCenterX
                    val previousY = oldCenterY
                    val viewportWidth = width.coerceAtLeast(1)
                    val viewportHeight = height.coerceAtLeast(1)
                    queueEvent {
                        if (generation != meshGeneration) return@queueEvent
                        modelRenderer?.zoomAndPan(zoomFactor, previousX, previousY, cx, cy, viewportWidth, viewportHeight)
                        requestRender()
                    }
                    oldDistance = current
                    oldCenterX = cx
                    oldCenterY = cy
                } else {
                    val totalDx = event.x - downX
                    val totalDy = event.y - downY
                    if (kotlin.math.hypot(totalDx, totalDy) > 9f) moved = true
                    val dx = event.x - oldX
                    val dy = event.y - oldY
                    if (moved) {
                        val dragSection = sectionDragMode && sectionPlaneEnabled
                        val delta = dx * 2.4f / width.coerceAtLeast(1)
                        if (dragSection) {
                            // Update the UI-owned position synchronously; queued GL
                            // callbacks must not overwrite newer slider/gesture state.
                            val limit = if (sectionPlaneAxis == 3) 2.08f else 1.2f
                            val position = (sectionPlanePosition + delta).coerceIn(-limit, limit)
                            setSectionPlane(sectionPlaneAxis, position, true, false, sectionPlaneAzimuth, sectionPlaneElevation)
                            onSectionPositionChanged?.invoke(position)
                        } else {
                            queueEvent {
                                if (generation != meshGeneration) return@queueEvent
                                modelRenderer?.rotateBy(dx * 0.22f, dy * 0.22f)
                                val angles = modelRenderer?.getAngles()
                                if (angles != null) post { if (generation == meshGeneration) onOrientationChanged?.invoke(angles.first, angles.second) }
                                requestRender()
                            }
                        }
                    }
                    oldX = event.x
                    oldY = event.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                oldDistance = 0f
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (remaining < event.pointerCount) {
                    oldX = event.getX(remaining)
                    oldY = event.getY(remaining)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!moved && event.pointerCount == 1) {
                    val px = event.x
                    val py = event.y
                    queueEvent {
                        if (generation != meshGeneration) return@queueEvent
                        if (technicalPickMode) {
                            val hit = modelRenderer?.pickTechnical(px,py,width,height)
                            if (hit != null) post { if (generation == meshGeneration) onTechnicalPicked?.invoke(hit) }
                        } else if (measurementMode) {
                            val point = modelRenderer?.pickPoint(px, py, width, height)
                            if (point != null) post { if (generation == meshGeneration) onMeasurementPointPicked?.invoke(point) }
                        } else {
                            val hit = modelRenderer?.pick(px, py, width, height)
                            if (hit != null && hit >= 0) post { if (generation == meshGeneration) onComponentPicked?.invoke(hit) }
                        }
                    }
                }
                oldDistance = 0f
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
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
    private data class SectionCapGpu(val positions: FloatBuffer, val normals: FloatBuffer, val vertexCount: Int, val hatchAngle: Float, val hatchSpacing: Float, val hatchPhase: Float, val area: Double, val bounds2d: FloatArray)
    private data class SectionCapCacheKey(val plane: SectionPlane, val positionBits: Int, val explosionRevision: Int, val visibilityHash: Int)
    private var sectionCapCacheKey: SectionCapCacheKey? = null
    private var sectionCapCache: List<List<SectionCapGpu>?> = emptyList()
    private var orderedSectionCaps: List<Pair<Int, SectionCapGpu>> = emptyList()
    private data class AnalyticSection(val key: SectionCapCacheKey, val generation: Long,
        val parts: Map<Int, Array<FloatArray>?>, val source: String)
    private val analyticGeneration = AtomicLong(0)
    private var analyticRequestedKey: SectionCapCacheKey? = null
    private var analyticRequestedGeneration = -1L
    @Volatile private var analyticReady: AnalyticSection? = null
    var requestSectionRender: (() -> Unit)? = null
    var onSectionSourceChanged: ((String) -> Unit)? = null
    private var reportedSectionSource = ""
    private var displayedAnalyticGeneration = -1L
    private var renderSectionLimited = false
    private var renderSectionLimitKey: SectionCapCacheKey? = null
    fun cancelAnalyticWork() { analyticGeneration.incrementAndGet() }
    private fun reportSectionSource(value: String) {
        if (reportedSectionSource == value) return
        reportedSectionSource = value
        onSectionSourceChanged?.invoke(value)
    }
    private fun analyticSection(key: SectionCapCacheKey): AnalyticSection? {
        val ready = analyticReady
        if (ready != null && ready.key == key && ready.generation == analyticGeneration.get()) return ready
        if (analyticRequestedKey == key && analyticRequestedGeneration == analyticGeneration.get()) return null
        val generation = analyticGeneration.incrementAndGet()
        analyticRequestedKey = key
        analyticRequestedGeneration = generation
        val normal = key.plane.normal
        val position = sectionPosition.toDouble()
        val visible = componentVisibility.copyOf()
        val shifts = componentOffsets.map { it.copyOf() }
        val units = mesh.modelUnitsPerSceneUnit.toDouble()
        val origin = mesh.modelOrigin.copyOf()
        val token = mesh.stepSessionId
        sectionExecutor.execute {
            if (analyticGeneration.get() != generation) return@execute
            val data = LinkedHashMap<Int, Array<FloatArray>?>()
            var capFloats = 0
            var lineFloats = 0
            var limited = false
            val bridge = NativeCoreBridge()
            for (index in visible.indices) {
                if (analyticGeneration.get() != generation) return@execute
                if (!visible[index]) continue
                val shift = shifts[index]
                val result = try {
                    bridge.stepSection(token,index,normal.x.toDouble(),normal.y.toDouble(),normal.z.toDouble(),
                        position,units,origin[0].toDouble(),origin[1].toDouble(),origin[2].toDouble(),
                        shift[0].toDouble(),shift[1].toDouble(),shift[2].toDouble())
                } catch (_: Exception) { null }
                val valid = result?.takeIf { it.size == 2 && it[0].size % 9 == 0 && it[1].size % 6 == 0 &&
                    it.all { array -> array.all { number -> number.isFinite() } } }
                if (valid != null && valid[0].size <= 600_000-capFloats && valid[1].size <= 480_000-lineFloats) {
                    data[index] = valid
                    capFloats += valid[0].size
                    lineFloats += valid[1].size
                } else {
                    data[index] = null
                    if (valid != null) limited = true
                }
            }
            if (analyticGeneration.get() != generation) return@execute
            val source = when {
                limited || (totalTriangleCount > MAX_SECTION_RENDER_TRIANGLES && data.values.any { it == null }) -> "Лимит"
                data.values.all { it != null } -> "B-Rep"
                data.values.all { it == null } -> "Сетка"
                else -> "Смеш."
            }
            analyticReady = AnalyticSection(key,generation,data,source)
            requestSectionRender?.invoke()
        }
        return null
    }
    private data class SectionCutGpu(val componentIndex: Int, val positions: FloatBuffer, val vertexCount: Int)
    private data class SectionCutCacheKey(val plane: SectionPlane, val positionBits: Int, val explosionRevision: Int, val visibilityHash: Int)
    private var sectionCutCacheKey: SectionCutCacheKey? = null
    private var sectionCutCache: List<SectionCutGpu> = emptyList()

    private data class GpuComponent(
        val positions: FloatBuffer,
        val normals: FloatBuffer,
        val color: FloatArray,
        val vertexCount: Int,
        val bounds: FloatArray,
        val explodeDirection: FloatArray
    )

    @Volatile private var angleX = -20f
    @Volatile private var angleY = 25f
    @Volatile private var currentAxisDirection = -1
    @Volatile private var zoom = 1f
    @Volatile private var panX = 0f
    @Volatile private var panY = 0f
    @Volatile private var componentVisibility = BooleanArray(mesh.components.size) { true }
    @Volatile private var selectedComponent = -1
    @Volatile private var focusTarget = floatArrayOf(0f, 0f, 0f)
    @Volatile private var backgroundColor = 0xFF131117.toInt()
    @Volatile private var colorPalette = 0
    @Volatile private var monochromeColor = floatArrayOf(0.26f, 0.53f, 0.96f)
    private var explodeFactor = 0f
    private var explodeAxis = 0
    private var explodeTarget = -1
    private var manualExplodeOffsets: Map<Int, List<Float>> = emptyMap()
    private var explosionRevision = 0
    private var maxExplodeShift = 0f
    private var componentOffsets = Array(mesh.components.size) { FloatArray(3) }
    @Volatile private var measurementPoints: List<FloatArray> = emptyList()
    @Volatile private var sectionAxis = 0
    private var sectionPlane = SectionPlane.from(0,45f,30f)
    @Volatile private var sectionPosition = 0f
    @Volatile private var sectionEnabled = false
    @Volatile private var sectionGeometryEnabled = false
    private var hatchManualAngle: Float? = null
    private var hatchPitchScale = 1f
    private var hatchPattern = 0
    private var program = 0
    // Full 3D orientation; unlike separate X/Y Euler sliders this permits orbit around any screen-perpendicular axis.
    private val orientation = FloatArray(16).also { matrix ->
        Matrix.setIdentityM(matrix, 0)
        Matrix.rotateM(matrix, 0, -20f, 1f, 0f, 0f)
        Matrix.rotateM(matrix, 0, 25f, 0f, 1f, 0f)
    }
    private val totalTriangleCount = mesh.components.sumOf { it.positions.size / 9 }
    private val assemblyBounds = calculateAssemblyBounds(mesh.components)
    private val assemblyCenter = floatArrayOf(
        (assemblyBounds[0] + assemblyBounds[3]) / 2f,
        (assemblyBounds[1] + assemblyBounds[4]) / 2f,
        (assemblyBounds[2] + assemblyBounds[5]) / 2f
    )
    private val assemblyDiagonal = run {
        val x = assemblyBounds[3] - assemblyBounds[0]
        val y = assemblyBounds[4] - assemblyBounds[1]
        val z = assemblyBounds[5] - assemblyBounds[2]
        sqrt(x * x + y * y + z * z).coerceAtLeast(0.1f)
    }
    // Zoom changes the projection rather than moving the camera through the model.
    // Each component retains its original mesh. Explosion offsets are separate scene translations.
    init {
        // Orbit the complete assembly around the centre of its actual bounds.
        focusTarget = assemblyCenter.copyOf()
    }
    private val vividPalette = arrayOf(
        floatArrayOf(0.08f, 0.62f, 0.96f),
        floatArrayOf(0.96f, 0.36f, 0.24f),
        floatArrayOf(0.16f, 0.78f, 0.48f),
        floatArrayOf(0.70f, 0.40f, 0.94f),
        floatArrayOf(0.96f, 0.68f, 0.12f),
        floatArrayOf(0.12f, 0.78f, 0.82f)
    )
    private val gpuComponents = mesh.components.mapIndexed { index, part ->
        val bounds = calculateBounds(part.positions)
        GpuComponent(
            positions = part.positions.toBuffer(),
            normals = part.normals.toBuffer(),
            color = part.color,
            vertexCount = part.positions.size / 3,
            bounds = bounds,
            explodeDirection = calculateExplodeDirection(bounds, assemblyCenter, index)
        )
    }
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val mvp = FloatArray(16)
    private val inverseMvp = FloatArray(16)
    private val explodeLinePositions = ByteBuffer.allocateDirect(mesh.components.size * 6 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val explodeLineNormals = FloatArray(mesh.components.size * 6) { index -> if (index % 3 == 2) 1f else 0f }.toBuffer()
    private var hasInverseMvp = false
    private var viewportRatio = 1f
    private var fitOnResize = true
    private var viewportInitialized = false
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var warmupFrameToken: Int? = null
    var onWarmupFrame: ((Int) -> Unit)? = null
    fun requestWarmupFrame(generation: Int) { warmupFrameToken = generation }
    fun setComponentVisible(index: Int, visible: Boolean) {
        if (index !in mesh.components.indices) return
        if (componentVisibility[index] == visible) return
        componentVisibility = componentVisibility.copyOf().also { it[index] = visible }
    }

    fun setComponentsVisible(visible: BooleanArray) {
        if (visible.size == componentVisibility.size && !visible.contentEquals(componentVisibility)) componentVisibility = visible.copyOf()
    }

    fun setSelectedComponent(index: Int) {
        selectedComponent = if (index in mesh.components.indices) index else -1
    }

    fun setBackgroundColor(color: Int) { backgroundColor = color }
    // One palette resolver for the mesh, section strokes and section boundaries.
    // Selection highlight is intentionally a separate transient mesh effect.
    private fun componentDisplayColor(index: Int): FloatArray {
        val color = gpuComponents[index].color
        return when (colorPalette) {
            1 -> vividPalette[index % vividPalette.size]
            2 -> floatArrayOf(0.92f - (index % 3) * 0.12f, 0.48f + (index % 2) * 0.20f, 0.20f + (index % 3) * 0.18f)
            3 -> monochromeColor
            else -> FloatArray(3) { channel -> color[channel].coerceIn(0f, 1f) }
        }
    }

    fun setColorPalette(palette: Int) { colorPalette = palette.coerceIn(0, 3) }
    fun setMonochromeColor(color: Int) {
        monochromeColor = floatArrayOf(
            android.graphics.Color.red(color) / 255f,
            android.graphics.Color.green(color) / 255f,
            android.graphics.Color.blue(color) / 255f
        )
    }
    fun setExplodeConfiguration(factor: Float, axis: Int, target: Int, manual: Map<Int, List<Float>>) {
        val nextFactor = factor.coerceIn(0f, 1.5f)
        val nextAxis = axis.coerceIn(0, 3)
        val nextTarget = if (target in mesh.components.indices) target else -1
        if (explodeFactor == nextFactor && explodeAxis == nextAxis && explodeTarget == nextTarget && manualExplodeOffsets == manual) return
        explodeFactor = nextFactor
        explodeAxis = nextAxis
        explodeTarget = nextTarget
        manualExplodeOffsets = manual
        val distance = explodeFactor * 2.2f
        var maxShift = 0f
        for ((i, part) in gpuComponents.withIndex()) {
            val offset = componentOffsets[i]
            offset.fill(0f)
            if (explodeTarget == -1 || explodeTarget == i) {
                if (explodeAxis == 0) {
                    for (a in 0..2) offset[a] = part.explodeDirection[a] * distance
                } else {
                    val a = explodeAxis - 1
                    val relativeCenter = (part.bounds[a]+part.bounds[a+3])*0.5f - assemblyCenter[a]
                    // Concentric parts still get a deterministic direction when centered on the axis.
                    val displacement = if (kotlin.math.abs(relativeCenter) > 1e-5f) relativeCenter*0.55f
                        else (if (i%2==0) 1f else -1f) * assemblyDiagonal * (0.04f + 0.02f*(i%5))
                    offset[a] = displacement * distance
                }
            }
            manualExplodeOffsets[i]?.let { manualOffset ->
                for (a in 0..2) offset[a] += (manualOffset.getOrElse(a) { 0f }).coerceIn(-1f,1f)*assemblyDiagonal*0.75f
            }
            maxShift = max(maxShift, sqrt(offset[0]*offset[0]+offset[1]*offset[1]+offset[2]*offset[2]))
        }
        maxExplodeShift = maxShift
        explosionRevision++
    }
    fun setMeasurements(points: List<FloatArray>) { measurementPoints = points.map { it.copyOf() } }
    fun setSectionPlane(axis: Int, position: Float, enabled: Boolean, buildGeometry: Boolean, azimuth: Float, elevation: Float) {
        val nextAxis = axis.coerceIn(0, 3)
        val limit = if (nextAxis == 3) 2.08f else 1.2f
        val nextPosition = position.coerceIn(-limit, limit)
        sectionAxis = nextAxis
        sectionPlane = SectionPlane.from(nextAxis, azimuth, elevation)
        sectionPosition = nextPosition
        sectionEnabled = enabled
        // Preview calls must always disable the built section, even at the same coordinate.
        sectionGeometryEnabled = enabled && buildGeometry
    }
    fun setSectionHatchStyle(angleDegrees: Float?, pitchScale: Float, pattern: Int) {
        hatchManualAngle = angleDegrees?.takeIf { it.isFinite() }?.coerceIn(0f, 180f)
            ?.let { it * (Math.PI.toFloat() / 180f) }
        hatchPitchScale = if (pitchScale.isFinite()) pitchScale.coerceIn(0.5f, 2f) else 1f
        hatchPattern = pattern.coerceIn(0, 2)
        // These are shader parameters, independent of cap and contour cache keys.
    }

    fun moveSectionBy(delta: Float): Float? {
        if (!sectionEnabled || !delta.isFinite()) return null
        val limit = if (sectionAxis == 3) 2.08f else 1.2f
        sectionPosition = (sectionPosition + delta).coerceIn(-limit, limit)
        sectionGeometryEnabled = false
        return sectionPosition
    }

    fun selectComponent(index: Int) {
        selectedComponent = if (index in mesh.components.indices) index else -1
        if (index in mesh.components.indices) {
            fitOnResize = false
            val part = gpuComponents[index]
            val centerX = (part.bounds[0] + part.bounds[3]) * 0.5f
            val centerY = (part.bounds[1] + part.bounds[4]) * 0.5f
            val centerZ = (part.bounds[2] + part.bounds[5]) * 0.5f
            focusTarget = floatArrayOf(
                centerX + componentOffsets[index][0],
                centerY + componentOffsets[index][1],
                centerZ + componentOffsets[index][2]
            )
            val partX = part.bounds[3] - part.bounds[0]
            val partY = part.bounds[4] - part.bounds[1]
            val partZ = part.bounds[5] - part.bounds[2]
            val partDiagonal = sqrt(partX * partX + partY * partY + partZ * partZ)
            val assemblyX = assemblyBounds[3] - assemblyBounds[0]
            val assemblyY = assemblyBounds[4] - assemblyBounds[1]
            val assemblyZ = assemblyBounds[5] - assemblyBounds[2]
            val assemblyDiagonal = sqrt(assemblyX * assemblyX + assemblyY * assemblyY + assemblyZ * assemblyZ)
            if (partDiagonal > 1e-5f && assemblyDiagonal > 1e-5f) {
                zoom = max(zoom, (assemblyDiagonal / partDiagonal * 0.72f).coerceIn(1f, 16f))
                    .coerceAtMost(512f)
            }
        }
    }

    fun getAngles(): Pair<Float, Float> = angleX to angleY

    fun rotateBy(dx: Float, dy: Float) {
        // The rotation axis lies in the screen plane and is perpendicular to
        // the finger travel vector. No Euler-angle clamp or preferred world axis.
        val distance = hypot(dx, dy)
        if (distance < 1e-4f) return
        currentAxisDirection = -1
        fitOnResize = false
        val axisX = dy / distance
        val axisY = dx / distance
        val delta = FloatArray(16)
        Matrix.setRotateM(delta, 0, distance, axisX, axisY, 0f)
        val updated = FloatArray(16)
        Matrix.multiplyMM(updated, 0, delta, 0, orientation, 0)
        System.arraycopy(updated, 0, orientation, 0, 16)
        // Keep the orientation gizmo in sync; these are display angles only,
        // not constraints on the underlying 3D rotation.
        angleX = Math.toDegrees(atan2(orientation[6].toDouble(), orientation[5].toDouble())).toFloat()
        angleY = Math.toDegrees(atan2(orientation[8].toDouble(), orientation[0].toDouble())).toFloat()
    }

    private fun setOrientationFromAngles(x: Float, y: Float) {
        Matrix.setIdentityM(orientation, 0)
        Matrix.rotateM(orientation, 0, x, 1f, 0f, 0f)
        Matrix.rotateM(orientation, 0, y, 0f, 1f, 0f)
    }

    private fun safeCameraRadius(): Float {
        val ox = focusTarget[0] - assemblyCenter[0]
        val oy = focusTarget[1] - assemblyCenter[1]
        val oz = focusTarget[2] - assemblyCenter[2]
        val focusOffset = sqrt(ox * ox + oy * oy + oz * oz)
        return assemblyDiagonal * 0.5f + focusOffset + maxExplodeShift
    }

    private fun cameraDistance(): Float = max(4.5f, safeCameraRadius() * 1.2f)

    fun zoomAndPan(factor: Float, oldX: Float, oldY: Float, newX: Float, newY: Float, width: Int, height: Int) {
        if (!factor.isFinite() || factor <= 0f || width <= 0 || height <= 0) return
        if (!oldX.isFinite() || !oldY.isFinite() || !newX.isFinite() || !newY.isFinite()) return
        fitOnResize = false
        val nextZoom = (zoom * factor).coerceIn(0.01f, 512f)
        val effectiveFactor = nextZoom / zoom
        val oldNdcX = 2f * oldX / width - 1f
        val oldNdcY = 1f - 2f * oldY / height
        val newNdcX = 2f * newX / width - 1f
        val newNdcY = 1f - 2f * newY / height
        // Every projected point follows newScreen = factor * (oldScreen - oldMid) + newMid.
        panX = ((panX - oldNdcX) * effectiveFactor + newNdcX).coerceIn(-2048f, 2048f)
        panY = ((panY - oldNdcY) * effectiveFactor + newNdcY).coerceIn(-2048f, 2048f)
        zoom = nextZoom
    }

    fun resetView() {
        currentAxisDirection = -1
        angleX = -20f
        angleY = 25f
        setOrientationFromAngles(angleX, angleY)
        fitView()
    }

    // Perspective fit against actual projected mesh vertices, not a bounding sphere.
    // Keep the chosen direction and use whichever viewport dimension is limiting.
    fun fitView() {
        focusTarget = assemblyCenter.copyOf()
        val distance = cameraDistance()
        val aspect = viewportRatio.coerceAtLeast(0.01f)
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for ((index, part) in mesh.components.withIndex()) {
            if (!componentVisibility[index]) continue
            val shift = componentOffsets[index]
            val sx = shift[0] - focusTarget[0]
            val sy = shift[1] - focusTarget[1]
            val sz = shift[2] - focusTarget[2]
            val vertices = part.positions
            var i = 0
            while (i + 2 < vertices.size) {
                val x = vertices[i] + sx
                val y = vertices[i + 1] + sy
                val z = vertices[i + 2] + sz
                val depth = distance - (orientation[2]*x + orientation[6]*y + orientation[10]*z)
                if (depth > 0.0001f) {
                    val px = (orientation[0]*x + orientation[4]*y + orientation[8]*z) / (depth * aspect)
                    val py = (orientation[1]*x + orientation[5]*y + orientation[9]*z) / depth
                    if (px.isFinite() && py.isFinite()) {
                        minX = min(minX, px); maxX = max(maxX, px)
                        minY = min(minY, py); maxY = max(maxY, py)
                    }
                }
                i += 3
            }
        }
        if (!minX.isFinite() || !minY.isFinite()) return
        val extent = max(maxX-minX, maxY-minY).coerceAtLeast(0.00001f)
        zoom = (1.88f / extent).coerceIn(0.01f, 512f)
        panX = -(minX + maxX) * 0.5f * zoom
        panY = -(minY + maxY) * 0.5f * zoom
        fitOnResize = true
    }

    fun setView(view: ModelView) {
        currentAxisDirection = when (view) {
            ModelView.FRONT -> 4
            ModelView.TOP -> 3
            ModelView.SIDE -> 0
            ModelView.ISOMETRIC -> -1
        }
        when (view) {
            ModelView.FRONT -> { angleX = 0f; angleY = 0f }
            ModelView.TOP -> { angleX = 90f; angleY = 0f }
            ModelView.SIDE -> { angleX = 0f; angleY = 90f }
            ModelView.ISOMETRIC -> { angleX = -35f; angleY = 45f }
        }
        setOrientationFromAngles(angleX, angleY)
        panX = 0f
        panY = 0f
    }
    fun setAxisView(direction: Int) {
        if (direction !in 0..5) return
        currentAxisDirection = direction
        fitOnResize = false
        when (direction) {
            0 -> { angleX = 0f; angleY = 90f }       // +X
            1 -> { angleX = 0f; angleY = -90f }      // -X
            2 -> { angleX = -90f; angleY = 0f }      // +Y
            3 -> { angleX = 90f; angleY = 0f }       // -Y
            4 -> { angleX = 0f; angleY = 0f }        // +Z
            5 -> { angleX = 0f; angleY = 180f }      // -Z
            else -> return
        }
        setOrientationFromAngles(angleX, angleY)
        panX = 0f
        panY = 0f
    }

    fun flipAxisView() {
        val direction = currentAxisDirection
        if (direction !in 0..5) {
            resetView()
            return
        }
        val savedZoom = zoom
        val savedPanX = panX
        val savedPanY = panY
        setAxisView(direction xor 1)
        zoom = savedZoom
        panX = savedPanX
        panY = savedPanY
    }

    private fun isSectionVisible(x: Float, y: Float, z: Float): Boolean =
        !sectionEnabled || sectionPlane.normal.dot(x,y,z) <= sectionPosition

    private data class CapHit(val component: Int, val distance: Float)

    private fun pickSectionCap(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): CapHit? {
        if (!sectionEnabled || !sectionGeometryEnabled) return null
        val expected = SectionCapCacheKey(sectionPlane, sectionPosition.toBits(), explosionRevision, componentVisibility.contentHashCode())
        if (mesh.stepSessionId != 0L && (analyticReady?.key != expected || analyticReady?.generation != analyticGeneration.get())) return null
        if (sectionCapCacheKey != expected) return null
        val origin = sectionPlane.normal.dot(ox,oy,oz)
        val direction = sectionPlane.normal.dot(dx,dy,dz)
        if (abs(direction) < 1e-8f) return null
        val distance = (sectionPosition - origin) / direction
        if (!distance.isFinite() || distance <= 1e-5f) return null
        val x = ox + dx * distance; val y = oy + dy * distance; val z = oz + dz * distance
        val u = sectionPlane.u
        val v = sectionPlane.v
        val pu = u.dot(x,y,z)
        val pv = v.dot(x,y,z)
        for ((component, cap) in orderedSectionCaps.asReversed()) {
            if (!componentVisibility[component]) continue
            val b = cap.bounds2d
            if (pu < b[0] || pu > b[2] || pv < b[1] || pv > b[3]) continue
            val positions = cap.positions
            for (i in 0 until cap.vertexCount * 3 step 9) {
                fun project(basis: PlaneVector, offset: Int) =
                    basis.dot(positions.get(offset),positions.get(offset+1),positions.get(offset+2))
                val ax = project(u,i); val ay = project(v,i)
                val bx = project(u,i+3); val by = project(v,i+3)
                val cx = project(u,i+6); val cy = project(v,i+6)
                val area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
                if (abs(area) < 1e-12f) continue
                val q1 = ((bx - ax) * (pv - ay) - (by - ay) * (pu - ax)) / area
                val q2 = ((cx - bx) * (pv - by) - (cy - by) * (pu - bx)) / area
                val q3 = ((ax - cx) * (pv - cy) - (ay - cy) * (pu - cx)) / area
                if (q1 >= -1e-5f && q2 >= -1e-5f && q3 >= -1e-5f) return CapHit(component, distance)
            }
        }
        return null
    }

    fun pick(screenX: Float, screenY: Float, width: Int, height: Int): Int =
        pickTechnical(screenX,screenY,width,height)?.component ?: -1

    fun pickTechnical(screenX: Float, screenY: Float, width: Int, height: Int): TechnicalPick? {
        if (!hasInverseMvp || width <= 0 || height <= 0) return null
        val x = 2f * screenX / width - 1f
        val y = 1f - 2f * screenY / height
        val near = FloatArray(4)
        val far = FloatArray(4)
        Matrix.multiplyMV(near, 0, inverseMvp, 0, floatArrayOf(x, y, -1f, 1f), 0)
        Matrix.multiplyMV(far, 0, inverseMvp, 0, floatArrayOf(x, y, 1f, 1f), 0)
        if (abs(near[3]) < 1e-7f || abs(far[3]) < 1e-7f) return null
        val ox = near[0] / near[3]; val oy = near[1] / near[3]; val oz = near[2] / near[3]
        var dx = far[0] / far[3] - ox
        var dy = far[1] / far[3] - oy
        var dz = far[2] / far[3] - oz
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (!length.isFinite() || length < 1e-8f) return null
        dx /= length; dy /= length; dz /= length
        val capHit = pickSectionCap(ox, oy, oz, dx, dy, dz)
        var closest = capHit?.distance ?: Float.POSITIVE_INFINITY
        var picked = capHit?.component ?: -1
        var capSelected = capHit != null
        for (i in gpuComponents.indices) {
            if (!componentVisibility[i]) continue
            val part = gpuComponents[i]
            val shiftX = componentOffsets[i][0]
            val shiftY = componentOffsets[i][1]
            val shiftZ = componentOffsets[i][2]
            val rayOx = ox - shiftX
            val rayOy = oy - shiftY
            val rayOz = oz - shiftZ
            if (!rayHitsBounds(rayOx, rayOy, rayOz, dx, dy, dz, part.bounds)) continue
            val vertices = mesh.components[i].positions
            var offset = 0
            while (offset + 8 < vertices.size) {
                val t = rayTriangle(rayOx, rayOy, rayOz, dx, dy, dz,
                    vertices[offset], vertices[offset + 1], vertices[offset + 2],
                    vertices[offset + 3], vertices[offset + 4], vertices[offset + 5],
                    vertices[offset + 6], vertices[offset + 7], vertices[offset + 8])
                if (t > 1e-5f && t < closest - 1e-6f && isSectionVisible(ox + dx * t, oy + dy * t, oz + dz * t)) { closest = t; picked = i; capSelected = false }
                offset += 9
            }
        }
        if (picked < 0) return null
        val shift = componentOffsets[picked]
        val units = mesh.modelUnitsPerSceneUnit.toDouble()
        val origin = doubleArrayOf((ox-shift[0]).toDouble()*units+mesh.modelOrigin[0],
            (oy-shift[1]).toDouble()*units+mesh.modelOrigin[1],(oz-shift[2]).toDouble()*units+mesh.modelOrigin[2])
        val direction = doubleArrayOf(dx.toDouble(),dy.toDouble(),dz.toDouble())
        // A cap is generated display geometry, not an original B-Rep face.
        // Never select a hidden original cylinder behind that cap.
        var lower = 0.0
        var upper = length.toDouble()*units
        if(sectionEnabled) {
            val dot = sectionPlane.normal.dot(dx,dy,dz).toDouble()
            val offset = (sectionPosition-sectionPlane.normal.dot(ox,oy,oz)).toDouble()*units
            if(dot>1e-8) upper=min(upper,offset/dot)
            else if(dot< -1e-8) lower=max(lower,offset/dot)
            else if(offset<0) upper=-1.0
        }
        if(capSelected) upper=-1.0
        // Restrict selection to the vicinity of the visible mesh hit, so a
        // far-side original surface cannot substitute for a missed front face.
        val meshHit=closest.toDouble()*units
        val margin=max(0.5,units*0.015)
        lower=max(lower,meshHit-margin)
        upper=min(upper,meshHit+margin)
        return TechnicalPick(picked,origin,direction,lower,upper)
    }

    fun pickPoint(screenX: Float, screenY: Float, width: Int, height: Int): FloatArray? {
        if (!hasInverseMvp || width <= 0 || height <= 0) return null
        val x = 2f * screenX / width - 1f
        val y = 1f - 2f * screenY / height
        val near = FloatArray(4)
        val far = FloatArray(4)
        Matrix.multiplyMV(near, 0, inverseMvp, 0, floatArrayOf(x, y, -1f, 1f), 0)
        Matrix.multiplyMV(far, 0, inverseMvp, 0, floatArrayOf(x, y, 1f, 1f), 0)
        if (abs(near[3]) < 1e-7f || abs(far[3]) < 1e-7f) return null
        val ox = near[0] / near[3]; val oy = near[1] / near[3]; val oz = near[2] / near[3]
        var dx = far[0] / far[3] - ox
        var dy = far[1] / far[3] - oy
        var dz = far[2] / far[3] - oz
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (length < 1e-8f) return null
        dx /= length; dy /= length; dz /= length
        val capHit = pickSectionCap(ox, oy, oz, dx, dy, dz)
        var closest = capHit?.distance ?: Float.POSITIVE_INFINITY
        var pickedPoint: FloatArray? = capHit?.let { hit ->
            floatArrayOf(ox + dx * hit.distance, oy + dy * hit.distance, oz + dz * hit.distance).also { point ->
                val n = sectionPlane.normal
                val correction = sectionPosition - n.dot(point[0],point[1],point[2])
                point[0] += n.x*correction; point[1] += n.y*correction; point[2] += n.z*correction
                for (i in point.indices) point[i] *= mesh.modelUnitsPerSceneUnit
            }
        }
        for (i in gpuComponents.indices) {
            if (!componentVisibility[i]) continue
            val part = gpuComponents[i]
            val shiftX = componentOffsets[i][0]
            val shiftY = componentOffsets[i][1]
            val shiftZ = componentOffsets[i][2]
            val rayOx = ox - shiftX
            val rayOy = oy - shiftY
            val rayOz = oz - shiftZ
            if (!rayHitsBounds(rayOx, rayOy, rayOz, dx, dy, dz, part.bounds)) continue
            val vertices = mesh.components[i].positions
            var offset = 0
            while (offset + 8 < vertices.size) {
                val t = rayTriangle(rayOx, rayOy, rayOz, dx, dy, dz,
                    vertices[offset], vertices[offset + 1], vertices[offset + 2],
                    vertices[offset + 3], vertices[offset + 4], vertices[offset + 5],
                    vertices[offset + 6], vertices[offset + 7], vertices[offset + 8])
                if (t > 1e-5f && t < closest - 1e-6f && isSectionVisible(ox + dx * t, oy + dy * t, oz + dz * t)) {
                    closest = t
                    val hitX = rayOx + dx * t + shiftX
                    val hitY = rayOy + dy * t + shiftY
                    val hitZ = rayOz + dz * t + shiftZ
                    // Mesh-vertex snap: useful for STL and tessellated STEP. This is
                    // intentionally tolerance-based; analytic circle/edge snaps need B-rep data.
                    val candidates = arrayOf(
                        floatArrayOf(vertices[offset], vertices[offset + 1], vertices[offset + 2]),
                        floatArrayOf(vertices[offset + 3], vertices[offset + 4], vertices[offset + 5]),
                        floatArrayOf(vertices[offset + 6], vertices[offset + 7], vertices[offset + 8])
                    )
                    var snap = floatArrayOf(hitX, hitY, hitZ)
                    var snapDistance = Float.POSITIVE_INFINITY
                    // First prefer a nearby mesh vertex.
                    for (candidate in candidates) {
                        val vx = candidate[0] + shiftX - hitX
                        val vy = candidate[1] + shiftY - hitY
                        val vz = candidate[2] + shiftZ - hitZ
                        val d2 = vx * vx + vy * vy + vz * vz
                        if (d2 < snapDistance) {
                            snapDistance = d2
                            snap = floatArrayOf(candidate[0] + shiftX, candidate[1] + shiftY, candidate[2] + shiftZ)
                        }
                    }
                    // Then test the three triangle edges. Edge snapping complements
                    // the ray/triangle face hit and remains approximate for mesh-only data.
                    for (edge in 0..2) {
                        val a = candidates[edge]
                        val b = candidates[(edge + 1) % 3]
                        val ax = a[0] + shiftX; val ay = a[1] + shiftY; val az = a[2] + shiftZ
                        val ex = b[0] - a[0]; val ey = b[1] - a[1]; val ez = b[2] - a[2]
                        val length2 = ex * ex + ey * ey + ez * ez
                        if (length2 < 1e-12f) continue
                        val tEdge = (((hitX - ax) * ex + (hitY - ay) * ey + (hitZ - az) * ez) / length2).coerceIn(0f, 1f)
                        val candidateX = ax + ex * tEdge
                        val candidateY = ay + ey * tEdge
                        val candidateZ = az + ez * tEdge
                        val vx = candidateX - hitX; val vy = candidateY - hitY; val vz = candidateZ - hitZ
                        val d2 = vx * vx + vy * vy + vz * vz
                        if (d2 < snapDistance) {
                            snapDistance = d2
                            snap = floatArrayOf(candidateX, candidateY, candidateZ)
                        }
                    }
                    val diagonal = sqrt(
                        (assemblyBounds[3] - assemblyBounds[0]) * (assemblyBounds[3] - assemblyBounds[0]) +
                        (assemblyBounds[4] - assemblyBounds[1]) * (assemblyBounds[4] - assemblyBounds[1]) +
                        (assemblyBounds[5] - assemblyBounds[2]) * (assemblyBounds[5] - assemblyBounds[2])
                    )
                    val snapLimit = diagonal * 0.012f
                    val useSnap = snapDistance <= snapLimit * snapLimit && isSectionVisible(snap[0], snap[1], snap[2])
                    pickedPoint = floatArrayOf(
                        (if (useSnap) snap[0] else hitX) * mesh.modelUnitsPerSceneUnit,
                        (if (useSnap) snap[1] else hitY) * mesh.modelUnitsPerSceneUnit,
                        (if (useSnap) snap[2] else hitZ) * mesh.modelUnitsPerSceneUnit
                    )
                }
                offset += 9
            }
        }
        return pickedPoint
    }

    private fun rayHitsBounds(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float, b: FloatArray): Boolean {
        var tMin = 0f
        var tMax = Float.POSITIVE_INFINITY
        val origins = floatArrayOf(ox, oy, oz)
        val dirs = floatArrayOf(dx, dy, dz)
        for (axis in 0..2) {
            if (abs(dirs[axis]) < 1e-8f) {
                if (origins[axis] < b[axis] || origins[axis] > b[axis + 3]) return false
            } else {
                var a = (b[axis] - origins[axis]) / dirs[axis]
                var c = (b[axis + 3] - origins[axis]) / dirs[axis]
                if (a > c) { val tmp = a; a = c; c = tmp }
                tMin = max(tMin, a); tMax = min(tMax, c)
                if (tMax < tMin) return false
            }
        }
        return true
    }

    private fun rayTriangle(
        ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float,
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float
    ): Float {
        val e1x = bx - ax; val e1y = by - ay; val e1z = bz - az
        val e2x = cx - ax; val e2y = cy - ay; val e2z = cz - az
        val px = dy * e2z - dz * e2y
        val py = dz * e2x - dx * e2z
        val pz = dx * e2y - dy * e2x
        val det = e1x * px + e1y * py + e1z * pz
        if (abs(det) < 1e-8f) return -1f
        val inv = 1f / det
        val tx = ox - ax; val ty = oy - ay; val tz = oz - az
        val u = (tx * px + ty * py + tz * pz) * inv
        if (u < 0f || u > 1f) return -1f
        val qx = ty * e1z - tz * e1y
        val qy = tz * e1x - tx * e1z
        val qz = tx * e1y - ty * e1x
        val v = (dx * qx + dy * qy + dz * qz) * inv
        if (v < 0f || u + v > 1f) return -1f
        return (e2x * qx + e2y * qy + e2z * qz) * inv
    }

    private fun calculateAssemblyBounds(components: List<MeshComponent>): FloatArray {
        val result = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
        components.forEach { component ->
            val bounds = calculateBounds(component.positions)
            for (axis in 0..2) {
                result[axis] = min(result[axis], bounds[axis])
                result[axis + 3] = max(result[axis + 3], bounds[axis + 3])
            }
        }
        return result
    }

    private fun calculateExplodeDirection(bounds: FloatArray, center: FloatArray, index: Int): FloatArray {
        val x = (bounds[0] + bounds[3]) / 2f - center[0]
        val y = (bounds[1] + bounds[4]) / 2f - center[1]
        val z = (bounds[2] + bounds[5]) / 2f - center[2]
        val length = sqrt(x * x + y * y + z * z)
        if (length >= 1e-5f) return floatArrayOf(x * 0.55f, y * 0.55f, z * 0.55f)

        // A component whose centre coincides with the assembly centre still
        // needs a deterministic escape vector; otherwise it never moves.
        val goldenAngle = 2.39996323f
        val yy = 1f - 2f * ((index + 0.5f) / mesh.components.size.coerceAtLeast(1))
        val radius = sqrt((1f - yy * yy).coerceAtLeast(0f))
        val angle = index * goldenAngle
        val fallbackLength = assemblyDiagonal * 0.12f
        return floatArrayOf(kotlin.math.cos(angle) * radius * fallbackLength,
            yy * fallbackLength, kotlin.math.sin(angle) * radius * fallbackLength)
    }

    private fun calculateBounds(vertices: FloatArray): FloatArray {
        val b = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
        var i = 0
        while (i + 2 < vertices.size) {
            for (axis in 0..2) {
                b[axis] = min(b[axis], vertices[i + axis])
                b[axis + 3] = max(b[axis + 3], vertices[i + axis])
            }
            i += 3
        }
        return b
    }

    private fun updateProjection() {
        // Keep the entire assembly in depth range at every zoom level.
        val distance = cameraDistance()
        val radius = safeCameraRadius()
        val near = (distance - radius).coerceAtLeast(0.001f) * 0.5f
        val far = max(near + 1f, distance + radius + 1f)
        val ratio = viewportRatio.coerceAtLeast(0.01f)
        val halfHeight = near / zoom
        Matrix.frustumM(projection, 0, -ratio * halfHeight, ratio * halfHeight, -halfHeight, halfHeight, near, far)
        // Perspective uses w = -z; these offsets translate normalized screen coordinates.
        projection[8] = -panX
        projection[9] = -panY
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        applyBackgroundColor()
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        attachProgram(0)
    }

    fun attachProgram(existing: Int): Int {
        program = if (existing != 0) existing else createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        return program
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        GLES20.glViewport(0, 0, width, height)
        val previousRatio = viewportRatio
        viewportRatio = width.toFloat() / height.coerceAtLeast(1)
        if (width > 0 && height > 0) {
            if (!viewportInitialized) {
                viewportInitialized = true
                fitView()
            } else if (fitOnResize && abs(previousRatio - viewportRatio) > 0.001f) {
                fitView()
            }
        }
        updateProjection()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0 || !viewportInitialized || surfaceWidth <= 0 || surfaceHeight <= 0) return
        // EGL can recreate the drawable. Establish the baseline state on each frame
        // rather than assuming it survived the previous surface.
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES20.glDepthMask(true)
        GLES20.glColorMask(true,true,true,true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LESS)
        GLES20.glDisable(GLES20.GL_BLEND)
        applyBackgroundColor()
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        updateProjection()
        Matrix.setIdentityM(model, 0)
        val orientedModel = FloatArray(16)
        Matrix.multiplyMM(orientedModel, 0, model, 0, orientation, 0)
        System.arraycopy(orientedModel, 0, model, 0, 16)
        Matrix.translateM(model, 0, -focusTarget[0], -focusTarget[1], -focusTarget[2])
        Matrix.setLookAtM(view, 0, 0f, 0f, cameraDistance(), 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
        Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
        hasInverseMvp = Matrix.invertM(inverseMvp, 0, mvp, 0)
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPosition")
        val norm = GLES20.glGetAttribLocation(program, "aNormal")
        val colorLocation = GLES20.glGetUniformLocation(program, "uColor")
        val offsetLocation = GLES20.glGetUniformLocation(program, "uOffset")
        val sectionPlaneLocation = GLES20.glGetUniformLocation(program, "uSectionPlane")
        val sectionEnabledLocation = GLES20.glGetUniformLocation(program, "uSectionEnabled")
        val capHatchLocation = GLES20.glGetUniformLocation(program, "uCapHatch")
        val hatchULocation = GLES20.glGetUniformLocation(program, "uHatchU")
        val hatchVLocation = GLES20.glGetUniformLocation(program, "uHatchV")
        val hatchColorLocation = GLES20.glGetUniformLocation(program, "uHatchColor")
        val hatchBaseColorLocation = GLES20.glGetUniformLocation(program, "uHatchBaseColor")
        val hatchAngleLocation = GLES20.glGetUniformLocation(program, "uHatchAngle")
        val hatchSpacingLocation = GLES20.glGetUniformLocation(program, "uHatchSpacing")
        val hatchPhaseLocation = GLES20.glGetUniformLocation(program, "uHatchPhase")
        val hatchPatternLocation = GLES20.glGetUniformLocation(program, "uHatchPattern")
        val depthBiasLocation = GLES20.glGetUniformLocation(program, "uDepthBias")
        GLES20.glUniform1f(depthBiasLocation, 0f)
        val alphaLocation = GLES20.glGetUniformLocation(program, "uAlpha")
        GLES20.glUniform1f(alphaLocation, 1f)
        val sectionKey = SectionCapCacheKey(sectionPlane, sectionPosition.toBits(), explosionRevision, componentVisibility.contentHashCode())
        val wantsAnalytic = mesh.stepSessionId != 0L && sectionEnabled && sectionGeometryEnabled
        val analytic = if (wantsAnalytic) analyticSection(sectionKey) else {
            if (analyticRequestedKey != null) {
                cancelAnalyticWork()
                analyticRequestedKey = null
                analyticReady = null
            }
            null
        }
        val geometryReady = sectionGeometryEnabled && (!wantsAnalytic || analytic != null)
        if (analytic != null && displayedAnalyticGeneration != analytic.generation) {
            displayedAnalyticGeneration = analytic.generation
            sectionCapCacheKey = null
            sectionCutCacheKey = null
        }
        if (renderSectionLimitKey != sectionKey || !geometryReady) {
            renderSectionLimitKey = sectionKey
            renderSectionLimited = false
        }
        reportSectionSource(when {
            !sectionEnabled || !sectionGeometryEnabled -> ""
            wantsAnalytic && analytic == null -> "Расчёт…"
            renderSectionLimited -> "Лимит"
            analytic != null -> analytic.source
            totalTriangleCount > MAX_SECTION_RENDER_TRIANGLES -> "Лимит"
            else -> "Сетка"
        })
        val plane = sectionPlane.normal
        GLES20.glUniform4f(sectionPlaneLocation, plane.x, plane.y, plane.z, -sectionPosition)
        GLES20.glUniform1f(sectionEnabledLocation, if (sectionEnabled) 1f else 0f)
        GLES20.glUniform1f(capHatchLocation, 0f)
        val hatchU = sectionPlane.u; val hatchV = sectionPlane.v
        GLES20.glUniform3f(hatchULocation,hatchU.x,hatchU.y,hatchU.z)
        GLES20.glUniform3f(hatchVLocation,hatchV.x,hatchV.y,hatchV.z)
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
            val baseColor = componentDisplayColor(index)
            val color = if (isSelected) floatArrayOf(
                (baseColor[0] + 0.28f).coerceAtMost(1f),
                (baseColor[1] + 0.28f).coerceAtMost(1f),
                (baseColor[2] + 0.28f).coerceAtMost(1f)
            ) else baseColor
            GLES20.glUniform3fv(colorLocation, 1, color, 0)
            val shift = componentOffsets[index]
            GLES20.glUniform3f(offsetLocation, shift[0], shift[1], shift[2])
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, part.vertexCount)
        }
        // While the slider is moving, show a translucent plane at the exact
        // clipping coordinate. This is a preview only; it does not create caps.
        if (sectionEnabled && !geometryReady) {
            val planePositions = buildSectionPreviewPlane(sectionAxis, sectionPosition)
            val n = sectionPlane.normal
            val planeNormals = FloatArray(planePositions.size) { index ->
                when (index % 3) { 0 -> n.x; 1 -> n.y; else -> n.z }
            }.toBuffer()
            val planeBuffer = planePositions.toBuffer()
            GLES20.glUniform1f(sectionEnabledLocation, 0f)
            GLES20.glUniform1f(capHatchLocation, 0f)
            GLES20.glUniform3f(offsetLocation, 0f, 0f, 0f)
            GLES20.glUniform3f(colorLocation, 0.18f, 0.62f, 1.0f)
            GLES20.glUniform1f(alphaLocation, 0.24f)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthMask(false)
            planeBuffer.position(0); planeNormals.position(0)
            GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, planeBuffer)
            GLES20.glVertexAttribPointer(norm, 3, GLES20.GL_FLOAT, false, 0, planeNormals)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
            GLES20.glDepthMask(true)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glUniform1f(alphaLocation, 1f)
            GLES20.glUniform1f(sectionEnabledLocation, if (sectionEnabled) 1f else 0f)
        }
        if (sectionEnabled && geometryReady) {
            val cacheKey = sectionKey
            if (cacheKey != sectionCapCacheKey) {
                // Keep the complete cap upload bounded: some Android GPU drivers
                // crash when a large collection of per-part direct buffers is submitted.
                val maxCapFloats = 600_000
                var uploadedCapFloats = 0
                var capLimited = false
                var nextBodyOrdinal = 0
                sectionCapCache = mesh.components.mapIndexed { index, part ->
                    if (!componentVisibility[index]) return@mapIndexed null
                    if (uploadedCapFloats >= maxCapFloats) { capLimited = true; return@mapIndexed null }
                    val analyticPart = analytic?.parts?.get(index)
                    if (analyticPart == null && totalTriangleCount > MAX_SECTION_RENDER_TRIANGLES) return@mapIndexed null
                    val shift = componentOffsets[index]
                    try {
                        // A mesh component may contain several independent solids.
                        // Split its triangle soup by shared edges before building caps,
                        // so nested bodies get independent hatch phase and orientation.
                        val bodies = if (analyticPart != null) listOf(analyticPart[0]) else SectionBodySplitter.split(part.positions)
                        val caps = ArrayList<SectionCapGpu>()
                        for ((bodyIndex, bodyPositions) in bodies.withIndex()) {
                            if (uploadedCapFloats >= maxCapFloats) { capLimited = true; break }
                            val positions = if (analyticPart != null) bodyPositions else buildSectionCap(bodyPositions, shift)
                            if (positions.isEmpty()) continue
                            if (positions.size > maxCapFloats - uploadedCapFloats) { capLimited = true; continue }
                            val normal = sectionPlane.normal
                            val normals = FloatArray(positions.size)
                            for (i in normals.indices step 3) {
                                normals[i] = normal.x; normals[i + 1] = normal.y; normals[i + 2] = normal.z
                            }
                            uploadedCapFloats += positions.size
                            val bodyOrdinal = nextBodyOrdinal++
                            val angles = floatArrayOf(45f, -45f, 0f, 90f)
                            val hatchAngle = angles[bodyOrdinal % angles.size] * (Math.PI.toFloat() / 180f)
                            val hatchSpacing = sectionHatchSpacing((index * 31 + bodyIndex) % 7)
                            val hatchPhase = (bodyOrdinal % 7) / 7f
                            // Largest caps first; small nested caps remain visible even
                            // when independent shells overlap on the same cutting plane.
                            var area = 0.0
                            val u = sectionPlane.u
                            val v = sectionPlane.v
                            fun project(basis: PlaneVector, offset: Int) =
                                basis.dot(positions[offset],positions[offset+1],positions[offset+2])
                            val bounds2d = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
                            for (i in positions.indices step 3) {
                                val pu=project(u,i); val pv=project(v,i)
                                bounds2d[0] = min(bounds2d[0], pu)
                                bounds2d[1] = min(bounds2d[1], pv)
                                bounds2d[2] = max(bounds2d[2], pu)
                                bounds2d[3] = max(bounds2d[3], pv)
                            }
                            for (i in positions.indices step 9) {
                                val ax = (project(u,i+3) - project(u,i)).toDouble()
                                val ay = (project(v,i+3) - project(v,i)).toDouble()
                                val bx = (project(u,i+6) - project(u,i)).toDouble()
                                val by = (project(v,i+6) - project(v,i)).toDouble()
                                area += kotlin.math.abs(ax * by - ay * bx) * 0.5
                            }
                            caps.add(SectionCapGpu(positions.toBuffer(), normals.toBuffer(), positions.size / 3, hatchAngle, hatchSpacing, hatchPhase, area, bounds2d))
                        }
                        caps
                    } catch (_: Throwable) {
                        null
                    }
                }
                orderedSectionCaps = assignSectionHatchSpacing(sectionCapCache.flatMapIndexed { index, caps ->
                    caps.orEmpty().map { index to it }
                }).sortedByDescending { it.second.area }
                sectionCapCacheKey = cacheKey
                if (capLimited) renderSectionLimited = true
            }
            GLES20.glUniform1f(capHatchLocation, 1f)
            GLES20.glUniform3f(offsetLocation, 0f, 0f, 0f)
            GLES20.glUniform3f(hatchBaseColorLocation, 1f, 1f, 1f)
            GLES20.glUniform1i(hatchPatternLocation, hatchPattern)
            // The colour pass tests against the actual clipped model, not against
            // other coplanar caps. Paint smaller regions last, then populate depth.
            GLES20.glDepthMask(false)
            GLES20.glDepthFunc(GLES20.GL_LEQUAL)
            // A small depth bias keeps a valid cap visible on a coplanar mesh face.
            GLES20.glUniform1f(depthBiasLocation, 0.000002f)
            fun drawCap(cap: SectionCapGpu) {
                cap.positions.position(0); cap.normals.position(0)
                GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, cap.positions)
                GLES20.glVertexAttribPointer(norm, 3, GLES20.GL_FLOAT, false, 0, cap.normals)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, cap.vertexCount)
            }
            for ((index, cap) in orderedSectionCaps) {
                val hatchColor = componentDisplayColor(index)
                GLES20.glUniform3fv(hatchColorLocation, 1, hatchColor, 0)
                GLES20.glUniform1f(hatchAngleLocation, hatchManualAngle ?: cap.hatchAngle)
                GLES20.glUniform1f(hatchSpacingLocation, cap.hatchSpacing * hatchPitchScale)
                GLES20.glUniform1f(hatchPhaseLocation, cap.hatchPhase)
                drawCap(cap)
            }
            GLES20.glDepthMask(true)
            GLES20.glColorMask(false, false, false, false)
            for ((_, cap) in orderedSectionCaps) drawCap(cap)
            GLES20.glColorMask(true, true, true, true)
            GLES20.glDepthFunc(GLES20.GL_LESS)
            GLES20.glUniform1f(depthBiasLocation, 0f)
            GLES20.glUniform1f(capHatchLocation, 0f)
        }
        if (maxExplodeShift > 0.001f) {
            explodeLinePositions.position(0)
            var lineVertices = 0
            for ((index, part) in gpuComponents.withIndex()) {
                if (!componentVisibility[index]) continue
                val shift = componentOffsets[index]
                if (shift.all { abs(it) < 0.0001f }) continue
                val centerX = (part.bounds[0] + part.bounds[3]) / 2f
                val centerY = (part.bounds[1] + part.bounds[4]) / 2f
                val centerZ = (part.bounds[2] + part.bounds[5]) / 2f
                explodeLinePositions.put(centerX).put(centerY).put(centerZ)
                explodeLinePositions.put(centerX + shift[0]).put(centerY + shift[1]).put(centerZ + shift[2])
                lineVertices += 2
            }
            if (lineVertices > 0) {
                explodeLinePositions.position(0)
                explodeLineNormals.position(0)
                GLES20.glUniform3f(offsetLocation, 0f, 0f, 0f)
                GLES20.glUniform3f(colorLocation, 0.98f, 0.88f, 0.38f)
                GLES20.glLineWidth(3.5f)
                GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, explodeLinePositions)
                GLES20.glVertexAttribPointer(norm, 3, GLES20.GL_FLOAT, false, 0, explodeLineNormals)
                GLES20.glDrawArrays(GLES20.GL_LINES, 0, lineVertices)
                GLES20.glLineWidth(1f)
            }
        }
        if (sectionEnabled && geometryReady) {
            val cutKey = SectionCutCacheKey(
                sectionPlane,
                sectionPosition.toBits(),
                explosionRevision,
                componentVisibility.contentHashCode()
            )
            if (cutKey != sectionCutCacheKey) {
                sectionCutCacheKey = cutKey
                val componentCuts = ArrayList<SectionCutGpu>()
                var segmentIndex = 0
                for ((componentIndex, part) in mesh.components.withIndex()) {
                    if (!componentVisibility[componentIndex]) continue
                    if (segmentIndex >= MAX_SECTION_CUT_SEGMENTS) { renderSectionLimited = true; break }
                    val analyticPart = analytic?.parts?.get(componentIndex)
                    if (analyticPart != null) {
                        val lines = analyticPart[1]
                        if (lines.size / 6 <= MAX_SECTION_CUT_SEGMENTS - segmentIndex && lines.isNotEmpty()) {
                            componentCuts.add(SectionCutGpu(componentIndex, lines.toBuffer(), lines.size / 3))
                            segmentIndex += lines.size / 6
                        } else if (lines.isNotEmpty()) renderSectionLimited = true
                        continue
                    }
                    if (totalTriangleCount > MAX_SECTION_RENDER_TRIANGLES) continue
                    val cut = ArrayList<Float>()
                    val shift = componentOffsets[componentIndex]
                    val sx = shift[0]
                    val sy = shift[1]
                    val sz = shift[2]
                    val vertices = part.positions
                    var offset = 0
                    while (offset + 8 < vertices.size && segmentIndex < MAX_SECTION_CUT_SEGMENTS) {
                        val ax = vertices[offset] + sx
                        val ay = vertices[offset + 1] + sy
                        val az = vertices[offset + 2] + sz
                        val bx = vertices[offset + 3] + sx
                        val by = vertices[offset + 4] + sy
                        val bz = vertices[offset + 5] + sz
                        val cx = vertices[offset + 6] + sx
                        val cy = vertices[offset + 7] + sy
                        val cz = vertices[offset + 8] + sz
                        fun planeValue(x: Float, y: Float, z: Float): Float =
                            sectionPlane.normal.dot(x,y,z) - sectionPosition
                        val da = planeValue(ax, ay, az)
                        val db = planeValue(bx, by, bz)
                        val dc = planeValue(cx, cy, cz)
                        val hitValues = FloatArray(9)
                        var hitCount = 0
                        val epsilon = 1e-5f
                        fun addHit(x: Float, y: Float, z: Float) {
                            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
                            for (i in 0 until hitCount) {
                                val base = i * 3
                                if (abs(hitValues[base] - x) <= epsilon &&
                                    abs(hitValues[base + 1] - y) <= epsilon &&
                                    abs(hitValues[base + 2] - z) <= epsilon) return
                            }
                            if (hitCount >= 3) return
                            val base = hitCount++ * 3
                            val n = sectionPlane.normal
                            val correction = sectionPosition - n.dot(x,y,z)
                            hitValues[base] = x + n.x*correction
                            hitValues[base + 1] = y + n.y*correction
                            hitValues[base + 2] = z + n.z*correction
                        }
                        fun addIntersection(
                            x1: Float, y1: Float, z1: Float, d1: Float,
                            x2: Float, y2: Float, z2: Float, d2: Float
                        ) {
                            if (abs(d1) <= epsilon) addHit(x1, y1, z1)
                            if ((d1 < -epsilon && d2 > epsilon) || (d1 > epsilon && d2 < -epsilon)) {
                                val t = d1 / (d1 - d2)
                                addHit(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, z1 + (z2 - z1) * t)
                            }
                        }
                        // Ignore fully coplanar triangles, but include plane vertices
                        // and plane edges so closed hole outlines do not disappear.
                        if (abs(da) > epsilon || abs(db) > epsilon || abs(dc) > epsilon) {
                            addIntersection(ax, ay, az, da, bx, by, bz, db)
                            addIntersection(bx, by, bz, db, cx, cy, cz, dc)
                            addIntersection(cx, cy, cz, dc, ax, ay, az, da)
                        }
                        if (hitCount == 2 && segmentIndex < MAX_SECTION_CUT_SEGMENTS) {
                            segmentIndex++
                            for (i in 0 until 6) cut.add(hitValues[i])
                        }
                        offset += 9
                    }
                    if (cut.isNotEmpty()) {
                        componentCuts.add(SectionCutGpu(componentIndex, cut.toFloatArray().toBuffer(), cut.size / 3))
                    }
                }
                val areaByComponent = orderedSectionCaps.groupBy { it.first }.mapValues { (_, caps) -> caps.sumOf { it.second.area } }
                sectionCutCache = componentCuts.sortedByDescending { areaByComponent[it.componentIndex] ?: Double.MAX_VALUE }
                if (renderSectionLimited) reportSectionSource("Лимит")
            }
            if (sectionCutCache.isNotEmpty()) {
                GLES20.glUniform3f(offsetLocation, 0f, 0f, 0f)
                // Unlit solid contours; bypass clipping at the exact plane.
                // A small clip-space bias avoids z-fighting without hiding geometry.
                GLES20.glUniform1f(capHatchLocation, 2f)
                GLES20.glUniform1f(depthBiasLocation, 0.000025f)
                GLES20.glDepthFunc(GLES20.GL_LEQUAL)
                GLES20.glDepthMask(false)
                // Never reuse a potentially shorter normals buffer for line vertices.
                GLES20.glDisableVertexAttribArray(norm)
                GLES20.glVertexAttrib3f(norm, 0f, 0f, 1f)
                GLES20.glLineWidth(2.5f)
                for (cut in sectionCutCache) {
                    // Palette switches recolor existing geometry without rebuilding it.
                    GLES20.glUniform3fv(colorLocation, 1, componentDisplayColor(cut.componentIndex), 0)
                    cut.positions.position(0)
                    GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, cut.positions)
                    GLES20.glDrawArrays(GLES20.GL_LINES, 0, cut.vertexCount)
                }
                GLES20.glLineWidth(1f)
                GLES20.glEnableVertexAttribArray(norm)
                GLES20.glDepthMask(true)
                GLES20.glDepthFunc(GLES20.GL_LESS)
                GLES20.glUniform1f(depthBiasLocation, 0f)
                GLES20.glUniform1f(capHatchLocation, 0f)
            }
        }
        val measurements = measurementPoints
        if (measurements.isNotEmpty()) {
            val lineBuffer = ByteBuffer.allocateDirect(measurements.size * 6 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            val pointBuffer = ByteBuffer.allocateDirect(measurements.size * 3 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            measurements.forEach { point ->
                pointBuffer.put(point[0] / mesh.modelUnitsPerSceneUnit)
                    .put(point[1] / mesh.modelUnitsPerSceneUnit)
                    .put(point[2] / mesh.modelUnitsPerSceneUnit)
            }
            for (i in measurements.indices step 2) {
                if (i + 1 >= measurements.size) break
                val a = measurements[i]; val b = measurements[i + 1]
                lineBuffer.put(a[0] / mesh.modelUnitsPerSceneUnit).put(a[1] / mesh.modelUnitsPerSceneUnit).put(a[2] / mesh.modelUnitsPerSceneUnit)
                lineBuffer.put(b[0] / mesh.modelUnitsPerSceneUnit).put(b[1] / mesh.modelUnitsPerSceneUnit).put(b[2] / mesh.modelUnitsPerSceneUnit)
            }
            lineBuffer.position(0); pointBuffer.position(0)
            GLES20.glUniform3f(offsetLocation, 0f, 0f, 0f)
            GLES20.glUniform3f(colorLocation, 1f, 0.82f, 0.16f)
            GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, lineBuffer)
            val measurementNormals = FloatArray(measurements.size * 3) { index -> if (index % 3 == 2) 1f else 0f }.toBuffer()
            GLES20.glVertexAttribPointer(norm, 3, GLES20.GL_FLOAT, false, 0, measurementNormals)
            GLES20.glLineWidth(4f)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, (measurements.size / 2) * 2)
            GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 0, pointBuffer)
            GLES20.glUniform3f(colorLocation, 1f, 0.22f, 0.12f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uPointSize"), 13f)
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, measurements.size)
        }
        GLES20.glDisableVertexAttribArray(pos)
        GLES20.glDisableVertexAttribArray(norm)
        warmupFrameToken?.let { generation ->
            warmupFrameToken = null
            val error = GLES20.glGetError()
            android.util.Log.i("CADViewFrame", "initial GL frame ${surfaceWidth}x${surfaceHeight}, visible=${componentVisibility.count { it }}, zoom=$zoom, pan=$panX/$panY, inverse=$hasInverseMvp, glError=$error")
            onWarmupFrame?.invoke(generation)
        }
    }

    // Seven distinct patterns around a finer reference pitch.
    private fun sectionHatchSpacing(slot: Int): Float =
        (assemblyDiagonal * (0.016f + (slot - 3) * 0.0012f)).coerceAtLeast(0.007f)

    private fun assignSectionHatchSpacing(caps: List<Pair<Int, SectionCapGpu>>): List<Pair<Int, SectionCapGpu>> {
        // A bounding-box overlap is a conservative adjacency test, including
        // nested parts. Bound the work on unusually fragmented models.
        if (caps.size > 512) return caps
        val assigned = ArrayList<Pair<Int, SectionCapGpu>>(caps.size)
        val slots = ArrayList<Int>(caps.size)
        for ((component, cap) in caps) {
            val conflicts = IntArray(7)
            val a = cap.bounds2d
            val tolerance = sectionHatchSpacing(3) * 0.25f
            for (i in assigned.indices) {
                val b = assigned[i].second.bounds2d
                if (a[0] <= b[2] + tolerance && a[2] >= b[0] - tolerance &&
                    a[1] <= b[3] + tolerance && a[3] >= b[1] - tolerance) {
                    conflicts[slots[i]]++
                }
            }
            val preferred = (0..6).minByOrNull { abs(sectionHatchSpacing(it) - cap.hatchSpacing) } ?: 3
            val slot = (0..6).minByOrNull { conflicts[it] * 100 + abs(it - preferred) } ?: preferred
            assigned.add(component to cap.copy(hatchSpacing = sectionHatchSpacing(slot)))
            slots.add(slot)
        }
        return assigned
    }

    private fun buildSectionCap(body: FloatArray, shift: FloatArray): FloatArray {
        // Preserve the established X/Y/Z path. For arbitrary orientation rotate
        // into an orthonormal local frame and reuse the proven hole-aware tessellator.
        if (sectionAxis != 3) return SectionCapBuilder.build(body, sectionAxis, sectionPosition, shift[0], shift[1], shift[2])
        val plane = sectionPlane
        val local = FloatArray(body.size)
        for (i in body.indices step 3) {
            val x=body[i]+shift[0]; val y=body[i+1]+shift[1]; val z=body[i+2]+shift[2]
            local[i]=plane.u.dot(x,y,z); local[i+1]=plane.v.dot(x,y,z); local[i+2]=plane.normal.dot(x,y,z)
        }
        val cap = SectionCapBuilder.build(local, 2, sectionPosition, 0f,0f,0f)
        for (i in cap.indices step 3) {
            val u=cap[i]; val v=cap[i+1]
            cap[i]=plane.normal.x*sectionPosition+plane.u.x*u+plane.v.x*v
            cap[i+1]=plane.normal.y*sectionPosition+plane.u.y*u+plane.v.y*v
            cap[i+2]=plane.normal.z*sectionPosition+plane.u.z*u+plane.v.z*v
        }
        return cap
    }

    private fun buildSectionPreviewPlane(axis: Int, position: Float): FloatArray {
        if (axis == 3) {
            val plane=sectionPlane
            val half=assemblyDiagonal*0.65f + maxExplodeShift + 0.05f
            val a=plane.point(-half,-half,position); val b=plane.point(half,-half,position)
            val c=plane.point(half,half,position); val d=plane.point(-half,half,position)
            return a+b+c+a+c+d
        }
        val dx = (assemblyBounds[3] - assemblyBounds[0]).coerceAtLeast(0.1f)
        val dy = (assemblyBounds[4] - assemblyBounds[1]).coerceAtLeast(0.1f)
        val dz = (assemblyBounds[5] - assemblyBounds[2]).coerceAtLeast(0.1f)
        val margin = sqrt(dx * dx + dy * dy + dz * dz) * 0.08f + 0.05f
        val x0 = assemblyBounds[0] - margin; val x1 = assemblyBounds[3] + margin
        val y0 = assemblyBounds[1] - margin; val y1 = assemblyBounds[4] + margin
        val z0 = assemblyBounds[2] - margin; val z1 = assemblyBounds[5] + margin
        val v = when (axis) {
            1 -> floatArrayOf(x0,position,z0, x1,position,z0, x1,position,z1,
                x0,position,z0, x1,position,z1, x0,position,z1)
            2 -> floatArrayOf(x0,y0,position, x1,y0,position, x1,y1,position,
                x0,y0,position, x1,y1,position, x0,y1,position)
            else -> floatArrayOf(position,y0,z0, position,y1,z0, position,y1,z1,
                position,y0,z0, position,y1,z1, position,y0,z1)
        }
        return v
    }

    private fun applyBackgroundColor() {
        val color = backgroundColor
        GLES20.glClearColor(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f, Color.alpha(color) / 255f)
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
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
        }
    }

    private fun compile(type: Int, source: String): Int =
        GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, source)
            GLES20.glCompileShader(it)
        }

    companion object {
        private val sectionExecutor = Executors.newSingleThreadExecutor { task -> Thread(task, "CADView-BRep-section").apply { isDaemon = true } }
        // Section tessellation and line extraction allocate CPU-side contour data.
        // Above this aggregate budget, keep shader clipping active but skip cap/line overlays.
        private const val MAX_SECTION_RENDER_TRIANGLES = 500_000
        private const val MAX_SECTION_CUT_SEGMENTS = 80_000
        private const val VERTEX_SHADER = """
            uniform mat4 uMvp;
            uniform mat4 uModel;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            uniform vec3 uOffset;
            uniform float uPointSize;
            uniform float uDepthBias;
            varying float vLight;
            varying vec3 vModelPosition;
            void main() {
                vec3 n = normalize(mat3(uModel) * aNormal);
                vec3 light = normalize(vec3(-0.4, 0.7, 1.0));
                vLight = 0.35 + 0.65 * max(dot(n, light), 0.0);
                vModelPosition = aPosition + uOffset;
                gl_Position = uMvp * vec4(vModelPosition, 1.0);
                gl_Position.z -= uDepthBias * gl_Position.w;
                gl_PointSize = uPointSize;
            }
        """
        private const val FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform vec3 uColor;
            uniform vec4 uSectionPlane;
            uniform float uSectionEnabled;
            uniform float uCapHatch;
            uniform vec3 uHatchU;
            uniform vec3 uHatchV;
            uniform vec3 uHatchColor;
            uniform vec3 uHatchBaseColor;
            uniform float uHatchAngle;
            uniform float uHatchSpacing;
            uniform float uHatchPhase;
            uniform int uHatchPattern;
            uniform float uAlpha;
            varying float vLight;
            varying vec3 vModelPosition;
            void main() {
                if (uCapHatch < 0.5 && uSectionEnabled > 0.5 && dot(vec4(vModelPosition, 1.0), uSectionPlane) > 0.0) discard;
                if (uCapHatch > 1.5) {
                    gl_FragColor = vec4(uColor, 1.0);
                } else if (uCapHatch > 0.5) {
                    vec2 hatchPoint = vec2(dot(vModelPosition,uHatchU), dot(vModelPosition,uHatchV));
                    float pitch = max(uHatchSpacing, 0.001);
                    vec2 hatchDirection = vec2(cos(uHatchAngle), sin(uHatchAngle));
                    float hatchProjection = dot(hatchPoint, hatchDirection);
                    float hatchPhase = fract(hatchProjection / pitch + uHatchPhase);
                    float hatchDistance = min(hatchPhase, 1.0 - hatchPhase);
                    if (uHatchPattern == 1) {
                        float crossProjection = dot(hatchPoint, vec2(-hatchDirection.y, hatchDirection.x));
                        float crossPhase = fract(crossProjection / pitch + uHatchPhase);
                        hatchDistance = min(hatchDistance, min(crossPhase, 1.0 - crossPhase));
                    }
                    vec3 hatchColor = uHatchPattern != 2 && hatchDistance < 0.038 ? uHatchColor : uHatchBaseColor;
                    gl_FragColor = vec4(hatchColor, 1.0);
                } else {
                    gl_FragColor = vec4(uColor * vLight, uAlpha);
                }
            }
        """
    }
}
