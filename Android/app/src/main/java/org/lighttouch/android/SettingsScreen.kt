package org.lighttouch.android

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SettingsScreen(host: GuestHost, onBack: () -> Unit) {
    var networkOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (networkOpen) { NetworkSettingsScreen(host) { networkOpen = false }; return }
    var locationOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (locationOpen) { LocationScreen(host) { locationOpen = false }; return }
    var carrierOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (carrierOpen) { CarrierScreen(host) { carrierOpen = false }; return }
    var scalingOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (scalingOpen) { ScreenScalingScreen(host) { scalingOpen = false }; return }
    BackHandler(onBack = onBack)
    val s = host.settings
    val context = LocalContext.current
    var headphonesInfo by remember { mutableStateOf(false) }
    if (headphonesInfo) AlertDialog(onDismissRequest = { headphonesInfo = false }, icon = { Icon(LtIcons.Headphones, null) },
        title = { Text("耳机或扬声器", style = MaterialTheme.typography.titleMedium) },
        text = { Text("使用耳机时，iOS 以立体声原样播放游戏和音乐。\n\n" +
            "使用扬声器时，iOS 会针对设备的小型内置扬声器重塑声音：单声道、削减低频，并用限幅器加以保护。" +
            "该处理在模拟的 CPU 上运行，因此游戏会稍慢，声音也更接近老式 iPod 的扬声器，而非你手机的扬声器。\n\n" +
            "使用耳机还会关闭扬声器的保护限幅器。有些游戏依赖它来控制过大的音量，没有它可能会出现失真；" +
            "如果游戏出现爆音或削波，请关闭此设置并重新启动设备。") },
        confirmButton = { TextButton(onClick = { headphonesInfo = false }) { Text("好") } })
    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Text("设置", style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("settings")) {
                SettingsGroup("显示") {
                    ChoiceRow(LtIcons.Palette, "主题", ThemeMode.entries, s.theme, { it.label }) { s.theme = it }
                    ActionRow(LtIcons.Layers, "屏幕缩放", s.scaling.label + if (s.scaling == ScreenScaling.PIXEL_PERFECT && s.integerScale > 0) ", ${s.integerScale}×" else "",
                        tag = "open_scaling") { scalingOpen = true }
                }
                SettingsGroup("控制") {
                    SwitchRow(LtIcons.Tilt, "倾斜控制", "用手机的运动传感器驱动设备的加速感应器", s.tilt, "tilt_toggle") { s.tilt = it; host.applySettings() }
                    SwitchRow(LtIcons.VolumeUp, "手机音量键控制设备", "关闭时，音量键仍按平常调节手机音量；设备自身的音量键显示在屏幕上", s.volumeKeys) { s.volumeKeys = it }
                    SwitchRow(LtIcons.TouchApp, "触感反馈", "按下主屏幕、睡眠/唤醒或音量键时轻振一下", s.haptics) { s.haptics = it }
                    SwitchRow(LtIcons.Vibrate, "振动", "iPhone 振动时让这台手机也振动", s.vibration, "vibration_toggle") { s.vibration = it; host.applySettings() }
                    SwitchRow(LtIcons.Camera, "截图按钮", "在设备下方的控制条中加入截图按钮。全屏的菜单里始终有它",
                        s.screenshotButton, "screenshot_toggle") { s.screenshotButton = it }
                    SwitchRow(LtIcons.Save, "快照按钮", "在控制条中加入快照按钮：可保存正在运行的设备，之后载入快照即可从那一刻继续",
                        s.statesButton, "states_toggle") { s.statesButton = it }
                }
                SettingsGroup("音频") {
                    SwitchRow(LtIcons.Headphones, "已插入耳机", "像插着耳机一样输出立体声；关闭则通过设备扬声器播放。下次启动设备时生效",
                        s.headphones, "headphones_toggle", info = { headphonesInfo = true }) { s.headphones = it }
                    SwitchRow(LtIcons.Mic, "麦克风", "iOS 应用可以从这台手机的麦克风录音，只在应用录音时开启。支持 iPhone 3GS、iPhone 4、iPod touch 4G 和 iPad",
                        s.microphone, "microphone_toggle") { if (it) host.enableMicrophone() else { s.microphone = false; host.applySettings() } }
                }
                // Carrier is always shown, so Settings keeps its shape; greyed out with the reason when the device
                // has no modem Chestnut drives.
                SettingsGroup("连接") {
                    ActionRow(LtIcons.Network, "网络", s.network.summary, tag = "open_network") { networkOpen = true }
                    ActionRow(LtIcons.Place, "位置", locationSummary(s), tag = "open_location") { locationOpen = true }
                    val device = host.selected
                    if (device?.cellular == true) {
                        ActionRow(LtIcons.Signal, "运营商", host.carrier.settings?.summary ?: "${device.name} 的通话、短信与网络",
                            tag = "open_carrier") { carrierOpen = true }
                    } else {
                        val reason = when {
                            device == null -> "选择一个 iPhone 以更改其运营商、通话和短信。"
                            else -> "${device.model} 没有手机基带。运营商设置适用于初代 iPhone、iPhone 3GS、iPhone 4 和 iPhone 5。"
                        }
                        ActionRow(LtIcons.Signal, "运营商", reason, enabled = false, tag = "open_carrier") {}
                    }
                }
                // Pausing, and how the emulator trades speed for fewer stalls.
                SettingsGroup("运行") {
                    SwitchRow(LtIcons.Play, "返回时自动继续", "Chestnut 在后台时 iOS 会暂停，正在安装应用的除外。开启后，你回来时它会自动继续；关闭后，则需要点击「继续」", s.autoResume) { s.autoResume = it }
                    SwitchRow(LtIcons.Speed, "打开应用时减少卡顿", "打开 iOS 应用时保留已翻译的代码而不清空，应用启动更顺畅。游戏可能慢约 5%。下次启动设备时生效",
                        s.fewerAppPauses, "fewer_app_pauses") { s.fewerAppPauses = it }
                }
                SettingsGroup("性能浮层") {
                    ChoiceRow(LtIcons.Speed, "详细程度", OverlayLevel.entries, s.overlay, { it.label }, tag = "overlay_level") { s.overlay = it }
                    if (s.overlay != OverlayLevel.OFF) {
                        OverlayPreview(host)
                        ChoiceRow(null, "图表", OverlayGraph.entries, s.overlayGraph, { it.label }) { s.overlayGraph = it }
                        ChoiceRow(null, "位置", OverlayCorner.entries, s.overlayCorner, { it.glyph }, s.overlayCorner.label) { s.overlayCorner = it }
                        Column(Modifier.padding(start = 54.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                            Text("背景", style = MaterialTheme.typography.bodyLarge)
                            Slider(s.overlayOpacity, { s.overlayOpacity = it }, valueRange = 0f..0.9f)
                        }
                        SwitchRow(null, "在设备视图中显示", "同时显示在绘制的设备上，而不只是全屏中", s.overlayInDeviceView) { s.overlayInDeviceView = it }
                    }
                }
                SettingsGroup("诊断") {
                    SwitchRow(LtIcons.Timeline, "检查按钮", "加入一个暂停 iOS 并打开帧检查器的按钮，用来分析刚刚出现的卡顿", s.hitchButton, "hitch_toggle") { s.hitchButton = it }
                    SwitchRow(LtIcons.Chip, "详细帧耗时", "记录每帧的客户机 CPU、GL 与锁等待时间，让浮层和检查器能解释慢帧。开启时会损失约 6% 的速度。", s.detailedTiming, "detailed_timing") { s.detailedTiming = it; host.applySettings() }
                    if (!s.detailedTiming) ActionRow(LtIcons.Save, if (host.profileRecording) "停止录制性能分析" else "录制性能分析",
                        if (host.profileRecording) host.profileNotice.ifEmpty { "正在录制…" } else "捕获当前屏幕上应用的引擎计时数据，供 tools/perf/profile.py 使用",
                        enabled = !host.profileBusy && (host.running || host.profileRecording), tag = "profile_capture") { host.toggleProfile() }
                    ActionRow(LtIcons.File, "导出日志", "把 Chestnut 的日志保存为 zip，便于附在问题报告中。不包含你的文件和个人信息。",
                        enabled = !host.logsBusy, tag = "export_logs") { host.exportLogs() }
                }
                SettingsGroup("设备") {
                    if (host.selected != null && !host.active) ActionRow(LtIcons.History, "恢复保留的状态",
                        "在非正常关机后，用 ${host.selected?.name} 保留的数据启动它，并保留诊断信息", enabled = !host.busy, tag = "recover_guest") { host.recover(); onBack() }
                    ActionRow(LtIcons.Puzzle, "更新客户机工具", host.selected?.let { "为 ${it.name} 安装较新的 .itpack；下次启动时生效" } ?: "请先选择设备",
                        enabled = host.selected != null && !host.active && !host.busy) { host.pickGuestTools() }
                    ActionRow(LtIcons.Download, "从 IPSW 准备设备", "选择设备与 iOS 版本；Chestnut 会下载 Apple 固件并在此完成准备",
                        enabled = !host.active && !host.busy) { host.openPreparation() }
                }
                SettingsGroup("关于") {
                    ActionRow(LtIcons.Info, "Chestnut ${BuildConfig.VERSION_NAME}", "Android 上的经典 iOS") {}
                    ActionRow(LtIcons.Code, "源代码", "github.com/blake-lucas/Chestnut") {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/blake-lucas/Chestnut")))
                    }
                    ActionRow(LtIcons.File, "开源许可", null, tag = "open_licenses") { host.openLicenses() }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(vertical = 6.dp), content = content)
}

@Composable
private fun RowIcon(icon: ImageVector?, alpha: Float = 1f) {
    if (icon != null) { Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)); Spacer(Modifier.width(16.dp)) }
    else Spacer(Modifier.width(38.dp))
}

