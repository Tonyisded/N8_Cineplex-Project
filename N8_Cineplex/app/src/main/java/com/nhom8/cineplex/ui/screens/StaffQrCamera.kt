package com.nhom8.cineplex.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun StaffQrCamera(onRead: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var error by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) {
        Text("Cho phép dùng camera để quét mã QR trên vé.")
        Button({ permission.launch(Manifest.permission.CAMERA) }) { Text("Cho phép camera") }
        return
    }

    val callback by rememberUpdatedState(onRead)
    val previewView = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxWidth().height(280.dp))
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    DisposableEffect(lifecycle, previewView) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val handled = AtomicBoolean(false)
        val provider = ProcessCameraProvider.getInstance(context)
        var bound: ProcessCameraProvider? = null
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val reader = QRCodeReader()
        analysis.setAnalyzer(executor) { image ->
            try {
                if (!handled.get()) {
                    val result = qrText(image, reader)
                    if (result != null && handled.compareAndSet(false, true)) main.execute { callback(result) }
                }
            } finally {
                image.close()
            }
        }
        provider.addListener({
            if (!executor.isShutdown) {
                runCatching {
                    bound = provider.get()
                    preview.setSurfaceProvider(previewView.surfaceProvider)
                    bound?.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }.onFailure { error = "Không mở được camera sau. Hãy kiểm tra quyền và thử lại." }
            }
        }, main)
        onDispose {
            handled.set(true)
            analysis.clearAnalyzer()
            bound?.unbind(preview, analysis)
            executor.shutdown()
        }
    }
}

private fun qrText(image: ImageProxy, reader: QRCodeReader): String? {
    val y = image.planes.firstOrNull() ?: return null
    val buffer = y.buffer
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0 || y.pixelStride != 1) return null
    val bytes = ByteArray(width * height)
    val offset = buffer.position()
    for (row in 0 until height) {
        val rowStart = offset + row * y.rowStride
        if (rowStart + width > buffer.limit()) return null
        buffer.position(rowStart)
        buffer.get(bytes, row * width, width)
    }
    val source = PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false)
    return try {
        reader.decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: ReaderException) {
        null
    } finally {
        reader.reset()
    }
}
