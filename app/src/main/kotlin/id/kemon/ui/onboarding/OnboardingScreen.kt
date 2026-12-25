package id.kemon.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.kemon.R
import id.kemon.onboarding.AgentDownload
import id.kemon.onboarding.AgentDownloadQr
import id.kemon.onboarding.OnboardingStep
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonCard
import id.kemon.ui.components.KemonCardVariant
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme

private data class StepCopy(
    val titleRes: Int,
    val bodyRes: Int,
    val icon: @Composable () -> Unit,
)

private fun stepCopy(step: OnboardingStep): StepCopy = when (step) {
    OnboardingStep.Install -> StepCopy(
        titleRes = R.string.onboarding_step_install_title,
        bodyRes = R.string.onboarding_step_install_body,
        icon = { Icon(Icons.Filled.Download, contentDescription = null) },
    )
    OnboardingStep.Connect -> StepCopy(
        titleRes = R.string.onboarding_step_connect_title,
        bodyRes = R.string.onboarding_step_connect_body,
        icon = { Icon(Icons.Filled.Wifi, contentDescription = null) },
    )
    OnboardingStep.Use -> StepCopy(
        titleRes = R.string.onboarding_step_use_title,
        bodyRes = R.string.onboarding_step_use_body,
        icon = { Icon(Icons.Filled.Keyboard, contentDescription = null) },
    )
}

/**
 * A1 onboarding (issue #26, UX-SPEC A1, Q25/Q26): three steps — install
 * agent, connect, use — with Skip at any step and Continue to advance;
 * exit is Devices from any step or on completion. The step is owned by the
 * nav stack ([id.kemon.Screen.Onboarding]) so rotation/process death
 * restores the same step; the caller persists the done/skipped flag.
 *
 * The agent download link and QR both point to the single
 * [AgentDownload.RELEASES_URL] constant; no literal URL lives here.
 */
@Composable
fun OnboardingScreen(
    step: OnboardingStep,
    onStepChange: (OnboardingStep) -> Unit,
    onFinished: () -> Unit,
    onOpenDownloads: () -> Unit = {},
) {
    val context = LocalContext.current
    val copy = stepCopy(step)
    val isFirst = step == OnboardingStep.Install
    val isLast = step.isLast
    val qrBitmap = remember(step) {
        if (step == OnboardingStep.Install) AgentDownloadQr.bitmap() else null
    }
    val qrLabel = stringResource(R.string.onboarding_qr_label)

    Scaffold(containerColor = KemonTheme.colors.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = KemonDimens.PageMargin,
                    vertical = KemonDimens.GutterXl,
                ),
            verticalArrangement = Arrangement.spacedBy(KemonDimens.Section),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (!isFirst) {
                    KemonIconButton(
                        icon = {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.pairing_back),
                            )
                        },
                        onClick = { step.previous()?.let(onStepChange) },
                    )
                } else {
                    Spacer(Modifier.size(KemonDimens.MinTouchTarget))
                }
                Text(
                    text = stringResource(
                        R.string.onboarding_step_indicator,
                        step.ordinal + 1,
                        OnboardingStep.entries.size,
                    ),
                    style = KemonTheme.typography.labelMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                )
                KemonButton(
                    text = stringResource(R.string.onboarding_skip),
                    onClick = onFinished,
                    variant = KemonButtonVariant.Secondary,
                )
            }

            KemonCard(variant = KemonCardVariant.Elevated) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    copy.icon()
                }
                Text(
                    text = stringResource(copy.titleRes),
                    style = KemonTheme.typography.headlineMedium,
                    color = KemonTheme.colors.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(copy.bodyRes),
                    style = KemonTheme.typography.bodyMedium,
                    color = KemonTheme.colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (step == OnboardingStep.Install) {
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = qrLabel,
                                modifier = Modifier
                                    .size(192.dp)
                                    .semantics { contentDescription = qrLabel },
                            )
                        }
                    }
                    KemonButton(
                        text = stringResource(R.string.onboarding_open_downloads),
                        onClick = {
                            // The link reads the same named constant as the QR
                            // above (issue #26 AC5); nothing hard-coded here.
                            val url = AgentDownload.RELEASES_URL
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                                )
                            }
                            onOpenDownloads()
                        },
                        variant = KemonButtonVariant.Primary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(KemonDimens.GutterSm))

            KemonButton(
                text = stringResource(R.string.onboarding_continue),
                onClick = {
                    if (isLast) {
                        onFinished()
                    } else {
                        step.next()?.let(onStepChange)
                    }
                },
                variant = KemonButtonVariant.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
