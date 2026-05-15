package com.fovrinteractive.metaglassestest

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.meta.wearable.dat.camera.StreamSession
import com.meta.wearable.dat.camera.startStreamSession
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamSessionState
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var frameStatusText: TextView
    private lateinit var previewImage: ImageView
    private var streamSession: StreamSession? = null
    private val streamScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var previewBitmap: Bitmap? = null
    private var previewPixels: IntArray? = null
    private var previewFrameCount: Long = 0

    private var permissionContinuation: CancellableContinuation<PermissionStatus>? = null
    private val permissionMutex = Mutex()
    private var isRegistered: Boolean = false

    private val requestBtConnect = 1001

    private val permissionsResultLauncher =
        registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
            permissionContinuation?.resume(result)
            permissionContinuation = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.txtStatus)
        frameStatusText = findViewById(R.id.txtFrameStatus)
        previewImage = findViewById(R.id.imgPreview)
        val btnRegister = findViewById<Button>(R.id.btnRegister)
        val btnUnregister = findViewById<Button>(R.id.btnUnregister)
        val btnStartStream = findViewById<Button>(R.id.btnStartStream)
        val btnStopStream = findViewById<Button>(R.id.btnStopStream)
        val btnCapturePhoto = findViewById<Button>(R.id.btnCapturePhoto)

        ensureBluetoothPermission()

        Wearables.initialize(this)
        statusText.text = "Status: Wearables initialized"

        lifecycleScope.launch {
            Wearables.registrationState.collect { state ->
                isRegistered = state.toString().contains("REGISTERED", ignoreCase = true)
                runOnUiThread {
                    statusText.text = "Status: registration = $state"
                }
            }
        }

        lifecycleScope.launch {
            Wearables.devices.collect { devices ->
                val list = devices.toList()
                println("Wearables devices: ${list.joinToString { it.toString() }}")
            }
        }

        btnRegister.setOnClickListener {
            Wearables.startRegistration(this)
            Toast.makeText(this, "Starting registration...", Toast.LENGTH_SHORT).show()
        }

        btnUnregister.setOnClickListener {
            Wearables.startUnregistration(this)
            Toast.makeText(this, "Starting unregistration...", Toast.LENGTH_SHORT).show()
        }

        btnStartStream.setOnClickListener {
            if (!isRegistered) {
                Toast.makeText(
                    this,
                    "Please register with Meta AI before starting the stream.",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                startStreaming()
            }
        }

        btnStopStream.setOnClickListener {
            stopStream()
        }

        btnCapturePhoto.setOnClickListener {
            capturePhoto()
        }
    }

    private fun ensureBluetoothPermission() {
        val hasPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPermission) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT),
                requestBtConnect
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == requestBtConnect) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED

            if (!granted) {
                Toast.makeText(
                    this,
                    "Bluetooth permission is required to talk to the glasses.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private suspend fun requestWearablesPermission(permission: Permission): PermissionStatus {
        return permissionMutex.withLock {
            suspendCancellableCoroutine { continuation ->
                permissionContinuation = continuation
                continuation.invokeOnCancellation { permissionContinuation = null }
                permissionsResultLauncher.launch(permission)
            }
        }
    }

    private fun startStreaming() {
        streamScope.launch {
            streamSession?.close()
            clearPreview()

            var permissionStatus = Wearables.checkPermissionStatus(Permission.CAMERA)
            if (permissionStatus != PermissionStatus.Granted) {
                permissionStatus = requestWearablesPermission(Permission.CAMERA)
            }

            if (permissionStatus != PermissionStatus.Granted) {
                Toast.makeText(
                    this@MainActivity,
                    "Camera permission denied",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val session = Wearables.startStreamSession(
                context = this@MainActivity,
                deviceSelector = AutoDeviceSelector(),
                streamConfiguration = StreamConfiguration(
                    videoQuality = VideoQuality.MEDIUM,
                    frameRate = 24
                )
            )

            streamSession = session
            statusText.text = "Stream: Starting..."
            frameStatusText.text = "Frame: waiting"

            launch(Dispatchers.Default) {
                session.videoStream.collect { frame ->
                    if (!isActive) return@collect
                    val renderedFrame = frame.toBitmap() ?: run {
                        runOnUiThread {
                            frameStatusText.text =
                                "Unsupported frame: ${frame.width}x${frame.height}, ${frame.buffer.duplicate().apply { rewind() }.remaining()} bytes"
                        }
                        return@collect
                    }
                    previewFrameCount += 1
                    runOnUiThread {
                        previewImage.setImageBitmap(renderedFrame.bitmap)
                        frameStatusText.text =
                            "Preview: ${frame.width}x${frame.height}, ${renderedFrame.format}, frame $previewFrameCount"
                    }
                }
            }

            launch {
                session.state.collect { state ->
                    updateStreamUi(state)
                    if (state == StreamSessionState.STOPPED ||
                        state == StreamSessionState.CLOSED
                    ) {
                        stopStream()
                    }
                }
            }
        }
    }

    private fun capturePhoto() {
        val session = streamSession
        if (session == null) {
            Toast.makeText(this, "Start the stream first", Toast.LENGTH_SHORT).show()
            return
        }

        streamScope.launch {
            runCatching { session.capturePhoto() }
                .onSuccess { result ->
                    result
                        .onSuccess { photoData ->
                            sharePhoto(photoData)
                        }
                        .onFailure { error ->
                            showToast(
                                "Capture failed: ${error.message ?: error::class.java.simpleName}"
                            )
                        }
                }
                .onFailure { error ->
                    showToast("Capture failed: ${error.message ?: error::class.java.simpleName}")
                }
        }
    }

    private fun VideoFrame.toBitmap(): RenderedFrame? {
        val width = width
        val height = height
        val ySize = width * height
        val uvPlaneSize = ySize / 4
        val i420Size = ySize + (uvPlaneSize * 2)
        val rgbaSize = ySize * 4
        val source = buffer.duplicate().apply { rewind() }
        val remaining = source.remaining()

        val pixels = if (previewPixels?.size == ySize) {
            previewPixels!!
        } else {
            IntArray(ySize).also { previewPixels = it }
        }

        val bitmap = if (
            previewBitmap?.width == width &&
            previewBitmap?.height == height
        ) {
            previewBitmap!!
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                previewBitmap = it
            }
        }

        return when {
            remaining >= rgbaSize -> {
                fillArgbFromRgba(source, width, height, pixels)
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                RenderedFrame(bitmap, "RGBA")
            }
            remaining >= i420Size -> {
                fillArgbFromI420(source, width, height, pixels)
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                RenderedFrame(bitmap, "I420")
            }
            else -> null
        }
    }

    private fun updateStreamUi(state: StreamSessionState) {
        runOnUiThread {
            statusText.text = "Stream state: $state"
        }
    }

    private fun fillArgbFromI420(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        outPixels: IntArray
    ) {
        val frameSize = width * height
        val uPlaneOffset = frameSize
        val vPlaneOffset = frameSize + (frameSize / 4)

        for (y in 0 until height) {
            val rowOffset = y * width
            val uvRowOffset = (y / 2) * (width / 2)
            for (x in 0 until width) {
                val yValue = (buffer.get(rowOffset + x).toInt() and 0xFF) - 16
                val uvIndex = uvRowOffset + (x / 2)
                val uValue = (buffer.get(uPlaneOffset + uvIndex).toInt() and 0xFF) - 128
                val vValue = (buffer.get(vPlaneOffset + uvIndex).toInt() and 0xFF) - 128

                val scaledY = 1.164f * yValue.coerceAtLeast(0)
                val r = (scaledY + 1.596f * vValue).toInt().coerceIn(0, 255)
                val g = (scaledY - 0.392f * uValue - 0.813f * vValue).toInt().coerceIn(0, 255)
                val b = (scaledY + 2.017f * uValue).toInt().coerceIn(0, 255)

                outPixels[rowOffset + x] =
                    (0xFF shl 24) or
                        (r shl 16) or
                        (g shl 8) or
                        b
            }
        }
    }

    private fun fillArgbFromRgba(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        outPixels: IntArray
    ) {
        val pixelCount = width * height
        for (index in 0 until pixelCount) {
            val r = buffer.get(index * 4).toInt() and 0xFF
            val g = buffer.get(index * 4 + 1).toInt() and 0xFF
            val b = buffer.get(index * 4 + 2).toInt() and 0xFF
            val a = buffer.get(index * 4 + 3).toInt() and 0xFF
            outPixels[index] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun clearPreview() {
        previewImage.setImageDrawable(null)
        previewBitmap = null
        previewPixels = null
        previewFrameCount = 0
        frameStatusText.text = "Frame: waiting"
    }

    private fun sharePhoto(photoData: PhotoData) {
        val sharedFile = when (photoData) {
            is PhotoData.Bitmap -> writeBitmapPhoto(photoData.bitmap)
            is PhotoData.HEIC -> writeHeicPhoto(photoData.data)
            else -> null
        }

        if (sharedFile == null) {
            showToast("Capture failed: unsupported photo format")
            return
        }

        val uri = FileProvider.getUriForFile(
            this,
            "${applicationContext.packageName}.fileprovider",
            sharedFile
        )

        val mimeType = if (sharedFile.extension.equals("heic", ignoreCase = true)) {
            "image/heic"
        } else {
            "image/jpeg"
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        startActivity(Intent.createChooser(shareIntent, "Share photo"))
        showToast("Photo captured")
    }

    private fun writeBitmapPhoto(bitmap: Bitmap): File? {
        val outputFile = createSharedPhotoFile("jpg")
        return runCatching {
            FileOutputStream(outputFile).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }
            outputFile
        }.getOrNull()
    }

    private fun writeHeicPhoto(buffer: ByteBuffer): File? {
        val outputFile = createSharedPhotoFile("heic")
        return runCatching {
            val source = buffer.duplicate().apply { rewind() }
            val bytes = ByteArray(source.remaining())
            source.get(bytes)
            outputFile.writeBytes(bytes)
            outputFile
        }.getOrNull()
    }

    private fun createSharedPhotoFile(extension: String): File {
        val directory = File(cacheDir, "shared_photos").apply { mkdirs() }
        return File(directory, "meta_photo_${System.currentTimeMillis()}.$extension")
    }

    private fun showToast(message: String) {
        runOnUiThread {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopStream() {
        streamScope.launch {
            streamSession?.close()
            streamSession = null
            runOnUiThread {
                clearPreview()
                statusText.text = "Stream stopped"
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        streamScope.cancel()
        streamSession?.close()
    }

    private data class RenderedFrame(
        val bitmap: Bitmap,
        val format: String
    )
}
