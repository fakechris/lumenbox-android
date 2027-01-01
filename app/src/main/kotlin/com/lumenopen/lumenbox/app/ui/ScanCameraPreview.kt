package com.lumenopen.lumenbox.app.ui

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumenopen.lumenbox.pairing.PairingQrDecoder
import com.lumenopen.lumenbox.pairing.QrScanOutcome
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** The camera, as large as the screen, reading every QR code it sees on the phone itself (CameraX, offline). */
@Composable
internal fun ScanCameraPreview(onRead: (QrScanOutcome) -> Unit, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val read by rememberUpdatedState(onRead)
    val unavailable by rememberUpdatedState(onUnavailable)
    val preview = remember {
        // Drawn with the rest of the page: the frame and the buttons stand over it.
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    DisposableEffect(lifecycleOwner) {
        val reader = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        var gone = false
        val provider = ProcessCameraProvider.getInstance(context)
        provider.addListener({
            // Left before the camera was ready: it is not turned on at all.
            if (gone) return@addListener
            runCatching {
                provider.get().look(lifecycleOwner, preview, reader) { outcome -> main.execute { read(outcome) } }
            }.onFailure { unavailable() }
        }, main)
        onDispose {
            gone = true
            if (provider.isDone) runCatching { provider.get().unbindAll() }
            reader.shutdown()
        }
    }
    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
}

private fun ProcessCameraProvider.look(
    lifecycleOwner: LifecycleOwner,
    view: PreviewView,
    reader: ExecutorService,
    onRead: (QrScanOutcome) -> Unit,
) {
    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
    val analysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
        .also { it.setAnalyzer(reader) { frame -> frame.use { codeIn(it) }?.let(onRead) } }
    // A tablet or a computer may have a camera on its front only.
    val camera = CameraSelector.DEFAULT_BACK_CAMERA.takeIf(this::hasCamera) ?: CameraSelector.DEFAULT_FRONT_CAMERA
    unbindAll()
    bindToLifecycle(lifecycleOwner, camera, preview, analysis)
}

private fun codeIn(frame: ImageProxy): QrScanOutcome? {
    val plane = frame.planes.firstOrNull() ?: return null
    val bytes = ByteArray(plane.buffer.remaining())
    plane.buffer.get(bytes)
    return PairingQrDecoder.decodeYPlane(
        yPlane = bytes, width = frame.width, height = frame.height, rowStride = plane.rowStride,
    ).takeIf { it != QrScanOutcome.NoQrFound }
}
