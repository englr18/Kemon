package id.kemon.ui.touchpad

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.kemon.R
import id.kemon.input.InputTransport
import id.kemon.input.Modifier as KeyboardModifier
import id.kemon.input.ModifierCombos
import id.kemon.input.ModifierKeys
import id.kemon.input.ModifierState
import id.kemon.input.MouseButton
import id.kemon.input.ScrollStripGestures
import id.kemon.input.SpecialKey
import id.kemon.input.TextEdits
import id.kemon.input.TouchpadGestures
import id.kemon.session.HeaderOverflow
import id.kemon.session.HeaderOverflowAction
import id.kemon.session.DisconnectedReason
import id.kemon.session.RevokedPairingRoute
import id.kemon.session.SessionService
import id.kemon.session.SessionStatus
import id.kemon.ui.components.KemonButton
import id.kemon.ui.components.KemonButtonVariant
import id.kemon.ui.components.KemonCard
import id.kemon.ui.components.KemonCardVariant
import id.kemon.ui.components.KemonIconButton
import id.kemon.ui.components.KemonConnectionStatus
import id.kemon.ui.components.KemonStatusBadge
import id.kemon.ui.theme.KemonDimens
import id.kemon.ui.theme.KemonTheme
import kotlin.math.roundToInt

/**
 * FR-05/FR-06 touchpad (design reference: docs/design/screens/kemon_touchpad):
 * connection status always visible in the top bar, the full movement area
 * in the middle, and left/right buttons below it.
 *
 * Gestures: one-finger movement, tap for left click, two-finger tap for
 * right click, two-finger drag to scroll, and tap-hold then drag for
 * click-and-drag (FR-06; the left button below held while dragging works
 * too). Movement and scroll leave on the encrypted UDP channel batched per
 * frame; click and drag button events on the reliable control channel.
 *
 * The header button switches to the keyboard (FR-07, SPEC section 11):
 * the system Android keyboard edits a local field, and each committed
 * edit is replayed on the PC as Unicode text on the control channel.
 */
@Composable
fun TouchpadScreen(
    onBack: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onExplicitConnect: () -> Unit = {},
    onExplicitDisconnect: () -> Unit = {},
    /** Issue #24: Pair again from the revoked (Pairing removed) surface. */
    onPairAgain: (RevokedPairingRoute) -> Unit = {},
    keyboardMode: Boolean = false,
    onKeyboardModeChange: (Boolean) -> Unit = {},
    modifierKeys: ModifierKeys,
    modifierStates: Map<KeyboardModifier, ModifierState>,
    onModifiersChanged: () -> Unit,
) {
    val status by SessionService.status.collectAsState()
    val disconnectedReason by SessionService.disconnectedReason.collectAsState()
    val revokedRoute by SessionService.revokedPairingRoute.collectAsState()
    val host by SessionService.connectedHost.collectAsState()
    val transport by SessionService.input.collectAsState()
    // The hidden IME editor's mirror (FR-07): hoisted here, above the
    // Keyboard/Touchpad mode switch below, keyed on the transport — a mode
    // switch unmounts KeyboardArea, so a mirror held inside it alone was
    // disposed and restarted empty, and the IME's own Backspace then had
    // nothing to delete (no key event reached the PC) until new text
    // refilled it. Fresh per Session (transport), never persisted.
    val mirror = remember(transport) { HiddenEditorMirror() }
    // UX-SPEC section 1 (Q1) + issue #22 (section 4.1): the mode is hoisted
    // in MainActivity (rememberSaveable there) so rotation/process death
    // restores it (A8 is a distinct screen from A7) and Settings Back
    // returns to the mode Settings was entered from.

    // FR-09 / UX-SPEC section 3 (issue #20, Q37): the modifier state is owned
    // by the caller (MainActivity) so it survives Back to Devices within the
    // same Session — leaving clears one-shot arming but preserves latches,
    // which then show latched on return and stay inert for Touchpad input.
    // A mode switch to Touchpad unmounts KeyboardArea but not this screen,
    // so clear arming here and refresh the snapshot.
    LaunchedEffect(keyboardMode) {
        if (!keyboardMode) {
            modifierKeys.onLeaveKeyboard()
            onModifiersChanged()
        }
    }

    Scaffold(containerColor = KemonTheme.colors.surface) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                // Issue #21 manual-AC fix: with adjustResize on the activity,
                // imePadding shrinks this column by the IME height while the
                // Android keyboard is open, so the header and (in Keyboard
                // mode) the special-key/modifier panels stay visible and
                // reachable above it and the flexible hidden-editor area
                // takes the remaining space. Without it the IME overlays
                // the panels and pushes the header off-screen. Touchpad
                // mode never shows the IME, so it is unaffected (insets
                // are zero there).
                .then(if (keyboardMode) Modifier.imePadding() else Modifier)
                .padding(padding)
                .padding(
                    horizontal = KemonDimens.PageMargin,
                    vertical = KemonDimens.GutterLg,
                ),
            verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
        ) {
            TouchpadHeader(
                status = status,
                host = host,
                keyboardMode = keyboardMode,
                onToggleKeyboard = { onKeyboardModeChange(!keyboardMode) },
                onBack = onBack,
                onOpenSettings = onOpenSettings,
                onExplicitConnect = onExplicitConnect,
                onExplicitDisconnect = onExplicitDisconnect,
            )
            // Issue #24 (UX-SPEC section 2, review fixes 1+2): the
            // Disconnected detail names why — outside the badge, so the
            // badge label stays short/single-line. Revoked shows Pairing
            // removed + Pair again instead of plain Connect (Q21);
            // preempted shows its reason with the overflow/Paired-row
            // Connect as the only retake path (never auto-reconnect).
            if (status == SessionStatus.Disconnected) {
                when (disconnectedReason) {
                    DisconnectedReason.Preempted -> DisconnectedReasonLine(
                        text = stringResource(R.string.session_reason_preempted),
                    )
                    DisconnectedReason.Revoked -> PairingRemovedCard(
                        route = revokedRoute,
                        onPairAgain = onPairAgain,
                    )
                    null -> Unit
                }
            }
            // UX-SPEC section 2 (Q5): while not Connected the input surface
            // is visibly dimmed and inert (input is already not buffered and
            // held state is cleared — transport is null). Navigation (Back,
            // mode switch, header) stays fully available above this block.
            val inputModifier = Modifier.alpha(
                if (status == SessionStatus.Connected) 1f else 0.45f,
            )
            if (keyboardMode) {
                KeyboardArea(
                    transport = transport,
                    connected = status == SessionStatus.Connected,
                    mirror = mirror,
                    modifierKeys = modifierKeys,
                    modifierStates = modifierStates,
                    onModifiersChanged = onModifiersChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .then(inputModifier),
                )
            } else {
                // Issue #22 (UX-SPEC A7, review fix 4): the edge scroll strip
                // sits on the pad's edge, beside the movement area, in both
                // orientations — one-finger drag on it scrolls. The pad keeps
                // every existing gesture in its remaining width.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .then(inputModifier),
                    horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
                ) {
                    MovementArea(
                        transport = transport,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    ScrollStrip(
                        transport = transport,
                    )
                }
                ButtonRow(
                    transport = transport,
                    connected = status == SessionStatus.Connected,
                    modifier = inputModifier,
                )
            }
        }
    }
}

