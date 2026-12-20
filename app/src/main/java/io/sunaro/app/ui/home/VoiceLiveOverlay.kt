// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.appearance.AmbientStyle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.ui.onboarding.DeepSeekSignIn
import io.sunaro.app.ui.onboarding.AccountVoiceOption
import io.sunaro.app.ui.onboarding.ModelButton
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.core.voice.VoicePermission
import io.sunaro.app.core.voice.VoicePermission.Action
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.setReasoningEffort
import io.sunaro.app.ui.shell.setVoiceFullDuplex
import io.sunaro.app.ui.shell.startVoiceLive
import io.sunaro.app.ui.shell.stopVoiceLive
import io.sunaro.app.ui.shell.tapVoiceOrb
import io.sunaro.app.ui.shell.toggleVoiceMute
import io.sunaro.app.ui.shell.toggleVoicePause
import io.sunaro.app.ui.shell.voiceLiveState
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gemini Live inspired full-screen real-time Voice Companion overlay with multi-vendor ASR/TTS & Full-Duplex barge-in.
 */
@Composable
fun VoiceLiveOverlay(
    vm: SunaroViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val voiceState by vm.voiceLiveState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val mood by vm.mood.collectAsStateWithLifecycle()
    val session by vm.activeSessionId.collectAsStateWithLifecycle()
    val signedIn by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val whale = settings.persona == HomePersona.WHALE
    if (whale && (!settings.voice.accountVoice || !signedIn)) {
        BackHandler(onBack = onDismiss)
        Column(Modifier.fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.whale_voice_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.whale_voice_note))
            if (!signedIn) DeepSeekSignIn(vm, compact = true) else AccountVoiceOption(vm)
            ModelButton(stringResource(R.string.whale_voice_return), SunaroIcons.Back, primary = false,
                onClick = onDismiss)
        }
        return
    }

    fun micAllowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    fun cameraAllowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var hasMicPerm by remember { mutableStateOf(micAllowed()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val microphoneEntry = remember(lifecycleOwner) { VoicePermission(openOnEntry = true) }
    val cameraEntry = remember(lifecycleOwner) { VoicePermission() }

    var useCamera by remember { mutableStateOf(false) }
    var explainCamera by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val allowed = granted && cameraAllowed()
        if (!allowed && cameraEntry.awaitingResult) {
            cameraDenied = true
            explainCamera = true
        }
        if (cameraEntry.result(allowed) == Action.OPEN) useCamera = true
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPerm = granted && micAllowed()
        if (microphoneEntry.result(hasMicPerm) == Action.OPEN && !useCamera) vm.startVoiceLive()
    }

    fun enterVoice(action: Action) {
        if (useCamera) return
        when (action) {
            Action.REQUEST -> micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            Action.OPEN -> vm.startVoiceLive()
            Action.NONE -> Unit
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    hasMicPerm = micAllowed()
                    if (cameraEntry.resume(cameraAllowed()) == Action.OPEN) useCamera = true
                    enterVoice(microphoneEntry.resume(hasMicPerm))
                }
                Lifecycle.Event.ON_PAUSE -> {
                    cameraEntry.pause()
                    microphoneEntry.pause()
                    vm.core.voiceLive.pauseSession()
                }
                Lifecycle.Event.ON_STOP -> {
                    cameraEntry.stop()
                    microphoneEntry.stop()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cameraEntry.stop()
            microphoneEntry.stop()
            vm.stopVoiceLive()
        }
    }

    val handleClose = {
        cameraEntry.stop()
        microphoneEntry.stop()
        vm.stopVoiceLive()
        onDismiss()
    }
    BackHandler(onBack = handleClose)

    fun openCamera() {
        if (!cameraEntry.foreground) return
        if (whale && !settings.access.accountVision) {
            android.widget.Toast.makeText(context, R.string.whale_vision_note, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (cameraAllowed()) useCamera = true else explainCamera = true
    }
    fun microphone() {
        if (!microphoneEntry.foreground) return
        val allowed = micAllowed()
        if (!hasMicPerm || !allowed) enterVoice(microphoneEntry.request(allowed)) else vm.toggleVoiceMute()
        hasMicPerm = allowed
    }
    fun togglePause() {
        if (!microphoneEntry.foreground) return
        if (hasMicPerm && micAllowed()) vm.toggleVoicePause() else microphone()
    }

    if (explainCamera) io.sunaro.app.ui.vision.CameraNotice(
        denied = cameraDenied,
        onOpen = {
            explainCamera = false
            when (cameraEntry.request(cameraAllowed())) {
                Action.OPEN -> useCamera = true
                Action.REQUEST -> cameraLauncher.launch(Manifest.permission.CAMERA)
                Action.NONE -> Unit
            }
        },
        dismiss = { explainCamera = false }
    )

    if (useCamera) {
        io.sunaro.app.ui.vision.CameraConversation(
            vm, preferVoice = hasMicPerm && !voiceState.muted && !voiceState.paused,
            onVoiceMic = ::microphone, onCloseCamera = {
                hasMicPerm = micAllowed()
                useCamera = false
            }, onEnd = handleClose
        )
        return
    }

    val targetEnergy = when {
        !hasMicPerm || voiceState.paused -> 0.22f
        voiceState.muted -> 0.30f
        voiceState.phase == VoicePhase.SPEAKING -> (0.58f + voiceState.micEnergy * 0.42f).coerceIn(0.45f, 1.0f)
        voiceState.phase == VoicePhase.THINKING || voiceState.phase == VoicePhase.TRANSCRIBING -> 0.52f
        else -> (0.36f + voiceState.micEnergy * 0.85f).coerceIn(0.36f, 1.15f)
    }

    val activeEnergyState = animateFloatAsState(
        targetValue = targetEnergy,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "voice_energy"
    )

    val infinite = rememberInfiniteTransition(label = "voice_live_wave")
    val phaseState = infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "voice_phase"
    )
    val pulseState = infinite.animateFloat(
        initialValue = 0.74f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "voice_pulse"
    )

    val ink = MaterialTheme.colorScheme.onBackground
    val soft = visuals.ambient == AmbientStyle.SOFT_ORB
    val cMood = visuals.moodColor(mood)
    val cPrimary = visuals.aurora.getOrElse(1) { MaterialTheme.colorScheme.primary }
    val cCyan = visuals.edgeA
    val cMagenta = visuals.edgeB

    val background = MaterialTheme.colorScheme.background
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
    ) {
        val compact = maxHeight < 480.dp
        if (soft) {
            SoftOrbGlow(mood)
        } else {
            VoiceAurora(activeEnergyState, phaseState, pulseState, cPrimary, cCyan, cMagenta, cMood)
        }
        if (visuals.hasParticles && visuals.microFx.breathingGlow) {
            ParticleSpirit(Modifier.fillMaxSize(), visuals.spirit, mood, energy = activeEnergyState, ambient = true)
        }
        // Quiet the animated backdrop behind the header and glass dock.
        val edge = background.copy(alpha = if (visuals.isDark) .46f else .68f)
        val clear = background.copy(alpha = 0f)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to edge, .28f to clear, .68f to clear, 1f to edge
        )))
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            io.sunaro.app.ui.vision.LiveStorageNotice(vm)
            // Top header: status dot + Sunaro Live + Full-Duplex & Reasoning Effort quick pills
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val dotActive = !voiceState.paused && hasMicPerm && !voiceState.muted
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .drawBehind {
                                drawCircle(if (!dotActive) ink.copy(alpha = 0.42f)
                                    else cMood.copy(alpha = (0.55f + 0.45f * pulseState.value).coerceIn(0f, 1f)))
                            }
                    )
                    Text(
                        text = stringResource(if (session.isTemporaryChat) R.string.history_temporary_label else R.string.voice_live_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = ink.copy(alpha = 0.96f)
                    )
                }

                var duplexMenuOpen by remember { mutableStateOf(false) }
                var effortMenuOpen by remember { mutableStateOf(false) }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        TopCapsulePill(
                            text = if (settings.voice.smartDuplex) stringResource(R.string.setup_smart) else if (voiceState.fullDuplex) {
                                stringResource(R.string.voice_live_duplex_on)
                            } else {
                                stringResource(R.string.voice_live_duplex_off)
                            },
                            highlighted = voiceState.fullDuplex,
                            accent = cCyan,
                            onClick = { duplexMenuOpen = true }
                        )
                        DropdownMenu(
                            expanded = duplexMenuOpen,
                            onDismissRequest = { duplexMenuOpen = false },
                            containerColor = MaterialTheme.colorScheme.surface,
                            shape = SunaroRadius.Md
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.setup_smart)) },
                                trailingIcon = if (settings.voice.smartDuplex) {
                                    { SunaroIcon(SunaroIcons.Check, null, tint = cCyan, size = 16.dp) }
                                } else null,
                                onClick = { vm.core.voiceLive.useSmartDuplex(); duplexMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.voice_live_duplex_off),
                                        color = ink.copy(alpha = 0.92f)
                                    )
                                },
                                trailingIcon = if (!settings.voice.smartDuplex && !voiceState.fullDuplex) {
                                    {
                                        SunaroIcon(
                                            icon = SunaroIcons.Check,
                                            contentDescription = null,
                                            tint = cCyan,
                                            size = 16.dp
                                        )
                                    }
                                } else null,
                                onClick = {
                                    vm.setVoiceFullDuplex(false)
                                    duplexMenuOpen = false
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.voice_live_duplex_on),
                                        color = ink.copy(alpha = 0.92f)
                                    )
                                },
                                trailingIcon = if (!settings.voice.smartDuplex && voiceState.fullDuplex) {
                                    {
                                        SunaroIcon(
                                            icon = SunaroIcons.Check,
                                            contentDescription = null,
                                            tint = cCyan,
                                            size = 16.dp
                                        )
                                    }
                                } else null,
                                onClick = {
                                    vm.setVoiceFullDuplex(true)
                                    duplexMenuOpen = false
                                }
                            )
                        }
                    }

                    Box {
                        TopCapsulePill(
                            text = stringResource(
                                R.string.voice_live_effort_fmt,
                                settings.brain.reasoningEffort.label
                            ),
                            highlighted = false,
                            accent = cMood,
                            onClick = { effortMenuOpen = true }
                        )
                        DropdownMenu(
                            expanded = effortMenuOpen,
                            onDismissRequest = { effortMenuOpen = false },
                            containerColor = MaterialTheme.colorScheme.surface,
                            shape = SunaroRadius.Md
                        ) {
                            ReasoningEffort.entries.forEach { effort ->
                                val selected = settings.brain.reasoningEffort == effort
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = effort.label,
                                            color = ink.copy(alpha = 0.92f)
                                        )
                                    },
                                    trailingIcon = if (selected) {
                                        {
                                            SunaroIcon(
                                                icon = SunaroIcons.Check,
                                                contentDescription = null,
                                                tint = cMood,
                                                size = 16.dp
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        vm.setReasoningEffort(effort)
                                        effortMenuOpen = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Keep controls fixed while long transcripts scroll independently.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 20.dp, Alignment.CenterVertically),
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 12.dp)
            ) {
                val orbAction = when {
                    !hasMicPerm -> R.string.voice_live_grant_mic
                    voiceState.paused -> R.string.voice_resume
                    voiceState.phase == VoicePhase.SPEAKING -> R.string.live_interrupt
                    voiceState.muted -> R.string.voice_unmute
                    voiceState.phase == VoicePhase.LISTENING -> R.string.home_voice_finish
                    else -> null
                }
                val orbLabel = orbAction?.let { stringResource(it) }
                val interaction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .size(if (compact) 88.dp else 172.dp)
                        .pressScale(interaction, pressedScale = .95f)
                        .semantics { if (orbLabel != null) contentDescription = orbLabel }
                        .clickable(
                            enabled = orbAction != null,
                            role = Role.Button,
                            interactionSource = interaction,
                            indication = null,
                            onClick = {
                                if (!microphoneEntry.foreground) return@clickable
                                if (!hasMicPerm || !micAllowed()) {
                                    microphone()
                                } else if (orbAction == R.string.voice_unmute) {
                                    vm.toggleVoiceMute()
                                } else {
                                    vm.tapVoiceOrb()
                                }
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (soft || visuals.hasParticles) {
                        CompanionAvatar(Modifier.fillMaxSize(), mood, energy = activeEnergyState)
                    }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val activeEnergy = activeEnergyState.value
                        val phase = phaseState.value
                        val pulse = pulseState.value
                        val rOuter = size.minDimension * (0.44f + 0.06f * pulse * activeEnergy)
                        val rInner = size.minDimension * (0.30f + 0.05f * (1f - pulse) * activeEnergy)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    cMood.copy(alpha = (0.36f * activeEnergy).coerceIn(0f, 0.75f)),
                                    cMagenta.copy(alpha = (0.16f * activeEnergy).coerceIn(0f, 0.45f)),
                                    Color.Transparent
                                ),
                                center = center,
                                radius = rOuter * 1.18f
                            ),
                            radius = rOuter * 1.18f,
                            center = center
                        )
                        if (!soft && !visuals.hasParticles) drawCircle(
                            brush = Brush.sweepGradient(
                                colors = listOf(cCyan, cPrimary, cMagenta, cMood, cCyan)
                            ),
                            radius = rInner,
                            center = center,
                            style = Stroke(width = 1.dp.toPx()),
                            alpha = (0.80f * activeEnergy).coerceIn(0.25f, 1f)
                        )

                        val barCount = 5
                        val spacing = 9.dp.toPx()
                        val startX = center.x - ((barCount - 1) * spacing) / 2f
                        for (i in 0 until barCount) {
                            val wave = 0.35f + 0.65f * ((sin(phase * 1.8f + i * 0.9f) + 1f) * 0.5f)
                            val envelope = 1f - kotlin.math.abs(i - 2) * 0.38f
                            val bh = (23f + 34f * wave * activeEnergy).dp.toPx() * envelope
                            drawLine(
                                color = ink.copy(alpha = 0.90f),
                                start = Offset(startX + i * spacing, center.y - bh / 2f),
                                end = Offset(startX + i * spacing, center.y + bh / 2f),
                                strokeWidth = 3.5.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }

                val headline = when {
                    !hasMicPerm -> stringResource(R.string.voice_live_need_mic_perm)
                    voiceState.paused -> stringResource(R.string.voice_live_state_paused)
                    voiceState.muted -> stringResource(R.string.voice_live_state_muted)
                    voiceState.phase == VoicePhase.TRANSCRIBING -> stringResource(R.string.voice_live_phase_transcribing)
                    voiceState.phase == VoicePhase.THINKING -> stringResource(R.string.voice_live_phase_thinking)
                    voiceState.phase == VoicePhase.SPEAKING -> stringResource(R.string.voice_live_phase_speaking, LocalSunaroVisuals.current.companionName)
                    else -> stringResource(R.string.voice_live_phase_listening)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = headline,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleLarge,
                        color = ink.copy(alpha = 0.95f),
                        textAlign = TextAlign.Center
                    )

                    if (voiceState.userTranscript.isNotBlank()) {
                        LiveTranscript("“${voiceState.userTranscript}”", ink, assistant = false)
                    }
                    if (voiceState.assistantTranscript.isNotBlank()) {
                        LiveTranscript(voiceState.assistantTranscript, ink, assistant = true)
                    }

                    val subHint = when {
                        !hasMicPerm -> stringResource(R.string.voice_live_grant_mic)
                        voiceState.statusHint.isNotBlank() -> voiceState.statusHint
                        else -> stringResource(R.string.voice_live_tap_orb_hint)
                    }
                    Text(
                        text = subHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = ink.copy(alpha = if (visuals.isDark) .76f else .82f),
                        textAlign = TextAlign.Center
                    )
                }
            }

            LiveDock(
                camera = false, muted = !hasMicPerm || voiceState.muted, paused = voiceState.paused,
                onCamera = ::openCamera, onMic = ::microphone, onPause = ::togglePause, onEnd = handleClose
            )
        }
    }
}