@Composable
internal fun SwitchRow(icon: ImageVector?, title: String, subtitle: String?, checked: Boolean, tag: String? = null,
                      info: (() -> Unit)? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled) { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RowIcon(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (info != null) IconButton(onClick = info) { Icon(LtIcons.Info, "关于此设置", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        else Spacer(Modifier.width(12.dp))
        Switch(checked, onChange, modifier = if (tag != null) Modifier.testTag(tag) else Modifier, enabled = enabled)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChoiceRow(icon: ImageVector?, title: String, options: List<T>, selected: T, label: (T) -> String,
                          subtitle: String? = null, tag: String? = null, onSelect: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowIcon(icon)
            Column {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        Spacer(Modifier.height(8.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 38.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
            options.forEachIndexed { i, option ->
                SegmentedButton(selected = option == selected, onClick = { onSelect(option) }, shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    icon = {}, label = { Text(label(option), maxLines = 1, style = MaterialTheme.typography.labelMedium) })
            }
        }
    }
}

@Composable
internal fun ActionRow(icon: ImageVector?, title: String, subtitle: String?, enabled: Boolean = true, tag: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).then(if (tag != null) Modifier.testTag(tag) else Modifier)
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        val alpha = if (enabled) 1f else 0.4f
        RowIcon(icon, alpha)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)) }
        }
        Icon(Icons.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha * 0.6f))
    }
}