@Composable
private fun TouchpadHeader(
    status: SessionStatus,
    host: String?,
    keyboardMode: Boolean,
    onToggleKeyboard: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onExplicitConnect: () -> Unit = {},
    onExplicitDisconnect: () -> Unit = {},
) {
    var overflowOpen by remember { mutableStateOf(false) }
    val (ui, label) = when (status) {
        SessionStatus.Connected ->
            KemonConnectionStatus.Connected to stringResource(R.string.session_status_connected)
        SessionStatus.Reconnecting ->
            KemonConnectionStatus.Reconnecting to stringResource(R.string.session_status_reconnecting)
        SessionStatus.Disconnected ->
            KemonConnectionStatus.Disconnected to stringResource(R.string.session_status_disconnected)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
    ) {
        KemonIconButton(
            icon = {
                Icon(
                    Icons.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.pairing_back),
                )
            },
            onClick = onBack,
        )
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = host ?: stringResource(R.string.app_name),
                style = KemonTheme.typography.titleMedium,
                color = KemonTheme.colors.onSurface,
                // UX-SPEC section 2 (Q3): detail text next to the badge is
                // single-line too — it must never squeeze or wrap the badge.
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            KemonStatusBadge(status = ui, label = label)
        }
        // FR-07: switch between touchpad and keyboard. Always reachable,
        // even while the IME covers the bottom of the screen.
        KemonIconButton(
            icon = {
                if (keyboardMode) {
                    Icon(
                        Icons.Filled.Mouse,
                        contentDescription = stringResource(R.string.keyboard_switch_to_touchpad),
                    )
                } else {
                    Icon(
                        Icons.Filled.Keyboard,
                        contentDescription = stringResource(R.string.keyboard_switch_to_keyboard),
                    )
                }
            },
            onClick = onToggleKeyboard,
        )
        // Issue #22 (UX-SPEC section 2, Q23 as corrected): the overflow
        // replaces the Settings gear. It holds Disconnect (or Connect while
        // Disconnected) and Settings, and stays reachable in both modes and
        // while Reconnecting (Q5). Both actions route through MainActivity
        // callbacks to the state ticket's service APIs (disconnect ≡
        // notification Stop; connect clears suppression explicitly).
        Box {
            KemonIconButton(
                icon = {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.header_overflow_label),
                    )
                },
                onClick = { overflowOpen = true },
            )
            DropdownMenu(
                expanded = overflowOpen,
                onDismissRequest = { overflowOpen = false },
            ) {
                when (HeaderOverflow.actionFor(status)) {
                    HeaderOverflowAction.Connect -> DropdownMenuItem(
                        text = { Text(stringResource(R.string.session_action_connect)) },
                        onClick = {
                            overflowOpen = false
                            onExplicitConnect()
                        },
                    )
                    HeaderOverflowAction.Disconnect -> DropdownMenuItem(
                        text = { Text(stringResource(R.string.session_action_disconnect)) },
                        onClick = {
                            overflowOpen = false
                            onExplicitDisconnect()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_title)) },
                    onClick = {
                        overflowOpen = false
                        onOpenSettings()
                    },
                )
            }
        }
    }
}

/** Issue #24: the preempted reason line — detail outside the badge (section 2). */
@Composable
private fun DisconnectedReasonLine(text: String) {
    KemonCard(variant = KemonCardVariant.Elevated) {
        Text(
            text = text,
            style = KemonTheme.typography.bodyMedium,
            color = KemonTheme.colors.onSurface,
        )
    }
}

/**
 * Issue #24 (Q21, A7): revocation while connected or on the next refused
 * connect ends here — Pairing removed + Pair again instead of plain
 * Connect. Pair again enters the Pairing flow for that PC (the service
 * keeps host/port/name transiently after deleting the entry).
 */
