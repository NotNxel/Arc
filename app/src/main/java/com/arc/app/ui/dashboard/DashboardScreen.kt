package com.arc.app.ui.dashboard

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arc.app.ArcGraph
import com.arc.app.BuildConfig
import com.arc.app.core.model.AppState
import com.arc.app.core.model.EmergencyPass
import com.arc.app.core.model.StudySettings
import com.arc.app.core.model.Surface
import com.arc.app.core.model.YouTubeMode
import com.arc.app.core.model.LimitMode
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.SurfacePolicy
import com.arc.app.core.model.SurfaceSpec
import com.arc.app.core.model.TargetCatalog
import com.arc.app.core.util.AccessibilityStatus
import com.arc.app.ui.card.SignalDot
import com.arc.app.ui.dotmatrix.DotMatrixText
import com.arc.app.ui.dotmatrix.DotProgress
import com.arc.app.ui.theme.ArcColors
import com.arc.app.ui.theme.ArcType
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(vm: DashboardViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val audio = remember(context) { ArcGraph.get(context).audio }
    val askAudio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.onResume() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }

    val target = TargetCatalog.INSTAGRAM
    val padding = WindowInsets.systemBars
        .add(WindowInsets(left = 20.dp, top = 12.dp, right = 20.dp, bottom = 32.dp))
        .asPaddingValues()

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(ArcColors.Base),
        contentPadding = padding,
    ) {
        item { Header(state) }
        if (state.crashed) {
            item {
                Spacer(Modifier.height(20.dp))
                BannerLine(
                    shape = RoundedCornerShape(18.dp),
                    title = "ARC CRASHED // TAP TO COPY REPORT",
                    body = "Paste the copied report to Claude so the exact bug can be fixed.",
                    onClick = { copyReport(context, vm.buildReport()) },
                )
            }
        }
        item {
            Spacer(Modifier.height(20.dp))
            StatusBanner(
                state = state,
                onOpenSettings = { context.startActivity(AccessibilityStatus.settingsIntent()) },
                onOpenAppInfo = { context.startActivity(AccessibilityStatus.appDetailsIntent(context)) },
            )
            if (state.serviceEnabled && state.shortcutBubbleOn) {
                Spacer(Modifier.height(10.dp))
                BannerLine(
                    shape = RoundedCornerShape(18.dp),
                    title = "FLOATING ARC BUTTON ON SCREEN?",
                    body = "That's Android's accessibility shortcut, not ARC. Tap here, open ARC Focus Shield " +
                        "and turn off \"ARC Focus Shield shortcut\". ARC keeps working.",
                    onClick = { context.startActivity(AccessibilityStatus.settingsIntent()) },
                )
            }
        }
        item {
            SectionLabel("LIVE PREVIEW")
            PreviewStage(modules = state.settings.modules, telemetry = state.telemetry, audio = audio)
        }
        item { SectionLabel("${target.displayName.uppercase()} // SURFACES") }
        items(target.surfaces, key = { it.surface.storageKey }) { spec ->
            val key = target.key(spec.surface)
            SurfaceRow(
                spec = spec,
                policy = state.settings.policy(key),
                usedMillis = state.usage.used(key),
                onEnabled = { vm.setEnabled(key, it) },
                onMode = { vm.setMode(key, it) },
                onCustomMinutes = { vm.setCustomMinutes(key, it) },
            ) {
                if (spec.surface == Surface.SHORT_VIDEO) {
                    Spacer(Modifier.height(14.dp))
                    ToggleLine(
                        title = "ALLOW REELS SENT IN CHATS",
                        body = "Off: a Reel a friend sends you is blocked like any Reel. On: it opens as part of DMs.",
                        checked = state.settings.allowReelsFromChats,
                        onToggle = vm::setAllowReelsFromChats,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        item {
            val ytFull = TargetCatalog.YOUTUBE.key(Surface.FULL_APP)
            SectionLabel("YOUTUBE")
            YouTubeBlock(
                mode = state.settings.youtubeMode,
                fullApp = state.settings.policy(ytFull),
                usedMillis = state.usage.used(ytFull),
                topics = state.settings.study.topics,
                onMode = vm::setYouTubeMode,
                onLimit = { m -> if (m == LimitMode.OFF) vm.setYouTubeMode(YouTubeMode.OFF) else vm.setMode(ytFull, m) },
                onCustomMinutes = { vm.setCustomMinutes(ytFull, it) },
                onTopics = vm::setStudyTopics,
            )
        }
        item {
            SectionLabel("EMERGENCY PASS")
            EmergencyBlock(
                pass = state.settings.emergency,
                today = state.usage.epochDay,
                onEnabled = { vm.setEmergency(enabled = it) },
                onMinutes = { vm.setEmergency(minutes = it) },
                onUses = { vm.setEmergency(usesPerDay = it) },
                onStart = vm::startEmergency,
                onEnd = vm::endEmergency,
            )
        }
        item {
            SectionLabel("OVERLAY CARD")
            ModuleBlock(
                modules = state.settings.modules,
                audioGranted = state.audioCaptureGranted,
                onChange = vm::updateModules,
                onGrantAudio = { askAudio.launch(Manifest.permission.RECORD_AUDIO) },
            )
        }
        item { Footer(onCopyReport = { copyReport(context, vm.buildReport()) }) }
    }
}

@Composable
private fun Header(state: AppState) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            DotMatrixText("ARC", dot = 6.dp, gap = 2.5.dp)
            Spacer(Modifier.height(10.dp))
            Text("FOCUS SHIELD // INSTAGRAM + YOUTUBE", style = ArcType.label, color = ArcColors.Muted)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SignalDot(on = state.serviceRunning)
            Spacer(Modifier.width(8.dp))
            Text(if (state.serviceRunning) "LIVE" else "IDLE", style = ArcType.label, color = ArcColors.Ink)
        }
    }
}