/** The overlay as it will look, over a stand-in screen, with live numbers when iOS is running. */
@Composable
private fun OverlayPreview(host: GuestHost) {
    val s = host.settings
    val sample = if (host.running && host.perf.fps > 0) host.perf else remember {
        PerfSnapshot(fps = 59f, frameMs = 16.9f, lowFps = 48f, maxFrameMs = 24.1f, presentMs = 0.4f, latencyMs = 3.2f, vcpuPercent = 86f,
            vcpuCore = 7, vcpuMHz = 2840, workerPercent = 131f, pssMiB = 412f, glMsPerFrame = 3.1f, bqlMsPerFrame = 0.3f, runPercent = 82f,
            storage = StorageRates(12.4e6, 1580.0, 9.8e6, 1210.0, 38.0, 6.0, 41.0),
            intervals = FloatArray(160) { i -> 16.7f + (if (i % 37 == 0) 18f else 0f) + (i % 5) * 0.4f }, detailedAvailable = s.detailedTiming)
    }
    Box(Modifier.padding(start = 54.dp, end = 16.dp, top = 4.dp, bottom = 8.dp).fillMaxWidth().height(when (s.overlay) { OverlayLevel.FULL -> 238.dp; OverlayLevel.COMPACT -> 72.dp; else -> 48.dp })
        .clip(RoundedCornerShape(14.dp)).background(Color(0xFF1B3A4B)).testTag("overlay_preview")) {
        PerformanceOverlay(sample, s.overlay, s.overlayGraph, s.overlayOpacity, s.detailedTiming,
            Modifier.align(Alignment.of(s.overlayCorner)).padding(8.dp))
    }
}