@Composable
private fun PairingRemovedCard(
    route: RevokedPairingRoute?,
    onPairAgain: (RevokedPairingRoute) -> Unit,
) {
    KemonCard(variant = KemonCardVariant.Elevated) {
        Column(
            verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
        ) {
            Text(
                text = stringResource(R.string.session_pairing_removed),
                style = KemonTheme.typography.titleMedium,
                color = KemonTheme.colors.error,
            )
            if (route != null) {
                KemonButton(
                    text = stringResource(R.string.session_pair_again),
                    onClick = { onPairAgain(route) },
                    variant = KemonButtonVariant.Secondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * The full movement area: every gesture happens here. The hint texts sit in
 * the centre and never intercept the pointer.
 */
@Composable
private fun MovementArea(transport: InputTransport?, modifier: Modifier = Modifier) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)
    val density = LocalDensity.current
    // Separate tolerances (see TouchpadGestures): tap slop for what may
    // still count as a tap, a larger scroll-activation slop for when a
    // two-finger centroid becomes a deliberate drag.
    val tapSlopPx = with(density) { TAP_SLOP_DP.toPx() }
    val scrollActivationSlopPx = with(density) { SCROLL_ACTIVATION_SLOP_DP.toPx() }

    // Issue #22 (SPEC section 11): a light haptic tick on clicks only —
    // movement never buzzes, and nothing ticks while the pad is inert
    // (transport null while not Connected, UX-SPEC section 2/Q5).
    val clickHaptics = rememberClickHaptics()

    // Fresh gesture tracking per transport: a reconnect mid-gesture must not
    // leak pointer state into the new Session's movement.
    val gestures = remember(transport) {
        TouchpadGestures(
            tapSlopPx = tapSlopPx,
            oneFingerTapTimeoutMs = ONE_FINGER_TAP_TIMEOUT_MS,
            twoFingerTapTimeoutMs = TWO_FINGER_TAP_TIMEOUT_MS,
            scrollActivationSlopPx = scrollActivationSlopPx,
            dragHoldTimeoutMs = DRAG_HOLD_TIMEOUT_MS,
            onMove = { dx, dy -> transport?.move(dx.roundToInt(), dy.roundToInt()) },
            onTapLeft = {
                transport?.let {
                    clickHaptics()
                    it.mouseButton(MouseButton.Left, true)
                    it.mouseButton(MouseButton.Left, false)
                }
            },
            onTapRight = {
                transport?.let {
                    clickHaptics()
                    it.mouseButton(MouseButton.Right, true)
                    it.mouseButton(MouseButton.Right, false)
                }
            },
            onScroll = { dY -> transport?.scroll(dY.roundToInt()) },
            // FR-06: tap-hold drag presses/releases the left button on the
            // reliable control channel, exactly like the button below; the
            // press is a click-down, so it ticks like one.
            onDragStart = {
                transport?.let {
                    clickHaptics()
                    it.mouseButton(MouseButton.Left, true)
                }
            },
            onDragEnd = { transport?.mouseButton(MouseButton.Left, false) },
        )
    }

    Surface(
        modifier = modifier
            .clip(shape)
            .border(1.dp, colors.outlineVariant, shape)
            .pointerInput(transport) {
                // Disposal or cancellation mid-drag runs this finally:
                // reset() releases a held FR-06 drag button (no-op otherwise).
                try {
                    awaitEachGesture {
                        // Whatever ended the previous gesture (cancel, disposal),
                        // a new gesture starts from a clean slate.
                        gestures.reset()
                        val first = awaitFirstDown(requireUnconsumed = false)
                        gestures.onDown(first.id.value.toInt(), first.position.x, first.position.y)
                        var pressed = setOf(first.id.value.toInt())
                        while (pressed.isNotEmpty()) {
                            val event = awaitPointerEvent()
                            for (change in event.changes) {
                                val id = change.id.value.toInt()
                                when {
                                    change.pressed && id !in pressed -> {
                                        pressed += id
                                        gestures.onDown(id, change.position.x, change.position.y)
                                    }
                                    !change.pressed && id in pressed -> {
                                        pressed -= id
                                        gestures.onUp(id, change.position.x, change.position.y)
                                    }
                                    change.pressed -> {
                                        gestures.onMove(id, change.position.x, change.position.y)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    gestures.reset()
                }
            },
        shape = shape,
        color = colors.surfaceContainer,
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(KemonDimens.GutterXl),
            verticalArrangement = Arrangement.spacedBy(
                KemonDimens.GutterSm,
                Alignment.CenterVertically,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                modifier = Modifier.size(56.dp),
                shape = CircleShape,
                color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Mouse,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.touchpad_hint),
                style = KemonTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.touchpad_scroll_hint),
                style = KemonTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.touchpad_drag_hint),
                style = KemonTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Issue #22 (UX-SPEC A7, review fix 4): the edge scroll strip on the pad's
 * edge — a 48dp+ vertical strip beside the movement area, present in
 * landscape too. One-finger drag scrolls through the same
 * `transport.scroll()` path as two-finger scroll, so the Settings invert
 * toggle applies here exactly as there. Evaluation is reshuffled only by
 * region: the main pad keeps every existing gesture (see [MovementArea]);
 * this strip owns only its own down/move/up stream.
 */
@Composable
private fun ScrollStrip(
    transport: InputTransport?,
) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)
    // Fresh tracking per transport: a reconnect mid-drag must not leak
    // pointer state into the new Session (same rule as the pad).
    val strip = remember(transport) {
        ScrollStripGestures(
            onScroll = { dY -> transport?.scroll(dY.roundToInt()) },
        )
    }
    val stripLabel = stringResource(R.string.touchpad_scroll_strip_label)

    Surface(
        modifier = Modifier
            .width(SCROLL_STRIP_WIDTH)
            .fillMaxHeight()
            // Label only, no button role: a drag surface has no click
            // action, so TalkBack must not present it as activatable.
            .semantics(mergeDescendants = true) {
                contentDescription = stripLabel
            }
            .clip(shape)
            .border(1.dp, colors.outlineVariant, shape)
            .pointerInput(transport) {
                try {
                    awaitEachGesture {
                        strip.reset()
                        val first = awaitFirstDown(requireUnconsumed = false)
                        strip.onDown(
                            first.id.value.toInt(),
                            first.position.x,
                            first.position.y,
                        )
                        var pressed = setOf(first.id.value.toInt())
                        while (pressed.isNotEmpty()) {
                            val event = awaitPointerEvent()
                            for (change in event.changes) {
                                val id = change.id.value.toInt()
                                when {
                                    change.pressed && id !in pressed -> {
                                        pressed += id
                                        strip.onDown(id, change.position.x, change.position.y)
                                    }
                                    !change.pressed && id in pressed -> {
                                        pressed -= id
                                        strip.onUp(id)
                                    }
                                    change.pressed -> {
                                        strip.onMove(id, change.position.x, change.position.y)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    strip.reset()
                }
            },
        shape = shape,
        // The parent row already carries the Q5 disconnected dimming
        // (alpha 0.45): a second 0.6 here would double-dim the strip.
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurfaceVariant,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowUp,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Icon(
                imageVector = Icons.Filled.Mouse,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Issue #22: the scroll strip width — a 48dp+ target (UX-SPEC convention). */
private val SCROLL_STRIP_WIDTH = 56.dp

/**
 * Issue #22 (SPEC section 11): the one tick every click gets — pad taps,
 * tap-hold drag start, and the Left/Right buttons. Named once so the haptic
 * choice stays in one place.
 *
 * Manual testing on the owner's Samsung (#22 follow-up): TextHandleMove was
 * imperceptible even with system touch vibration at maximum — it maps to
 * the faintest text-handle tick. LongPress is a single firm press tick
 * (same one-shot effect, considerably stronger amplitude/duration), still
 * one tick per click and still gated to clicks/drag-start only by the
 * callers (never movement, never while inert). Confirm was rejected: it is
 * reserved for successful completion and can land as a double tick.
 */
@Composable
private fun rememberClickHaptics(): () -> Unit {
    val haptic = LocalHapticFeedback.current
    return remember(haptic) {
        { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    }
}

/**
 * FR-07 keyboard (UX-SPEC A8, issue #21): the screen shows only the header,
 * the special-key and modifier panels, and the Android keyboard itself —
 * no readable text of any kind. The system Android keyboard edits a hidden,
 * focusable editor used only as the IME capture surface; only committed
 * text (composition finished — never a half-composed IME word) is replayed
 * on the PC, as the diff against what was last sent ([TextEdits.diff]):
 * insertions go as Unicode text, local deletions as the matching
 * Backspace count. Letters, numbers, symbols, accented characters and
 * emoji all travel the same way, independent of the PC keyboard layout.
 * The editor's mirror text is internal state only: it is rendered
 * invisible by [HiddenEditorVisualTransformation], kept non-selectable, and
 * cleared on cursor-moving keys and on disconnect (see [onSpecialKeyDown]).
 *
 * The mirror ([mirror]) is the caller's [HiddenEditorMirror], remembered in
 * `TouchpadScreen` above this area's mode switch: transient UI state reset
 * whenever the Session (transport) changes, never persisted, never logged
 * (SPEC section 12), but surviving a Keyboard → Touchpad → Keyboard round
 * trip so the IME's own Backspace keeps deleting previously typed text.
 * Editing is disabled while disconnected so unsent text cannot accumulate
 * in the mirror. Tapping the (invisible) keyboard area reopens the IME if
 * it was dismissed.
 *
 * Under the hidden editor sit the FR-08 special keys (SPEC section 11),
 * sent as key codes on the control channel. Backspace mirrors the PC's
 * deletion locally; cursor- or focus-moving keys restart the mirror as a
 * fresh scratchpad anchored at the PC cursor (see [onSpecialKeyDown]).
 */
@Composable
private fun KeyboardArea(
    transport: InputTransport?,
    connected: Boolean,
    mirror: HiddenEditorMirror,
    modifierKeys: ModifierKeys,
    modifierStates: Map<KeyboardModifier, ModifierState>,
    onModifiersChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(transport) {
        if (connected) focusRequester.requestFocus()
    }

    // FR-09 (UX-SPEC section 3): send [sendKey] pressed together with every
    // active modifier, then release the modifiers (consuming the one-shots)
    // — the key's own press/release pair is bracketed by the modifier
    // press/release exactly like a physical chord, for letters and panel
    // special keys alike. The composition refreshes the button states.
    fun withCombination(sendKey: () -> Unit) {
        if (!connected) return
        modifierKeys.beginCombination()
        sendKey()
        modifierKeys.endCombination()
        onModifiersChanged()
    }

    // Q36: the Android keyboard's own Enter — hardware key or editor
    // action — sends the FR-08 Enter key code with active modifiers
    // applied and one-shots consumed, exactly like the panel Enter key, and
    // never inserts a literal newline into the field. Mirrors the panel
    // Enter's scratchpad reset: the PC cursor moved with the Enter.
    fun onImeEnter() {
        withCombination {
            transport?.specialKey(SpecialKey.Enter, down = true)
            transport?.specialKey(SpecialKey.Enter, down = false)
        }
        mirror.clear()
    }

    // FR-08: a special-key press goes to the PC as a key code. The Phone
    // field is a *mirror* of the PC text ending at the PC cursor — the
    // invariant the end-anchored [TextEdits.diff] replay depends on — so:
    //
    // - Backspace mirrors the PC's own deletion (one grapheme cluster
    //   before the mirror's end, where the PC cursor sits) in the field,
    //   ignoring any Phone-side selection or cursor: the PC cannot see it.
    // - Delete deletes forward on the PC, past the mirror region, so
    //   there is nothing to mirror locally.
    // - The keys that can move the PC cursor or the PC focus (arrows,
    //   Home, End, Tab, Enter, Esc) act on the PC only, and the press also
    //   clears the field and restarts the mirror empty: the Phone cannot
    //   observe where the PC cursor landed, and later typed text must
    //   insert at that cursor instead of corrupting the end-anchored
    //   replay (docs/protocol/pairing.md, Special keys).
    // - PageUp/PageDown scroll without moving the cursor or the focus, so
    //   the field and mirror stay valid as they are.
    // FR-09 (UX-SPEC section 3, Q7/Q35): a panel special key consumes
    // one-shots like a letter; latches and finger-holds persist. The press
    // of every active modifier goes out together with the key (Ctrl+Shift+
    // Esc opens the Task Manager) and comes up with the key's own lift —
    // the combination bracket lives in the panel's onKeyUp, so a held key
    // stays held with its modifiers, exactly like a letter's press pair.
    fun onSpecialKeyDown(key: SpecialKey) {
        if (!connected) return
        modifierKeys.beginCombination()
        transport?.specialKey(key, down = true)
        onModifiersChanged()
        when (key) {
            SpecialKey.Backspace -> mirror.backspace()
            SpecialKey.Delete -> Unit
            SpecialKey.ArrowUp, SpecialKey.ArrowDown, SpecialKey.ArrowLeft,
            SpecialKey.ArrowRight, SpecialKey.Home, SpecialKey.End,
            SpecialKey.Tab, SpecialKey.Enter, SpecialKey.Escape -> mirror.clear()
            // PageUp/PageDown: PC-side only, cursor and focus stay put.
            SpecialKey.PageUp, SpecialKey.PageDown -> Unit
        }
    }

    // Issue #21 AC5 fix: in landscape the portrait four rows of 48dp+ keys
    // do not fit above the IME (only the first row stayed visible; the rest
    // were clipped below the keyboard). Landscape therefore uses a compact
    // arrangement — two wide rows (all special keys + modifiers) at reduced
    // key height, with tighter vertical padding/gaps — so every key stays
    // visible and reachable with the IME open. Portrait is unchanged.
    val compact = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val keyHeight = if (compact) LANDSCAPE_KEY_HEIGHT else STANDARD_KEY_HEIGHT
    val panelGap = if (compact) KemonDimens.GutterSm else KemonDimens.GutterMd

    Surface(
        modifier = modifier
            .clip(shape)
            .border(1.dp, colors.outlineVariant, shape),
        shape = shape,
        color = colors.surfaceContainer,
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = KemonDimens.GutterXl,
                    vertical = if (compact) KemonDimens.GutterSm else KemonDimens.GutterXl,
                ),
                verticalArrangement = Arrangement.spacedBy(panelGap),
        ) {
            // Issue #21: the invisible keyboard area. It carries no visible
            // text at all (owner clarification: no readable text on this
            // screen apart from header and key labels) — tapping it
            // reopens the IME if it was dismissed. The hidden editor inside
            // keeps its own TalkBack label (AC2): the area itself is NOT a
            // merged semantics node, so the editor is not swallowed into a
            // button. The reopen surface carries its label only through
            // onClick semantics (TalkBack activation dispatches those, not
            // pointer events), with the touch path below for sighted taps.
            val reopenLabel = stringResource(R.string.keyboard_reopen_label)
            val hiddenEditorLabel = stringResource(R.string.keyboard_hidden_editor_label)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .semantics(mergeDescendants = false) {
                        contentDescription = reopenLabel
                        role = Role.Button
                        onClick {
                            if (connected) {
                                focusRequester.requestFocus()
                                keyboardController?.show()
                            }
                            true
                        }
                    }
                    .pointerInput(connected, keyboardController) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            if (connected) {
                                focusRequester.requestFocus()
                                keyboardController?.show()
                            }
                        }
                    },
            ) {
            BasicTextField(
                value = mirror.value,
                onValueChange = { incoming ->
                    // Q36 return-key interception: the editor is multiline
                    // with ImeAction.None, so the IME's return-symbol key
                    // delivers a line break into the value instead of an
                    // editor action. Strip every line break (never kept in
                    // the mirror) and convert each one into the existing
                    // IME-Enter behaviour — Enter key code with armed
                    // modifiers applied, one-shots consumed, mirror
                    // cleared — before any diffing happens.
                    val stripped = stripLineBreaks(incoming)
                    if (stripped.enters > 0) {
                        if (connected) {
                            repeat(stripped.enters) { onImeEnter() }
                        } else {
                            mirror.value = stripped.value
                        }
                        return@BasicTextField
                    }
                    // Non-selectable mirror (issue #21): typed text must
                    // never leave the Phone readable, so no selection is
                    // ever kept — any selection the IME tries to apply is
                    // collapsed to the end of the text (where the PC cursor
                    // sits), and the mirror is never copied to a clipboard.
                    val newValue = if (incoming.selection.collapsed) {
                        incoming
                    } else {
                        incoming.copy(selection = TextRange(incoming.text.length))
                    }
                    mirror.value = newValue
                    // While the IME is composing, the text is not committed
                    // yet; send only once composition ends, so the PC never
                    // sees half-composed words or their corrections twice.
                    if (newValue.composition == null && connected) {
                        val edit = mirror.diff(newValue.text)
                        // FR-09: with a modifier active (held or latched) one
                        // committed ASCII letter is a shortcut partner
                        // (Ctrl+C, Win+D), sent as a letter key press and
                        // release — a real key press on the PC, which is what
                        // combines with the held modifier. It did not type
                        // into the PC field, so the field goes back to the
                        // mirror and nothing travels as text.
                        val combo = ModifierCombos.letterKeyFor(edit, modifierKeys.active)
                        if (combo != null) {
                            // Press the active modifiers with the letter,
                            // release the one-shots after (latches and
                            // finger-holds persist) — each committed letter
                            // repeats the combination while they do.
                            withCombination {
                                transport?.letter(combo, down = true)
                                transport?.letter(combo, down = false)
                            }
                            mirror.revertToMirror()
                        } else if (!edit.isEmpty) {
                            transport?.text(edit.text, edit.deleteBefore)
                            mirror.onSent(newValue.text)
                        }
                    }
                },
                enabled = connected,
                // Multiline so the IME shows its return-symbol key instead
                // of a text-labelled action key ("Done"/"Send" — both tried
                // and rejected on the owner's keyboard; Default also fell
                // back to "Done"). A line break delivered by that key is
                // intercepted in onValueChange above and never kept in the
                // mirror (Q36, SPEC §5).
                singleLine = false,
                textStyle = KemonTheme.typography.bodyLarge.copy(color = colors.onSurface),
                // Fully invisible and non-selectable (issue #21): the mirror
                // renders as zero-width spaces — no typed character is ever
                // readable on the Phone, and the transformed text is what
                // accessibility services receive, so TalkBack reads no typed
                // content either. The cursor is hidden for the same reason.
                // Text itself is unchanged and still diffed against the PC
                // as Unicode; non-selectable mirror rules (no copy/paste
                // affordance, selection collapsed to the end) live in
                // onValueChange below.
                visualTransformation = HiddenEditorVisualTransformation,
                cursorBrush = SolidColor(Color.Transparent),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    // Q36: the IME's own Enter is the FR-08 Enter key code —
                    // see onImeEnter and the onValueChange interception.
                    // ImeAction.None with multiline: no action label at all,
                    // so the IME shows its return-symbol key (the explicit
                    // Done/Send actions and Default all rendered as text
                    // labels on the owner's keyboard).
                    imeAction = ImeAction.None,
                ),
                modifier = Modifier
                    .onKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown &&
                            event.key == Key.Enter && connected
                        ) {
                            onImeEnter()
                            true
                        } else {
                            false
                        }
                    }
                    .then(
                        Modifier
                            .fillMaxSize()
                            .focusRequester(focusRequester)
                            // Issue #21 TalkBack label: replaces the field's
                            // own text label, so TalkBack announces where the
                            // text goes and never reads the mirror content.
                            .semantics(mergeDescendants = false) {
                                contentDescription = hiddenEditorLabel
                            },
                    ),
            )
            }
            if (compact) {
                CompactKeysPanel(
                    connected = connected,
                    modifierStates = modifierStates,
                    keyHeight = keyHeight,
                    onSpecialKeyDown = { key ->
                        onSpecialKeyDown(key)
                    },
                    onSpecialKeyUp = { key ->
                        if (connected) {
                            transport?.specialKey(key, down = false)
                            // The panel key's own lift ends the combination
                            // (one-shots consumed, modifiers up) — see
                            // onSpecialKeyDown.
                            modifierKeys.endCombination()
                            onModifiersChanged()
                        }
                    },
                    onModifierDown = { modifier ->
                        modifierKeys.onDown(modifier)
                        onModifiersChanged()
                    },
                    onModifierUp = { modifier ->
                        modifierKeys.onUp(modifier)
                        onModifiersChanged()
                    },
                )
            } else {
                SpecialKeysPanel(
                    connected = connected,
                    keyHeight = keyHeight,
                    onKeyDown = ::onSpecialKeyDown,
                    onKeyUp = { key ->
                        if (connected) {
                            transport?.specialKey(key, down = false)
                            // The panel key's own lift ends the combination
                            // (one-shots consumed, modifiers up) — see
                            // onSpecialKeyDown.
                            modifierKeys.endCombination()
                            onModifiersChanged()
                        }
                    },
                )
                // FR-09: the modifier row (SPEC section 11) — bottom row, like
                // a physical keyboard. Finger-hold is momentary, one tap arms,
                // double-tap latches (UX-SPEC section 3, issue #20); active
                // modifiers turn letters into key combinations.
                ModifierKeysPanel(
                    enabled = connected,
                    modifierStates = modifierStates,
                    keyHeight = keyHeight,
                    onDown = { modifier ->
                        modifierKeys.onDown(modifier)
                        onModifiersChanged()
                    },
                    onUp = { modifier ->
                        modifierKeys.onUp(modifier)
                        onModifiersChanged()
                    },
                )
            }
        }
    }
}

/**
 * FR-08: the special-key panel under the text field (SPEC section 11) —
 * Esc/Tab/Enter/Backspace/Delete, Home/End/PgUp/PgDn, then the arrows.
 * Every key is a 48dp+ target (SPEC section 10); holding a key keeps it
 * down on the PC until lift, exactly like the mouse buttons.
 */
@Composable
private fun SpecialKeysPanel(
    connected: Boolean,
    keyHeight: Dp = STANDARD_KEY_HEIGHT,
    onKeyDown: (SpecialKey) -> Unit,
    onKeyUp: (SpecialKey) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        ) {
            SpecialKeyButton("Esc", stringResource(R.string.keyboard_key_escape), connected, Modifier.weight(1f), keyHeight, SpecialKey.Escape, onKeyDown, onKeyUp)
            SpecialKeyButton("Tab", stringResource(R.string.keyboard_key_tab), connected, Modifier.weight(1f), keyHeight, SpecialKey.Tab, onKeyDown, onKeyUp)
            SpecialKeyButton("Enter", stringResource(R.string.keyboard_key_enter), connected, Modifier.weight(1f), keyHeight, SpecialKey.Enter, onKeyDown, onKeyUp)
            SpecialKeyButton("Bksp", stringResource(R.string.keyboard_key_backspace), connected, Modifier.weight(1f), keyHeight, SpecialKey.Backspace, onKeyDown, onKeyUp)
            SpecialKeyButton("Del", stringResource(R.string.keyboard_key_delete), connected, Modifier.weight(1f), keyHeight, SpecialKey.Delete, onKeyDown, onKeyUp)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        ) {
            SpecialKeyButton("Home", stringResource(R.string.keyboard_key_home), connected, Modifier.weight(1f), keyHeight, SpecialKey.Home, onKeyDown, onKeyUp)
            SpecialKeyButton("End", stringResource(R.string.keyboard_key_end), connected, Modifier.weight(1f), keyHeight, SpecialKey.End, onKeyDown, onKeyUp)
            SpecialKeyButton("PgUp", stringResource(R.string.keyboard_key_page_up), connected, Modifier.weight(1f), keyHeight, SpecialKey.PageUp, onKeyDown, onKeyUp)
            SpecialKeyButton("PgDn", stringResource(R.string.keyboard_key_page_down), connected, Modifier.weight(1f), keyHeight, SpecialKey.PageDown, onKeyDown, onKeyUp)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        ) {
            SpecialKeyButton("\u2190", stringResource(R.string.keyboard_key_arrow_left), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowLeft, onKeyDown, onKeyUp)
            SpecialKeyButton("\u2191", stringResource(R.string.keyboard_key_arrow_up), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowUp, onKeyDown, onKeyUp)
            SpecialKeyButton("\u2193", stringResource(R.string.keyboard_key_arrow_down), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowDown, onKeyDown, onKeyUp)
            SpecialKeyButton("\u2192", stringResource(R.string.keyboard_key_arrow_right), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowRight, onKeyDown, onKeyUp)
        }
    }
}

/** One FR-08 special-key button: press on touch-down, release on lift or disposal. */
@Composable
private fun SpecialKeyButton(
    label: String,
    description: String,
    enabled: Boolean,
    modifier: Modifier,
    keyHeight: Dp = STANDARD_KEY_HEIGHT,
    specialKey: SpecialKey,
    onKeyDown: (SpecialKey) -> Unit,
    onKeyUp: (SpecialKey) -> Unit,
) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)

    Surface(
        modifier = modifier
            .heightIn(min = keyHeight)
            .semantics { contentDescription = description }
            .clip(shape)
            .border(1.dp, colors.outlineVariant, shape),
        shape = shape,
        color = colors.surfaceContainerHigh.copy(alpha = if (enabled) 1f else 0.6f),
        contentColor = colors.onSurface,
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = keyHeight)
                .pointerInput(enabled, specialKey) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!enabled) return@awaitEachGesture
                        try {
                            onKeyDown(specialKey)
                            while (true) {
                                val event = awaitPointerEvent()
                                val lifted = event.changes.firstOrNull {
                                    it.id == down.id && !it.pressed
                                }
                                if (lifted != null) break
                            }
                        } finally {
                            // Also runs on disposal: a held key is never
                            // left down by this side (the agent also
                            // releases held keys when the Session ends).
                            onKeyUp(specialKey)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = KemonTheme.typography.labelLarge,
                color = colors.onSurface,
            )
        }
    }
}