@Composable
private fun StatusBanner(state: AppState, onOpenSettings: () -> Unit, onOpenAppInfo: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    when {
        !state.serviceEnabled -> Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(1.dp, ArcColors.Ink, shape)
                .clickable(onClick = onOpenSettings)
                .padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignalDot()
                Spacer(Modifier.width(10.dp))
                Text("ARC SERVICE IS OFF", style = ArcType.label, color = ArcColors.Ink, modifier = Modifier.weight(1f))
                Text("ENABLE >", style = ArcType.label, color = ArcColors.Ink)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Tap to open Accessibility settings, then turn on \"ARC Focus Shield\". ARC uses it to see " +
                    "which Instagram screen is open and to draw its card. Nothing is recorded or sent anywhere.",
                style = ArcType.body,
                color = ArcColors.Muted,
            )
            if (Build.VERSION.SDK_INT >= 33) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "Switch greyed out? Android blocks accessibility for sideloaded apps until you open App info, " +
                        "tap the ⋮ menu and choose \"Allow restricted settings\".",
                    style = ArcType.body,
                    color = ArcColors.Muted,
                )
                Spacer(Modifier.height(10.dp))
                OutlineAction("APP INFO", onOpenAppInfo)
            }
        }

        !state.serviceRunning -> BannerLine(
            shape,
            "SERVICE ENABLED // WAITING FOR ANDROID TO START IT",
            "If this persists, toggle ARC off and on in Accessibility settings.",
            onOpenSettings,
        )

        !state.targetInstalled -> BannerLine(shape, "SHIELD ARMED // INSTAGRAM NOT FOUND", "Install Instagram and ARC starts working right away.", null)

        else -> BannerLine(shape, "SHIELD ARMED", "Open Instagram — limited surfaces are covered the moment they appear.", null)
    }
}

@Composable
private fun BannerLine(shape: RoundedCornerShape, title: String, body: String, onClick: (() -> Unit)?) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, ArcColors.Border, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(18.dp),
    ) {
        Text(title, style = ArcType.label, color = ArcColors.Ink)
        Spacer(Modifier.height(6.dp))
        Text(body, style = ArcType.body, color = ArcColors.Muted)
    }
}

