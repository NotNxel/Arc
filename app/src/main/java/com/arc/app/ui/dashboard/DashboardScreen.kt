package com.arc.app.ui.dashboard

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import com.arc.app.core.model.AppState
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
        item {
            Spacer(Modifier.height(20.dp))
            StatusBanner(
                state = state,
                onOpenSettings = { context.startActivity(AccessibilityStatus.settingsIntent()) },
                onOpenAppInfo = { context.startActivity(AccessibilityStatus.appDetailsIntent(context)) },
            )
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
            )
            Spacer(Modifier.height(10.dp))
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
        item { Footer() }
    }
}

@Composable
private fun Header(state: AppState) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            DotMatrixText("ARC", dot = 6.dp, gap = 2.5.dp)
            Spacer(Modifier.height(10.dp))
            Text("FOCUS SHIELD // INSTAGRAM", style = ArcType.label, color = ArcColors.Muted)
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
        LimitChips(selected = policy.mode, onSelect = onMode)
        Spacer(Modifier.height(14.dp))
        UsageLine(policy.mode, usedMillis)
    }
}

@Composable
private fun UsageLine(mode: LimitMode, usedMillis: Long) {
    val usedMin = usedMillis / 60_000L
    val limit = mode.dailyMinutes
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

@Composable
private fun Footer() {
    Column(Modifier.padding(top = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DotMatrixText("ARC", dot = 1.6.dp, gap = 0.8.dp, color = ArcColors.Dim)
            Spacer(Modifier.size(10.dp))
            Text("v0.1 // ON-DEVICE ONLY", style = ArcType.label, color = ArcColors.Dim)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Timers reset at local midnight. Detection is tuned for Instagram 45x; if a surface stops " +
                "being covered after an Instagram update, see engine/instagram/InstagramIds.kt.",
            style = ArcType.body,
            color = ArcColors.Dim,
        )
    }
}