/** One modifier key's labels, one row of [ModifierKeysPanel]: its [key] plus its label and three TalkBack strings. */
private class ModifierDescriptor(
    val key: KeyboardModifier,
    val label: String,
    val description: String,
    val armedDescription: String,
    val latchedDescription: String,
)

/**
 * FR-09: the modifier row under the special keys (SPEC section 11) — Ctrl,
 * Alt, Shift, Win, one 48dp+ target each. UX-SPEC section 3 (issue #20):
 * press and hold is momentary; a single tap arms a one-shot; a double-tap
 * latches; a tap on a latched button unlatches. Pressed, armed and latched
 * are visibly distinct (see [ModifierButton]) with per-state TalkBack
 * labels, and while any modifier is active a committed letter — or a panel
 * special key — becomes a key combination instead of text.
 */
@Composable
private fun ModifierKeysPanel(
    enabled: Boolean,
    modifierStates: Map<KeyboardModifier, ModifierState>,
    keyHeight: Dp = STANDARD_KEY_HEIGHT,
    onDown: (KeyboardModifier) -> Unit,
    onUp: (KeyboardModifier) -> Unit,
) {
    val descriptors = listOf(
        ModifierDescriptor(
            KeyboardModifier.Ctrl,
            "Ctrl",
            stringResource(R.string.keyboard_key_ctrl),
            stringResource(R.string.keyboard_key_ctrl_armed),
            stringResource(R.string.keyboard_key_ctrl_latched),
        ),
        ModifierDescriptor(
            KeyboardModifier.Alt,
            "Alt",
            stringResource(R.string.keyboard_key_alt),
            stringResource(R.string.keyboard_key_alt_armed),
            stringResource(R.string.keyboard_key_alt_latched),
        ),
        ModifierDescriptor(
            KeyboardModifier.Shift,
            "Shift",
            stringResource(R.string.keyboard_key_shift),
            stringResource(R.string.keyboard_key_shift_armed),
            stringResource(R.string.keyboard_key_shift_latched),
        ),
        ModifierDescriptor(
            KeyboardModifier.Win,
            "Win",
            stringResource(R.string.keyboard_key_win),
            stringResource(R.string.keyboard_key_win_armed),
            stringResource(R.string.keyboard_key_win_latched),
        ),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
    ) {
        for (descriptor in descriptors) {
            ModifierButton(descriptor, enabled, Modifier.weight(1f), keyHeight, modifierStates, onDown, onUp)
        }
    }
}