@Composable
private fun SurfaceRow(
    spec: SurfaceSpec,
    policy: SurfacePolicy,
    usedMillis: Long,
    onEnabled: (Boolean) -> Unit,
    onMode: (LimitMode) -> Unit,
    onCustomMinutes: (Int) -> Unit,
    extra: @Composable () -> Unit = {},
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, ArcColors.Border, shape)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                DotMatrixText(spec.label, dot = 2.2.dp, gap = 1.1.dp)
                Spacer(Modifier.height(8.dp))
                Text(spec.description, style = ArcType.body, color = ArcColors.Muted)
            }
            Spacer(Modifier.width(12.dp))
            ArcSwitch(checked = policy.mode.isActive, onCheckedChange = onEnabled)
        }
        Spacer(Modifier.height(14.dp))
        LimitChips(selected = policy.mode, customMinutes = policy.customMinutes, onSelect = onMode)
        if (policy.mode == LimitMode.CUSTOM) {
            Spacer(Modifier.height(12.dp))
            ArcSlider(
                value = policy.customMinutes,
                range = SurfacePolicy.MIN_CUSTOM_MINUTES..SurfacePolicy.MAX_CUSTOM_MINUTES,
                step = 5,
                onCommit = onCustomMinutes,
                label = { "DAILY LIMIT // ${formatMinutes(it)}" },
            )
        }
        Spacer(Modifier.height(14.dp))
        UsageLine(policy, usedMillis)
        extra()
    }
}

private fun formatMinutes(m: Int): String = if (m < 60) "${m}M" else "%dH%02dM".format(m / 60, m % 60)

@Composable
private fun UsageLine(policy: SurfacePolicy, usedMillis: Long) {
    val mode = policy.mode
    val usedMin = usedMillis / 60_000L
    val limit = policy.limitMinutes
    Row(verticalAlignment = Alignment.CenterVertically) {
        val text = when {
            mode == LimitMode.HARD_BLOCK -> "ALWAYS BLOCKED"
            limit != null && usedMillis >= limit * 60_000L -> "%02dM / %02dM // LIMIT REACHED".format(usedMin, limit)
            limit != null -> "%02dM / %02dM TODAY".format(usedMin, limit)
            else -> "%02dM TODAY // NOT LIMITED".format(usedMin)
        }
        Text(text, style = ArcType.value, color = ArcColors.Muted, modifier = Modifier.weight(1f))
        if (limit != null) {
            DotProgress(fraction = usedMillis / (limit * 60_000f), count = 16)
        }
    }
}

@Composable
private fun YouTubeBlock(
    mode: YouTubeMode,
    fullApp: SurfacePolicy,
    usedMillis: Long,
    topics: List<String>,
    onMode: (YouTubeMode) -> Unit,
    onLimit: (LimitMode) -> Unit,
    onCustomMinutes: (Int) -> Unit,
    onTopics: (List<String>) -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().border(1.dp, ArcColors.Border, shape).padding(16.dp)) {
        DotMatrixText("YOUTUBE", dot = 2.2.dp, gap = 1.1.dp)
        Spacer(Modifier.height(8.dp))
        Text(
            when (mode) {
                YouTubeMode.OFF -> "Not limited."
                YouTubeMode.STUDY_ONLY ->
                    "Shorts and the Home feed are covered. Search still works, and a video plays only if its " +
                        "title or channel matches one of your study topics."
                YouTubeMode.WHOLE_APP -> "The whole app is covered: right away, or once today's time runs out."
            },
            style = ArcType.body,
            color = ArcColors.Muted,
        )
        Spacer(Modifier.height(14.dp))
        ChoiceChips(
            options = listOf(YouTubeMode.OFF to "OFF", YouTubeMode.STUDY_ONLY to "STUDY ONLY", YouTubeMode.WHOLE_APP to "WHOLE APP"),
            selected = mode,
            onSelect = onMode,
        )
        when (mode) {
            YouTubeMode.WHOLE_APP -> {
                Spacer(Modifier.height(14.dp))
                LimitChips(selected = fullApp.mode, customMinutes = fullApp.customMinutes, onSelect = onLimit)
                if (fullApp.mode == LimitMode.CUSTOM) {
                    Spacer(Modifier.height(12.dp))
                    ArcSlider(
                        value = fullApp.customMinutes,
                        range = SurfacePolicy.MIN_CUSTOM_MINUTES..SurfacePolicy.MAX_CUSTOM_MINUTES,
                        step = 5,
                        onCommit = onCustomMinutes,
                        label = { "DAILY LIMIT // ${formatMinutes(it)}" },
                    )
                }
                Spacer(Modifier.height(14.dp))
                UsageLine(fullApp, usedMillis)
            }
            YouTubeMode.STUDY_ONLY -> {
                Spacer(Modifier.height(16.dp))
                StudyTopicsEditor(topics, onTopics)
            }
            YouTubeMode.OFF -> Unit
        }
    }
}

