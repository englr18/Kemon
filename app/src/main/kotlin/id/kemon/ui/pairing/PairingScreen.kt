package id.kemon.ui.pairing

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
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
import id.kemon.pairing.PairingCountdown
import id.kemon.pairing.PairingPhase
import id.kemon.pairing.PairingQrOutcome
import id.kemon.pairing.PairingViewModel
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

/**
 * FR-03 pairing screen. The QR flow is primary (CameraX + ML Kit), the numeric
 * six-digit code is the fallback. Both flows call the same ViewModel/controller.
 * Success auto-advances to the Touchpad via [onPaired] (UX-SPEC section 5).
 */
@Composable
fun PairingScreen(
    host: String,
    port: Int,
    pcName: String? = null,
    onBack: () -> Unit,
    onPaired: () -> Unit = {},
    /** Issue #23 (Q13): terminal failures return here with the reason. */
    onFailed: (String) -> Unit = { onBack() },
    viewModel: PairingViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var useQr by remember { mutableStateOf(true) }
    var code by remember { mutableStateOf("") }
    var pairedNotified by remember { mutableStateOf(false) }
    // Issue #23 (Q14): the inline explanations for the recovery paths.
    var cameraDenied by remember { mutableStateOf(false) }
    var invalidQr by remember { mutableStateOf(false) }
    // Issue #23 (review fix 7): the live countdown tick.
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    // Open the TLS connection and say `hello` immediately, so the PC can show
    // its dialog before the user has a code or QR to enter.
    LaunchedEffect(host, port, pcName) { viewModel.start(host, port, pcName) }

    // UX-SPEC section 5: success auto-advances to the Touchpad.
    LaunchedEffect(state.phase) {
        if (state.phase == PairingPhase.Success && !pairedNotified) {
            pairedNotified = true
            onPaired()
        }
    }

    // Issue #23 (review fix 7): tick the countdown every second while the
    // attempt is live; the ViewModel owns the expiry transition itself.
    LaunchedEffect(state.deadlineMs, state.phase.isFlowInFlight) {
        if (state.deadlineMs != null && state.phase.isFlowInFlight) {
            while (true) {
                kotlinx.coroutines.delay(500L)
                nowMs = System.currentTimeMillis()
            }
        }
    }

    // Issue #23 (Q14): camera denial falls back to code entry automatically.
    LaunchedEffect(cameraDenied) {
        if (cameraDenied) useQr = false
    }

    val canEnter = state.phase == PairingPhase.WaitingForValue || state.phase == PairingPhase.Verifying
    // Issue #23 (Q13): cancel sets the terminal Error state; the Error
    // branch's effect returns to Devices with the reason. Do NOT navigate
    // here in the same handler — the screen switch would uncompose before
    // the effect runs and the reason would be lost.
    val cancelAttempt = { viewModel.cancel() }

    // Issue #23 (Q13): system Back also cancels the attempt instead of
    // leaving the TLS/attempt to linger.
    BackHandler { cancelAttempt() }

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
                }, onClick = cancelAttempt)
                Column(modifier = Modifier.padding(start = KemonDimens.GutterMd)) {
                    Text(
                        text = stringResource(R.string.pairing_title),
                        style = KemonTheme.typography.headlineMedium,
                        color = KemonTheme.colors.onSurface,
                    )
                    // Issue #23: the PC name, when known, names the screen.
                    // Manual addresses have none — the host:port names it.
                    val pcNameText = pcName?.takeIf { it.isNotBlank() }
                    if (pcNameText != null) {
                        Text(
                            text = pcNameText,
                            style = KemonTheme.typography.titleMedium,
                            color = KemonTheme.colors.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.pairing_pc_address, host, port),
                            style = KemonTheme.typography.titleMedium,
                            color = KemonTheme.colors.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.pairing_subtitle),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.onSurfaceVariant,
                    )
                }
            }

            // Issue #23 (review fix 7): the live expiry countdown.
            state.deadlineMs?.let { deadline ->
                if (state.phase.isFlowInFlight) {
                    Text(
                        text = stringResource(
                            R.string.pairing_countdown,
                            PairingCountdown.format(deadline - nowMs),
                        ),
                        style = KemonTheme.typography.labelMedium,
                        color = KemonTheme.colors.onSurfaceVariant,
                    )
                }
            }

            when (state.phase) {
                PairingPhase.Connecting -> Text(
                    text = stringResource(R.string.pairing_connecting),
                    style = KemonTheme.typography.bodyMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                )
                PairingPhase.WaitingForPc -> {
                    // Issue #23 (Q13, A6): the Verification Value for
                    // comparison with the PC, plus a real Cancel that
                    // cancels the Pairing Attempt (always available here).
                    Text(
                        text = stringResource(R.string.pairing_waiting_confirm),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.onSurfaceVariant,
                    )
                    state.verificationValue?.let { value ->
                        Text(
                            text = value,
                            style = KemonTheme.typography.monoLarge,
                            color = KemonTheme.colors.onSurface,
                        )
                    }
                    KemonButton(
                        text = stringResource(R.string.pairing_cancel),
                        onClick = cancelAttempt,
                        variant = KemonButtonVariant.Secondary,
                    )
                }
                PairingPhase.Success -> Text(
                    text = state.message ?: stringResource(R.string.pairing_success),
                    style = KemonTheme.typography.titleMedium,
                    color = KemonTheme.statusColors.connected,
                )
                PairingPhase.Expired -> {
                    // Issue #23 (Q15): expired in the entry phase. Request
                    // new code navigates cleanly to Devices (the PC prompts
                    // there); a fresh attempt opens only via the agent's
                    // New code (D3 ticket #25) — this Phone never silently
                    // re-opens one, and the label makes no promise it
                    // cannot keep at this ticket.
                    Text(
                        text = stringResource(R.string.pairing_expired_now),
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.error,
                    )
                    KemonButton(
                        text = stringResource(R.string.pairing_request_new_code),
                        onClick = onBack,
                        variant = KemonButtonVariant.Secondary,
                    )
                }
                PairingPhase.Error -> {
                    // Issue #23 (Q13): reject/timeout/expiry/cancel return to
                    // Devices with the reason as soon as this terminal state
                    // is observed; the message renders on Devices.
                    val errorText = state.message ?: stringResource(R.string.pairing_error, "unknown")
                    LaunchedEffect(errorText) { onFailed(errorText) }
                    Text(
                        text = errorText,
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
                PairingPhase.Idle, PairingPhase.Verifying, PairingPhase.WaitingForValue -> Unit
            }

            // Issue #23 (Q11): a retryable rejection message stays visible
            // above the entry field while the phase remains WaitingForValue.
            if (state.phase == PairingPhase.WaitingForValue) {
                state.message?.let { message ->
                    Text(
                        text = message,
                        style = KemonTheme.typography.bodyMedium,
                        color = KemonTheme.colors.error,
                    )
                }
                state.attemptsRemaining?.let { remaining ->
                    Text(
                        text = stringResource(R.string.pairing_attempts_remaining, remaining),
                        style = KemonTheme.typography.labelMedium,
                        color = KemonTheme.colors.onSurfaceVariant,
                    )
                }
            }

            if (canEnter) {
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
                    // Issue #23 (Q14): invalid/unknown QR → inline error,
                    // scanning continues; camera denial → code entry below.
                    if (invalidQr) {
                        Text(
                            text = stringResource(R.string.pairing_invalid_qr),
                            style = KemonTheme.typography.bodyMedium,
                            color = KemonTheme.colors.error,
                        )
                    }
                    QrScanner(
                        onDenied = { cameraDenied = true },
                    ) { raw ->
                        when (val outcome = PairingQrOutcome.forRaw(raw)) {
                            is PairingQrOutcome.Valid -> {
                                invalidQr = false
                                viewModel.submitQr(outcome.payload)
                            }
                            PairingQrOutcome.InvalidQr -> invalidQr = true
                        }
                    }
                } else {
                    // Issue #23 (Q14): the explanation line rides the
                    // automatic fallback to code entry.
                    if (cameraDenied) {
                        Text(
                            text = stringResource(R.string.pairing_camera_denied_fallback),
                            style = KemonTheme.typography.bodyMedium,
                            color = KemonTheme.colors.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { input -> code = input.filter(Char::isDigit).take(6) },
                        label = { Text(stringResource(R.string.pairing_code_label)) },
                        singleLine = true,
                        textStyle = KemonTheme.typography.monoLarge,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                        ),
                        enabled = state.phase == PairingPhase.WaitingForValue,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    KemonButton(
                        text = stringResource(R.string.pairing_connect),
                        onClick = { viewModel.submitCode(code) },
                        enabled = code.length == 6 && state.phase == PairingPhase.WaitingForValue,
                    )
                }
            }
        }
    }
}

/** CameraX preview + ML Kit barcode analysis, released with the composable. */
@Composable
private fun QrScanner(
    onDenied: () -> Unit = {},
    onDetected: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    // Issue #23 (Q14, review fix): distinguish "request in flight" from
    // "denied" — the fallback must fire only on an actual denial, never
    // while the permission dialog is still up.
    var requested by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        granted = result
        if (!result) onDenied()
    }
    LaunchedEffect(Unit) {
        if (!granted && !requested) {
            requested = true
            launcher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!granted) {
        // Request in flight (or just denied): the parent flips to code
        // entry on denial, so nothing renders here — no dead-end text.
        return
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // A TextureView participates in the normal View draw order and
            // respects the fixed Compose height. The default SurfaceView is
            // a separate layer that painted over the QR/Code tabs.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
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

    // Compose owns the size and clips the camera layer: it can never grow over
    // the QR/Code tabs, even while the camera is active.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(CAMERA_PREVIEW_HEIGHT)
            .clip(RectangleShape),
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private val CAMERA_PREVIEW_HEIGHT = 220.dp