/**
 * One FR-09 modifier button: press on touch-down, release on lift or
 * disposal. The state decisions live in [ModifierKeys]; this only renders
 * the state — visibly distinct per UX-SPEC section 3: Pressed uses the
 * primary container fill (DESIGN.md reserves primary containers for active
 * controls), Armed adds a thick primary outline to the resting surface,
 * Latched uses the tertiary container with a hairline outline, and None is
 * the plain resting keycap. TalkBack reads the per-state label (issue #20:
 * name + "tap once to arm, double-tap to latch" / "armed" / "latched");
 * Pressed keeps the plain name label.
 */
@Composable
private fun ModifierButton(
    descriptor: ModifierDescriptor,
    enabled: Boolean,
    modifier: Modifier,
    keyHeight: Dp = STANDARD_KEY_HEIGHT,
    modifierStates: Map<KeyboardModifier, ModifierState>,
    onDown: (KeyboardModifier) -> Unit,
    onUp: (KeyboardModifier) -> Unit,
) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)
    val key = descriptor.key
    val state = modifierStates[key] ?: ModifierState.None
    val talkBack = when (state) {
        ModifierState.Armed -> descriptor.armedDescription
        ModifierState.Latched -> descriptor.latchedDescription
        ModifierState.None, ModifierState.Pressed -> descriptor.description
    }
    val (container, contentColor) = when (state) {
        ModifierState.Pressed -> colors.primaryContainer to colors.onPrimaryContainer
        ModifierState.Latched ->
            colors.tertiaryContainer.copy(alpha = if (enabled) 1f else 0.6f) to colors.onTertiaryContainer
        ModifierState.Armed, ModifierState.None ->
            colors.surfaceContainerHigh.copy(alpha = if (enabled) 1f else 0.6f) to colors.onSurface
    }
    val borderColor = if (state == ModifierState.Armed) colors.primary else colors.outlineVariant
    val borderWidth = if (state == ModifierState.Armed) 2.dp else 1.dp

    Surface(
        modifier = modifier
            .heightIn(min = keyHeight)
            .semantics { contentDescription = talkBack }
            .clip(shape)
            .border(borderWidth, borderColor, shape),
        shape = shape,
        color = container,
        contentColor = contentColor,
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = keyHeight)
                .pointerInput(enabled, key) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!enabled) return@awaitEachGesture
                        try {
                            onDown(key)
                            while (true) {
                                val event = awaitPointerEvent()
                                val lifted = event.changes.firstOrNull {
                                    it.id == down.id && !it.pressed
                                }
                                if (lifted != null) break
                            }
                        } finally {
                            // Also runs on disposal: releasing the touch
                            // lands the ModifierKeys state decision
                            // (arm/latch/cancel/release). A latched modifier
                            // stays latched (it was never pressed); the
                            // screen's disposal releases everything.
                            onUp(key)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = descriptor.label,
                style = KemonTheme.typography.labelLarge,
                color = contentColor,
            )
        }
    }
}