@Composable
private fun StudyTopicsEditor(topics: List<String>, onSave: (List<String>) -> Unit) {
    var text by remember(topics) { mutableStateOf(topics.joinToString(", ")) }
    val dirty = text != topics.joinToString(", ")
    Text("STUDY TOPICS", style = ArcType.label, color = ArcColors.Ink)
    Spacer(Modifier.height(4.dp))
    Text(
        "Comma-separated words or phrases. A video counts as study if its title or channel contains one.",
        style = ArcType.body,
        color = ArcColors.Muted,
    )
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.fillMaxWidth(),
        textStyle = ArcType.value.copy(color = ArcColors.Ink),
        minLines = 3,
        maxLines = 6,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = ArcColors.Ink,
            unfocusedBorderColor = ArcColors.Border,
            focusedTextColor = ArcColors.Ink,
            unfocusedTextColor = ArcColors.Ink,
            cursorColor = ArcColors.Ink,
            focusedContainerColor = ArcColors.Base,
            unfocusedContainerColor = ArcColors.Base,
        ),
    )
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${topics.size} TOPICS", style = ArcType.value, color = ArcColors.Muted, modifier = Modifier.weight(1f))
        OutlineAction("RESET", { onSave(StudySettings.DEFAULT_TOPICS) })
        if (dirty) {
            Spacer(Modifier.width(8.dp))
            OutlineAction("SAVE", { onSave(text.split(',')) })
        }
    }
}

@Composable
private fun EmergencyBlock(
    pass: EmergencyPass,
    today: Long,
    onEnabled: (Boolean) -> Unit,
    onMinutes: (Int) -> Unit,
    onUses: (Int) -> Unit,
    onStart: () -> Unit,
    onEnd: () -> Unit,
) {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().border(1.dp, ArcColors.Border, shape).padding(16.dp)) {
        ToggleLine(
            title = "EMERGENCY UNLOCK",
            body = "Need Instagram right now? Unlock everything for a set time. Start it from any " +
                "full-screen ARC card (tap twice) or here.",
            checked = pass.enabled,
            onToggle = onEnabled,
        )
        if (pass.enabled) EmergencyControls(pass, today, now, onMinutes, onUses, onStart, onEnd)
    }
}

