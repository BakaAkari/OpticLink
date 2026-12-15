package io.github.bakaakari.opticlink.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.components.TelemetryChip
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.design.theme.OpticLinkTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-lean, 100% offline QR scanner built on CameraX + ZXing QRCodeReader.
 * Zero GMS / Play Services dependency so it works reliably on ColorOS and global Android devices.
 */
class QrScannerActivity : ComponentActivity() {

    private val hasCameraPerm = mutableStateOf(false)
    private val handled = AtomicBoolean(false)

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            hasCameraPerm.value = true
        } else {
            Toast.makeText(this, R.string.optic_qr_camera_permission, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )

        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasCameraPerm.value = granted
        if (!granted) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            val ready by hasCameraPerm
            OpticLinkTheme(brand = CameraBrand.LUMIX) {
                QrScannerScreen(
                    cameraReady = ready,
                    onClose = { finish() },
                    onQrDecoded = { raw ->
                        if (handled.compareAndSet(false, true)) {
                            setResult(RESULT_OK, Intent().putExtra(EXTRA_QR_RAW, raw))
                            finish()
                        }
                    },
                )
            }
        }
    }

    companion object {
        const val EXTRA_QR_RAW = "optic_qr_raw"
    }
}

@Composable
private fun QrScannerScreen(
    cameraReady: Boolean,
    onClose: () -> Unit,
    onQrDecoded: (String) -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current

    var torchOn by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val reader = remember { QRCodeReader() }
    val hints = remember {
        mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            analyzerExecutor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (cameraReady) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val future = ProcessCameraProvider.getInstance(ctx)
                    future.addListener({
                        val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val resSelector = ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    android.util.Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                ),
                            )
                            .build()
                        val analysis = ImageAnalysis.Builder()
                            .setResolutionSelector(resSelector)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(analyzerExecutor) { image ->
                            decodeQrFromImage(image, reader, hints)?.let { text ->
                                view.post {
                                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    onQrDecoded(text)
                                }
                            }
                            image.close()
                        }
                        runCatching {
                            provider.unbindAll()
                            val cam = provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis,
                            )
                            boundCamera = cam
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                },
            )
        }

        // Precision optical viewfinder reticle
        Canvas(modifier = Modifier.fillMaxSize()) {
            val side = size.minDimension * 0.64f
            val left = (size.width - side) / 2f
            val top = (size.height - side) / 2f
            val right = left + side
            val bottom = top + side
            val corner = 28.dp.toPx()
            val strokeW = 3.dp.toPx()
            val accent = OpticColors.CrimsonBright

            // Subtle dark vignette outside reticle
            val mask = Color.Black.copy(alpha = 0.48f)
            drawRect(mask, topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(size.width, top))
            drawRect(mask, topLeft = Offset(0f, bottom), size = androidx.compose.ui.geometry.Size(size.width, size.height - bottom))
            drawRect(mask, topLeft = Offset(0f, top), size = androidx.compose.ui.geometry.Size(left, side))
            drawRect(mask, topLeft = Offset(right, top), size = androidx.compose.ui.geometry.Size(size.width - right, side))

            // 4 corner brackets
            drawLine(accent, Offset(left, top + corner), Offset(left, top), strokeW, StrokeCap.Round)
            drawLine(accent, Offset(left, top), Offset(left + corner, top), strokeW, StrokeCap.Round)

            drawLine(accent, Offset(right - corner, top), Offset(right, top), strokeW, StrokeCap.Round)
            drawLine(accent, Offset(right, top), Offset(right, top + corner), strokeW, StrokeCap.Round)

            drawLine(accent, Offset(left, bottom - corner), Offset(left, bottom), strokeW, StrokeCap.Round)
            drawLine(accent, Offset(left, bottom), Offset(left + corner, bottom), strokeW, StrokeCap.Round)

            drawLine(accent, Offset(right - corner, bottom), Offset(right, bottom), strokeW, StrokeCap.Round)
            drawLine(accent, Offset(right, bottom), Offset(right, bottom - corner), strokeW, StrokeCap.Round)
        }

        // Minimal top controls (Back + QR badge + Torch)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TactileSurface(
                onClick = onClose,
                cornerRadius = 14.dp,
                backgroundColor = Color.Black.copy(alpha = 0.55f),
                borderColor = OpticColors.BorderBright,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(OpticIcons.Back, null, tint = OpticColors.TextPrimary, modifier = Modifier.size(18.dp))
            }

            TelemetryChip(
                text = stringResource(R.string.optic_qr_badge),
                color = OpticColors.CrimsonBright,
            )

            TactileSurface(
                onClick = {
                    val next = !torchOn
                    torchOn = next
                    boundCamera?.cameraControl?.enableTorch(next)
                },
                cornerRadius = 14.dp,
                backgroundColor = if (torchOn) OpticColors.Amber.copy(alpha = 0.25f) else Color.Black.copy(alpha = 0.55f),
                borderColor = if (torchOn) OpticColors.Amber else OpticColors.BorderBright,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    OpticIcons.Flash,
                    null,
                    tint = if (torchOn) OpticColors.Amber else OpticColors.TextPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Bottom minimal telemetry tag
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 42.dp),
        ) {
            TelemetryChip(
                text = stringResource(R.string.optic_qr_hint_short),
                color = OpticColors.TextPrimary,
            )
        }
    }
}

private fun decodeQrFromImage(
    image: ImageProxy,
    reader: QRCodeReader,
    hints: Map<DecodeHintType, Any>,
): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val width = image.width
    val height = image.height
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val buf = plane.buffer
    val data = ByteArray(width * height)

    if (pixelStride == 1 && rowStride == width) {
        buf.get(data)
    } else {
        val rowBuf = ByteArray(rowStride)
        for (y in 0 until height) {
            val remaining = buf.remaining()
            if (remaining <= 0) break
            val readLen = rowStride.coerceAtMost(remaining)
            buf.get(rowBuf, 0, readLen)
            val dstOffset = y * width
            if (pixelStride == 1) {
                System.arraycopy(rowBuf, 0, data, dstOffset, width.coerceAtMost(readLen))
            } else {
                for (x in 0 until width) {
                    val srcIdx = x * pixelStride
                    if (srcIdx < readLen) data[dstOffset + x] = rowBuf[srcIdx]
                }
            }
        }
    }

    val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
    val normal = runCatching {
        reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
    }.getOrNull()
    reader.reset()
    if (!normal.isNullOrBlank()) return normal

    // Also try inverted polarity (common on high-contrast dark camera LCD QR screens)
    val inverted = runCatching {
        reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), hints).text
    }.getOrNull()
    reader.reset()
    return inverted?.takeIf { it.isNotBlank() }
}