/** Left and right buttons below the movement area; press and hold works. */
@Composable
private fun ButtonRow(
    transport: InputTransport?,
    connected: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterMd),
    ) {
        // Issue #22 (SPEC section 11): a light haptic tick on each button
        // press (down only — a drag hold must not buzz on lift).
        val clickHaptics = rememberClickHaptics()
        TouchpadButton(
            text = stringResource(R.string.touchpad_left_click),
            badge = stringResource(R.string.touchpad_hold_to_drag),
            enabled = connected,
            modifier = Modifier.weight(1f),
            onPress = { down ->
                if (down) clickHaptics()
                transport?.mouseButton(MouseButton.Left, down)
            },
        )
        TouchpadButton(
            text = stringResource(R.string.touchpad_right_click),
            badge = null,
            enabled = connected,
            modifier = Modifier.weight(1f),
            onPress = { down ->
                if (down) clickHaptics()
                transport?.mouseButton(MouseButton.Right, down)
            },
        )
    }
}

/** One 48dp+ tactile mouse button: down on press, up on lift or disposal. */
@Composable
private fun TouchpadButton(
    text: String,
    badge: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onPress: (down: Boolean) -> Unit,
) {
    val colors = KemonTheme.colors
    val shape = RoundedCornerShape(KemonDimens.CardCorner)

    Surface(
        modifier = modifier.heightIn(min = 60.dp),
        shape = shape,
        color = colors.surfaceContainerHigh.copy(alpha = if (enabled) 1f else 0.6f),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 60.dp)
                .pointerInput(enabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!enabled) return@awaitEachGesture
                        try {
                            onPress(true)
                            while (true) {
                                val event = awaitPointerEvent()
                                val lifted = event.changes.firstOrNull {
                                    it.id == down.id && !it.pressed
                                }
                                if (lifted != null) break
                            }
                        } finally {
                            // Also runs when the gesture scope is disposed:
                            // a held button is never left down.
                            onPress(false)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.padding(vertical = KemonDimens.GutterMd),
                verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterXs),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = text,
                    style = KemonTheme.typography.labelLarge,
                    color = colors.onSurface,
                )
                if (badge != null) {
                    Text(
                        text = badge,
                        style = KemonTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Issue #21 AC5: the compact landscape arrangement — two wide rows using
 * the landscape width (all 13 special keys, then the 4 modifiers) at
 * reduced key height, so every key fits and stays reachable with the IME
 * open in landscape. Same press/release behaviour and TalkBack labels as
 * the portrait panels; only the layout differs.
 */
@Composable
private fun CompactKeysPanel(
    connected: Boolean,
    modifierStates: Map<KeyboardModifier, ModifierState>,
    keyHeight: Dp,
    onSpecialKeyDown: (SpecialKey) -> Unit,
    onSpecialKeyUp: (SpecialKey) -> Unit,
    onModifierDown: (KeyboardModifier) -> Unit,
    onModifierUp: (KeyboardModifier) -> Unit,
) {
    val descriptors = listOf(
        ModifierDescriptor(
            KeyboardModifier.Ctrl,
            "Ctrl",
            stringResource(R.string.keyboard_key_ctrl),
            stringResource(R.string.keyboard_key_ctrl_armed),
            stringResource(R.string.keyboard_key_ctrl_latched),
        ),
        ModifierDescriptor(
            KeyboardModifier.Alt,
            "Alt",
            stringResource(R.string.keyboard_key_alt),
            stringResource(R.string.keyboard_key_alt_armed),
            stringResource(R.string.keyboard_key_alt_latched),
        ),
        ModifierDescriptor(
            KeyboardModifier.Shift,
            "Shift",
            stringResource(R.string.keyboard_key_shift),
            stringResource(R.string.keyboard_key_shift_armed),
            stringResource(R.string.keyboard_key_shift_latched),
        ),
        ModifierDescriptor(
            KeyboardModifier.Win,
            "Win",
            stringResource(R.string.keyboard_key_win),
            stringResource(R.string.keyboard_key_win_armed),
            stringResource(R.string.keyboard_key_win_latched),
        ),
    )
    Column(verticalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        ) {
            SpecialKeyButton("Esc", stringResource(R.string.keyboard_key_escape), connected, Modifier.weight(1f), keyHeight, SpecialKey.Escape, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("Tab", stringResource(R.string.keyboard_key_tab), connected, Modifier.weight(1f), keyHeight, SpecialKey.Tab, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("Enter", stringResource(R.string.keyboard_key_enter), connected, Modifier.weight(1f), keyHeight, SpecialKey.Enter, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("Bksp", stringResource(R.string.keyboard_key_backspace), connected, Modifier.weight(1f), keyHeight, SpecialKey.Backspace, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("Del", stringResource(R.string.keyboard_key_delete), connected, Modifier.weight(1f), keyHeight, SpecialKey.Delete, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("Home", stringResource(R.string.keyboard_key_home), connected, Modifier.weight(1f), keyHeight, SpecialKey.Home, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("End", stringResource(R.string.keyboard_key_end), connected, Modifier.weight(1f), keyHeight, SpecialKey.End, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("PgUp", stringResource(R.string.keyboard_key_page_up), connected, Modifier.weight(1f), keyHeight, SpecialKey.PageUp, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("PgDn", stringResource(R.string.keyboard_key_page_down), connected, Modifier.weight(1f), keyHeight, SpecialKey.PageDown, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("\u2190", stringResource(R.string.keyboard_key_arrow_left), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowLeft, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("\u2191", stringResource(R.string.keyboard_key_arrow_up), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowUp, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("\u2193", stringResource(R.string.keyboard_key_arrow_down), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowDown, onSpecialKeyDown, onSpecialKeyUp)
            SpecialKeyButton("\u2192", stringResource(R.string.keyboard_key_arrow_right), connected, Modifier.weight(1f), keyHeight, SpecialKey.ArrowRight, onSpecialKeyDown, onSpecialKeyUp)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KemonDimens.GutterSm),
        ) {
            for (descriptor in descriptors) {
                ModifierButton(descriptor, connected, Modifier.weight(1f), keyHeight, modifierStates, onModifierDown, onModifierUp)
            }
        }
    }
}

/** Standard (portrait) key height: the SPEC section 10 48dp+ target. */
private val STANDARD_KEY_HEIGHT = 48.dp

/**
 * Issue #21 AC5: reduced landscape key height — the only height at which
 * two rows of keys fit in the space remaining above the IME in landscape.
 * Deliberately below the portrait 48dp target; landscape reachability
 * (AC5) takes precedence here because the alternative is keys clipped
 * below the keyboard entirely.
 */
private val LANDSCAPE_KEY_HEIGHT = 36.dp

/** How far a finger may travel while a gesture still counts as a tap. */
private val TAP_SLOP_DP = 8.dp

/**
 * How far the two-finger centroid must travel before scrolling activates;
 * larger than the tap slop so landing stagger or jitter never eats a
 * two-finger tap. The swallowed travel then flows as scroll deltas, so a
 * deliberate drag loses nothing.
 */
private val SCROLL_ACTIVATION_SLOP_DP = 12.dp

/** A one-finger tap must lift within this window. */
private const val ONE_FINGER_TAP_TIMEOUT_MS = 250L

/**
 * A two-finger tap must land and lift within this window (from the second
 * finger landing to the last lifting). Landing and lifting two fingers is
 * naturally less synchronised than a one-finger tap, so this window is its
 * own, larger value.
 */
private const val TWO_FINGER_TAP_TIMEOUT_MS = 350L

/**
 * FR-06 tap-hold threshold: hold one finger still this long, then drag —
 * the left button stays pressed for the drag (text selection, dragging
 * windows) and releases on lift.
 */
private const val DRAG_HOLD_TIMEOUT_MS = 500L