@Composable
private fun EmergencyControls(
    pass: EmergencyPass,
    today: Long,
    now: Long,
    onMinutes: (Int) -> Unit,
    onUses: (Int) -> Unit,
    onStart: () -> Unit,
    onEnd: () -> Unit,
) {
    Column {
        Spacer(Modifier.height(16.dp))
        ArcSlider(
            value = pass.minutes,
            range = EmergencyPass.MIN_MINUTES..EmergencyPass.MAX_MINUTES,
            step = 1,
            onCommit = onMinutes,
            label = { "LENGTH // ${it}M" },
        )
        Spacer(Modifier.height(12.dp))
        Text("PASSES PER DAY", style = ArcType.label, color = ArcColors.Muted)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EmergencyPass.USES_CHOICES.forEach { n ->
                val selected = n == pass.usesPerDay
                val chip = RoundedCornerShape(50)
                Box(
                    Modifier
                        .weight(1f)
                        .height(34.dp)
                        .clip(chip)
                        .background(if (selected) ArcColors.Ink else ArcColors.Base)
                        .border(1.dp, if (selected) ArcColors.Ink else ArcColors.Border, chip)
                        .clickable { onUses(n) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (n == 0) "NO LIMIT" else "$n",
                        style = ArcType.label,
                        color = if (selected) ArcColors.Base else ArcColors.Muted,
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val left = pass.usesLeft(today)
            if (pass.isActive(now)) {
                val secs = ((pass.activeUntil - now).coerceAtLeast(0L) + 999L) / 1_000L
                SignalDot()
                Spacer(Modifier.width(8.dp))
                Text(
                    "ACTIVE // %02d:%02d LEFT".format(secs / 60, secs % 60),
                    style = ArcType.value,
                    color = ArcColors.Ink,
                    modifier = Modifier.weight(1f),
                )
                OutlineAction("END NOW", onEnd)
            } else {
                Text(
                    when (left) {
                        null -> "UNLIMITED PASSES"
                        0 -> "NO PASSES LEFT TODAY"
                        else -> "$left OF ${pass.usesPerDay} LEFT TODAY"
                    },
                    style = ArcType.value,
                    color = ArcColors.Muted,
                    modifier = Modifier.weight(1f),
                )
                if (left != 0) OutlineAction("START · ${pass.minutes}M", onStart)
            }
        }
    }
}

@Composable
private fun ModuleBlock(
    modules: OverlayModules,
    audioGranted: Boolean,
    onChange: ((OverlayModules) -> OverlayModules) -> Unit,
    onGrantAudio: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().border(1.dp, ArcColors.Border, shape).padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        ModuleRow(
            title = "SESSION TELEMETRY",
            body = "Top-right readout of this Instagram session's active time and posts scrolled.",
            checked = modules.sessionTelemetry,
        ) { on -> onChange { it.copy(sessionTelemetry = on) } }
        Divider()
        ModuleRow(
            title = "SILENCE COVERED MEDIA",
            body = "Mutes media volume while an ARC card covers something, so blocked Reels can't be heard. Back on as soon as the card goes.",
            checked = modules.silenceMedia,
        ) { on -> onChange { it.copy(silenceMedia = on) } }
        Divider()
        ModuleRow(
            title = "HOLD TO PEEK",
            body = "Hold the ring for 5 seconds to lift the card off one post until it scrolls away.",
            checked = modules.holdToPeek,
        ) { on -> onChange { it.copy(holdToPeek = on) } }
        Divider()
        ModuleRow(
            title = "FROSTED BLUR + GRAIN",
            body = when {
                Build.VERSION.SDK_INT >= 34 -> "Glass card tinted by the content it hides, plus film grain."
                Build.VERSION.SDK_INT >= 31 -> "Glass card with live blur on full-screen blocks, plus film grain."
                else -> "Translucent glass with film grain (live blur needs Android 12+)."
            },
            checked = modules.frostedGlass,
        ) { on -> onChange { it.copy(frostedGlass = on) } }
        Divider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("LIVE WAVEFORM", style = ArcType.label, color = ArcColors.Ink)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (audioGranted) {
                        "Visualizer is reading the audio output mix."
                    } else {
                        "Optional. Grant audio capture to trace real playback; ARC reads the output mix and never opens the mic. Without it the line follows play/pause state."
                    },
                    style = ArcType.body,
                    color = ArcColors.Muted,
                )
            }
            Spacer(Modifier.width(12.dp))
            if (audioGranted) {
                Text("ON", style = ArcType.label, color = ArcColors.Ink)
            } else {
                OutlineAction("GRANT", onGrantAudio)
            }
        }
    }
}

@Composable
private fun ModuleRow(title: String, body: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = ArcType.label, color = ArcColors.Ink)
            Spacer(Modifier.height(6.dp))
            Text(body, style = ArcType.body, color = ArcColors.Muted)
        }
        Spacer(Modifier.width(12.dp))
        ArcSwitch(checked = checked, onCheckedChange = onToggle)
    }
}

@Composable
private fun Divider() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(ArcColors.Border))
}

private fun copyReport(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("ARC debug report", text))
    // Android 13+ shows its own "copied" confirmation.
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Report copied", Toast.LENGTH_SHORT).show()
}

@Composable
private fun Footer(onCopyReport: () -> Unit) {
    Column(Modifier.padding(top = 28.dp)) {
        OutlineAction("COPY DEBUG REPORT", onCopyReport)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            DotMatrixText("ARC", dot = 1.6.dp, gap = 0.8.dp, color = ArcColors.Dim)
            Spacer(Modifier.size(10.dp))
            Text("v${BuildConfig.VERSION_NAME} // ON-DEVICE ONLY", style = ArcType.label, color = ArcColors.Dim)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Timers reset at local midnight. Detection is tuned for Instagram 45x; if a surface stops " +
                "being covered after an Instagram update, the ids live in engine/instagram/InstagramIds.kt.",
            style = ArcType.body,
            color = ArcColors.Dim,
        )
    }
}