@Composable
private fun TopCapsulePill(
    text: String,
    highlighted: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val shape = SunaroRadius.Pill
    val visuals = LocalSunaroVisuals.current
    val ink = MaterialTheme.colorScheme.onSurface
    val interaction = remember { MutableInteractionSource() }
    val contentColor = if (highlighted) ink else ink.copy(alpha = 0.84f)
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .pressScale(interaction, pressedScale = 0.94f)
            .clip(shape)
            .background(
                if (highlighted) accent.copy(alpha = if (visuals.isDark) .24f else .14f)
                    .compositeOver(MaterialTheme.colorScheme.surface)
                else visuals.materials.chrome
            )
            .border(
                width = 0.5.dp,
                color = if (highlighted) accent.copy(alpha = .58f) else visuals.materials.hairline,
                shape = shape
            )
            .clickable(
                interactionSource = interaction,
                role = Role.Button,
                indication = null,
                onClick = onClick
            )
            .padding(start = 11.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor
            )
            SunaroIcon(
                icon = SunaroIcons.ChevronDown,
                contentDescription = null,
                tint = contentColor.copy(alpha = 0.78f),
                size = 13.dp
            )
        }
    }
}


@Composable
private fun VoiceAurora(
    activeEnergyState: State<Float>,
    phaseState: State<Float>,
    pulseState: State<Float>,
    cPrimary: Color,
    cCyan: Color,
    cMagenta: Color,
    cMood: Color
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val activeEnergy = activeEnergyState.value
        val phase = phaseState.value
        val pulse = pulseState.value
        val w = size.width
        val h = size.height
        val e = activeEnergy * pulse
        val tideH = h * (0.44f + 0.10f * e)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Transparent,
                    cPrimary.copy(alpha = (0.14f * e).coerceIn(0f, 0.45f)),
                    cCyan.copy(alpha = (0.28f * e).coerceIn(0f, 0.65f)),
                    cMood.copy(alpha = (0.42f * e).coerceIn(0f, 0.80f))
                ),
                startY = h - tideH,
                endY = h
            ),
            topLeft = Offset(0f, h - tideH),
            size = Size(w, tideH)
        )
        val p1 = Offset(w * (0.24f + 0.18f * cos(phase)), h * (0.90f - 0.05f * sin(phase)))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cCyan.copy(alpha = (0.58f * e).coerceIn(0f, 0.85f)), Color.Transparent),
                center = p1,
                radius = w * 0.68f
            ),
            radius = w * 0.68f,
            center = p1
        )
        val p2 = Offset(w * (0.76f - 0.16f * sin(phase)), h * (0.88f - 0.05f * cos(phase)))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cMagenta.copy(alpha = (0.52f * e).coerceIn(0f, 0.82f)), Color.Transparent),
                center = p2,
                radius = w * 0.66f
            ),
            radius = w * 0.66f,
            center = p2
        )
        val p3 = Offset(w * (0.50f + 0.14f * sin(phase * 1.3f)), h * 0.94f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cMood.copy(alpha = (0.44f * e).coerceIn(0f, 0.78f)), Color.Transparent),
                center = p3,
                radius = w * 0.52f
            ),
            radius = w * 0.52f,
            center = p3
        )
    }
}
