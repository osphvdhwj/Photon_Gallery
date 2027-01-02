package com.inferno.gallery.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.net.Uri
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.inferno.gallery.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@Composable
fun PhotoSphereViewerDialog(
    uri: Uri,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val viewerTitle = stringResource(R.string.photo_sphere_viewer_title)
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember(uri) { mutableStateOf(false) }
    var rendererFailed by remember(uri) { mutableStateOf(false) }
    var glView by remember(uri) { mutableStateOf<PhotoSphereGLView?>(null) }

    LaunchedEffect(uri) {
        val decoded = withContext(Dispatchers.IO) {
            try {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxDimension = maxOf(info.size.width, info.size.height)
                    val sample = ((maxDimension + 4095) / 4096).coerceAtLeast(1)
                    decoder.setTargetSampleSize(sample)
                    decoder.isMutableRequired = false
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        bitmap = decoded
        loadFailed = decoded == null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black,
            shape = androidx.compose.ui.graphics.RectangleShape
        ) {
            Box(Modifier.fillMaxSize()) {
                val image = bitmap
                if (image != null) {
                    AndroidView(
                        factory = { viewContext -> PhotoSphereGLView(viewContext) { rendererFailed = true }.also { view ->
                            glView = view
                            view.setBitmap(image)
                        } },
                        update = { view ->
                            glView = view
                            view.setBitmap(image)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics {
                                contentDescription = viewerTitle
                            }
                    )
                    if (rendererFailed) {
                        Text(
                            text = stringResource(R.string.photo_sphere_load_failed),
                            color = Color.White,
                            modifier = Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.72f), CircleShape).padding(20.dp)
                        )
                    }
                } else if (!loadFailed) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = Color.White
                    )
                } else {
                    Text(
                        text = stringResource(R.string.photo_sphere_load_failed),
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(start = 12.dp, top = 8.dp, end = 12.dp)
                        .background(Color.Black.copy(alpha = 0.48f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_arrow_back),
                            contentDescription = stringResource(R.string.action_close),
                            tint = Color.White
                        )
                    }
                    Text(
                        text = stringResource(R.string.photo_sphere_viewer_title),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Text(
                    text = stringResource(R.string.photo_sphere_gesture_hint),
                    color = Color.White.copy(alpha = 0.78f),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp)
                        .background(Color.Black.copy(alpha = 0.48f), CircleShape)
                        .padding(horizontal = 16.dp, vertical = 9.dp)
                )
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(glView, lifecycleOwner) {
        val view = glView
        if (view != null) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> view.onResume()
                    Lifecycle.Event.ON_PAUSE -> view.onPause()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                view.onResume()
            }
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                view.onPause()
            }
        } else {
            onDispose { }
        }
    }
}

private class PhotoSphereGLView(context: Context, onRendererError: () -> Unit) : GLSurfaceView(context) {
    private val sphereRenderer = PhotoSphereRenderer { post { onRendererError() } }
    private var previousX = 0f
    private var previousY = 0f
    private var previousPinchDistance = 0f

