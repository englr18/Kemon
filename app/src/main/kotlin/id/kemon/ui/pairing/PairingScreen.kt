package id.kemon.ui.pairing

import android.Manifest
import android.content.pm.PackageManager
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import id.kemon.R
import id.kemon.pairing.PairingPhase
import id.kemon.pairing.PairingViewModel
import id.kemon.pairing.QrPayload
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/**
 * FR-03 pairing screen. The QR flow is primary (CameraX + ML Kit), the numeric
 * six-digit code is the fallback. Both flows call the same ViewModel/controller.
 */
@Composable
fun PairingScreen(
    host: String,
    port: Int,
    onBack: () -> Unit,
    viewModel: PairingViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var useQr by remember { mutableStateOf(true) }
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(host) }
    var portText by remember { mutableStateOf(port.toString()) }

    Scaffold(containerColor = KemonTheme.colors.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = KemonDimens.PageMargin, vertical = KemonDimens.GutterXl),
            verticalArrangement = Arrangement.spacedBy(KemonDimens.Section),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KemonIconButton(icon = {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.pairing_back))
                }, onClick = onBack)
                Column(modifier = Modifier.padding(start = KemonDimens.GutterMd)) {
                    Text(
                        text = stringResource(R.string.pairing_title),
                        style = KemonTheme.typography.headlineMedium,
                        color = KemonTheme.colors.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.pairing_subtitle),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.onSurfaceVariant,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm)) {
                KemonButton(
                    text = stringResource(R.string.pairing_qr_tab),
                    onClick = { useQr = true },
                    variant = if (useQr) KemonButtonVariant.Primary else KemonButtonVariant.Secondary,
                )
                KemonButton(
                    text = stringResource(R.string.pairing_code_tab),
                    onClick = { useQr = false },
                    variant = if (useQr) KemonButtonVariant.Secondary else KemonButtonVariant.Primary,
                )
            }

            if (useQr) {
                QrScanner { raw ->
                    QrPayload.decode(raw)?.let(viewModel::pairWithQr)
                }
            } else {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(stringResource(R.string.pairing_host)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.pairing_port)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { input -> code = input.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.pairing_code_label)) },
                    singleLine = true,
                    textStyle = KemonTheme.typography.monoLarge,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                KemonButton(
                    text = stringResource(R.string.pairing_connect),
                    onClick = {
                        val parsedPort = portText.toIntOrNull() ?: return@KemonButton
                        viewModel.pairWithCode(address, parsedPort, code)
                    },
                    enabled = code.length == 6 && address.isNotBlank() && portText.toIntOrNull() != null,
                )
            }

            when (state.phase) {
                PairingPhase.Connecting -> Text(
                    text = stringResource(R.string.pairing_waiting),
                    style = KemonTheme.typography.bodyMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                )
                PairingPhase.Success -> Text(
                    text = state.message ?: stringResource(R.string.pairing_success),
                    style = KemonTheme.typography.titleMedium,
                    color = KemonTheme.statusColors.connected,
                )
                PairingPhase.Error -> {
                    Text(
                        text = state.message ?: stringResource(R.string.pairing_error, "unknown"),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.error,
                    )
                    state.attemptsRemaining?.let {
                        Text(
                            text = stringResource(R.string.pairing_attempts_remaining, it),
                            style = KemonTheme.typography.labelMedium,
                            color = KemonTheme.colors.onSurfaceVariant,
                        )
                    }
                }
                PairingPhase.Idle, PairingPhase.Verifying -> Unit
            }
        }
    }
}

/** CameraX preview + ML Kit barcode analysis, released with the composable. */
@Composable
private fun QrScanner(onDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }
    LaunchedEffect(Unit) {
        if (!granted) launcher.launch(Manifest.permission.CAMERA)
    }

    if (!granted) {
        Text(
            text = stringResource(R.string.pairing_camera_denied),
            style = KemonTheme.typography.bodyMedium,
            color = KemonTheme.colors.error,
        )
        return
    }

    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (220 * context.resources.displayMetrics.density).toInt(),
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        val scanner = BarcodeScanning.getClient()
        val listener = Runnable {
            provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(ContextCompat.getMainExecutor(context)) { proxy ->
                val image = proxy.image
                if (image == null) {
                    proxy.close()
                    return@setAnalyzer
                }
                val input = InputImage.fromMediaImage(image, proxy.imageInfo.rotationDegrees)
                scanner.process(input)
                    .addOnSuccessListener { barcodes ->
                        barcodes.firstOrNull()?.rawValue?.let(onDetected)
                    }
                    .addOnCompleteListener { proxy.close() }
            }
            provider?.unbindAll()
            provider?.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis,
            )
        }
        providerFuture.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
            provider?.unbindAll()
            scanner.close()
        }
    }

    AndroidView({ previewView }, modifier = Modifier.fillMaxWidth())
}
