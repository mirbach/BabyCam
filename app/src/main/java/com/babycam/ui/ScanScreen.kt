package com.babycam.ui

import android.Manifest
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.babycam.R
import com.babycam.pairing.InvalidQrException
import com.babycam.pairing.PairingPayload
import com.babycam.text
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

@Composable
fun ScanScreen(onBack: () -> Unit, onPayload: (String) -> Unit) {
    var error by remember { mutableStateOf<Int?>(null) }
    var handled by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { BabyTopBar(stringResource(R.string.scan_title), onBack) },
    ) { pad ->
        Box(
            Modifier.scaffoldBody(pad).padding(horizontal = 18.dp).padding(bottom = 18.dp).fillMaxSize()
                .clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            PermissionGate(listOf(Manifest.permission.CAMERA), stringResource(R.string.scan_permission_rationale)) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // On its side the hint moves to the end, so it no longer covers the frame.
                    val landscape = maxWidth > maxHeight
                    val hintWidth = 280.dp
                    val frameSize = minOf(240.dp, maxHeight * 0.7f)
                    QrScannerView(Modifier.fillMaxSize()) { raw ->
                        if (handled) return@QrScannerView
                        PairingPayload.parse(raw).fold(
                            onSuccess = {
                                handled = true
                                onPayload(raw)
                            },
                            onFailure = { error = (it as? InvalidQrException)?.reason?.text ?: R.string.qr_unreadable },
                        )
                    }
                    // Viewfinder frame, centred in the room the hint leaves.
                    Box(
                        Modifier.fillMaxSize().padding(end = if (landscape) hintWidth + 16.dp else 0.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(frameSize)
                                .border(3.dp, Nightlight.Amber, RoundedCornerShape(32.dp))
                        )
                    }
                    Text(
                        stringResource(error ?: R.string.scan_hint),
                        color = if (error != null) Nightlight.Coral else Nightlight.Ink,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter)
                            .padding(16.dp)
                            .then(if (landscape) Modifier.width(hintWidth) else Modifier.fillMaxWidth())
                            .background(Nightlight.Glass, RoundedCornerShape(24.dp))
                            .padding(16.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun QrScannerView(modifier: Modifier, onCode: (String) -> Unit) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(ctx) }
    val currentOnCode by rememberUpdatedState(onCode)

    DisposableEffect(lifecycleOwner) {
        val executor = Executors.newSingleThreadExecutor()
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        )
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        providerFuture.addListener({
            val p = providerFuture.get()
            provider = p
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null) {
                    proxy.close()
                    return@setAnalyzer
                }
                scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { codes -> codes.firstNotNullOfOrNull { it.rawValue }?.let { currentOnCode(it) } }
                    .addOnCompleteListener { proxy.close() }
            }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        }, ContextCompat.getMainExecutor(ctx))

        onDispose {
            provider?.unbindAll()
            scanner.close()
            executor.shutdown()
        }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}