    init {
        setEGLContextClientVersion(2)
        setRenderer(sphereRenderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        preserveEGLContextOnPause = true
    }

    fun setBitmap(bitmap: Bitmap) {
        if (sphereRenderer.currentBitmap === bitmap) return
        sphereRenderer.currentBitmap = bitmap
        queueEvent { sphereRenderer.uploadTexture() }
        requestRender()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                previousX = event.x
                previousY = event.y
                previousPinchDistance = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                previousPinchDistance = pointerDistance(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val distance = pointerDistance(event)
                    if (previousPinchDistance > 0f && distance > 0f) {
                        sphereRenderer.adjustFieldOfView(previousPinchDistance / distance)
                        requestRender()
                    }
                    previousPinchDistance = distance
                } else {
                    val dx = event.x - previousX
                    val dy = event.y - previousY
                    sphereRenderer.drag(dx, dy)
                    requestRender()
                }
                previousX = event.x
                previousY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                previousPinchDistance = 0f
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun pointerDistance(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        val dx = event.getX(0) - event.getX(1)
        val dy = event.getY(0) - event.getY(1)
        return sqrt(dx * dx + dy * dy)
    }
}

private class PhotoSphereRenderer(private val onRendererError: () -> Unit) : GLSurfaceView.Renderer {
    @Volatile var currentBitmap: Bitmap? = null
    private var uploadedBitmap: Bitmap? = null
    private var textureId = 0
    private var program = 0
    private var vertexBuffer: FloatBuffer
    private var textureBuffer: FloatBuffer
    private var indexBuffer: ShortBuffer
    private var indexCount = 0
    private val projection = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private var positionHandle = 0
    private var texCoordHandle = 0
    private var mvpHandle = 0
    private var samplerHandle = 0
    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    @Volatile private var fieldOfView = 72f
    private var surfaceRatio = 1f

    init {
        val mesh = buildSphereMesh(72, 48)
        vertexBuffer = directFloatBuffer(mesh.first)
        textureBuffer = directFloatBuffer(mesh.second)
        indexBuffer = directShortBuffer(mesh.third)
        indexCount = mesh.third.size
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program == 0) {
            onRendererError()
            return
        }
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        texCoordHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
        mvpHandle = GLES20.glGetUniformLocation(program, "uMvp")
        samplerHandle = GLES20.glGetUniformLocation(program, "uTexture")
        textureId = 0
        uploadedBitmap = null
        uploadTexture()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        val safeWidth = width.coerceAtLeast(1)
        val safeHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, safeWidth, safeHeight)
        surfaceRatio = safeWidth.toFloat() / safeHeight
        updateProjection()
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (textureId == 0 || program == 0) return
        updateProjection()
        android.opengl.Matrix.setIdentityM(model, 0)
        android.opengl.Matrix.rotateM(model, 0, pitch, 1f, 0f, 0f)
        android.opengl.Matrix.rotateM(model, 0, yaw, 0f, 1f, 0f)
        android.opengl.Matrix.multiplyMM(mvp, 0, projection, 0, model, 0)

        GLES20.glUseProgram(program)
        vertexBuffer.position(0)
        textureBuffer.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 0, textureBuffer)
        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(samplerHandle, 0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indexBuffer)
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(texCoordHandle)
    }

    fun drag(dx: Float, dy: Float) {
        yaw = (yaw + dx * 0.22f) % 360f
        pitch = (pitch + dy * 0.22f).coerceIn(-85f, 85f)
    }

    fun adjustFieldOfView(factor: Float) {
        fieldOfView = (fieldOfView * factor).coerceIn(28f, 100f)
    }

    private fun updateProjection() {
        val near = 0.05f
        val top = (near * kotlin.math.tan(Math.toRadians(fieldOfView.toDouble() / 2.0))).toFloat()
        val right = top * surfaceRatio
        android.opengl.Matrix.frustumM(projection, 0, -right, right, -top, top, near, 20f)
    }

    fun uploadTexture() {
        val bitmap = currentBitmap ?: return
        if (textureId != 0 && uploadedBitmap === bitmap) return
        if (textureId == 0) {
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            if (textureId == 0) {
                onRendererError()
                return
            }
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        try {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            uploadedBitmap = bitmap
        } catch (_: RuntimeException) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
            uploadedBitmap = null
            onRendererError()
        }
    }

    private fun createProgram(vertex: String, fragment: String): Int {
        val vertexId = compileShader(GLES20.GL_VERTEX_SHADER, vertex)
        if (vertexId == 0) return 0
        val fragmentId = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment)
        if (fragmentId == 0) {
            GLES20.glDeleteShader(vertexId)
            return 0
        }
        val candidate = GLES20.glCreateProgram()
        GLES20.glAttachShader(candidate, vertexId)
        GLES20.glAttachShader(candidate, fragmentId)
        GLES20.glLinkProgram(candidate)
        val status = IntArray(1)
        GLES20.glGetProgramiv(candidate, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertexId)
        GLES20.glDeleteShader(fragmentId)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(candidate)
            return 0
        }
        return candidate
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun buildSphereMesh(slices: Int, stacks: Int): Triple<FloatArray, FloatArray, ShortArray> {
        val vertices = FloatArray((slices + 1) * (stacks + 1) * 3)
        val uvs = FloatArray((slices + 1) * (stacks + 1) * 2)
        val indices = ShortArray(slices * stacks * 6)
        var vertex = 0
        var uv = 0
        for (stack in 0..stacks) {
            val v = stack.toFloat() / stacks
            val latitude = (0.5f - v) * Math.PI.toFloat()
            val ring = cos(latitude)
            val y = sin(latitude)
            for (slice in 0..slices) {
                val u = slice.toFloat() / slices
                val longitude = (u - 0.5f) * (2f * Math.PI.toFloat())
                vertices[vertex++] = ring * sin(longitude)
                vertices[vertex++] = y
                vertices[vertex++] = -ring * cos(longitude)
                uvs[uv++] = u
                uvs[uv++] = v
            }
        }
        var index = 0
        for (stack in 0 until stacks) {
            for (slice in 0 until slices) {
                val first = (stack * (slices + 1) + slice).toShort()
                val second = (first.toInt() + slices + 1).toShort()
                indices[index++] = first
                indices[index++] = second
                indices[index++] = (first.toInt() + 1).toShort()
                indices[index++] = (first.toInt() + 1).toShort()
                indices[index++] = second
                indices[index++] = (second.toInt() + 1).toShort()
            }
        }
        return Triple(vertices, uvs, indices)
    }

    private fun directFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }

    private fun directShortBuffer(values: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(values.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
            put(values)
            position(0)
        }

    companion object {
        private const val VERTEX_SHADER = """
            uniform mat4 uMvp;
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvp * aPosition;
                vTexCoord = aTexCoord;
            }
        """
        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
