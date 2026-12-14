package org.lighttouch.android

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal enum class PrepareStep { DEVICE, VERSION, FILES }

/**
 * What a chosen IPSW that isn't the version's own is (firmwarekit identify; ipsw_check.rs words it for both apps), while
 * its copy at [path] waits for the user: [bypass] offers "Use anyway", [switchTo] the catalog version it is.
 */
internal data class IpswCheck(val verdict: String, val bypass: Boolean, val message: String, val switchTo: String,
                              val switchLabel: String, val path: String, val sha1: String, val firmwareId: String)

/** The prepare-from-IPSW flow's choices; the activity owns it so pickers, the download and the firmware worker can update it. */
internal class PrepareState {
    var catalog by mutableStateOf<List<CatalogFirmware>>(emptyList())
    /** Firmware ids this phone prepares itself: the whole catalog when the APK ships firmwarekit. */
    var step by mutableStateOf(PrepareStep.DEVICE)
    var productType by mutableStateOf("")
    var firmwareId by mutableStateOf("")
    /** A stock IPSW on this phone whose SHA-1 matched [ipswFor]'s catalog entry. */
    var ipswPath by mutableStateOf("")
    var ipswFor by mutableStateOf("")
    /** [ipswPath] isn't the version's own IPSW; the user chose "Use anyway". */
    var ipswUnchecked by mutableStateOf(false)
    /** A chosen file waiting for the user's answer (Use anyway, switch version, Cancel). */
    var ipswCheck by mutableStateOf<IpswCheck?>(null)
    /** Copying and checking an IPSW the user chose; empty when idle. */
    var ipswChecking by mutableStateOf("")
    var ipswError by mutableStateOf("")
    /** A boot ROM whose bytes matched [romFor]'s, and where it came from. */
    var romPath by mutableStateOf("")
    var romFor by mutableStateOf<Bootrom?>(null)
    var romLabel by mutableStateOf("")
    var romChecking by mutableStateOf(false)
    var romError by mutableStateOf("")
    /** Prepare device was tapped with files missing: they download, then preparation starts without another tap. */
    var autoPrepare by mutableStateOf(false)
    var preparation by mutableStateOf<Bundle?>(null)
    var importError by mutableStateOf("")
    /** Adding the prepared output as a device: the phase shown, and how far it is (negative while unknown). */
    var importPhase by mutableStateOf("")
    var importProgress by mutableFloatStateOf(-1f)
    var showBetas by mutableStateOf(false)
    /** afc2 and Cydia with Substrate: firmwarekit's `create --jailbreak`, downloaded while it prepares. */
    var jailbreak by mutableStateOf(false)
    val firmware get() = catalog.firstOrNull { it.id == firmwareId }
    val ipswReady get() = ipswPath.isNotEmpty() && ipswFor == firmwareId
    /** The boot ROM [firmware]'s device starts from; null when it starts from its prepared files. */
    val bootrom get() = firmware?.let { Bootrom.forBoard(it.board) }
    val romReady get() = firmware != null && (bootrom == null || (romPath.isNotEmpty() && romFor == bootrom))
    /** This phone builds [firmware] from its IPSW; the others are added as a copy prepared elsewhere. */
}

/** Order devices appear in: iPods, iPhones, then the iPad, each oldest first. */
private val deviceOrder = listOf("iPod1,1", "iPod2,1", "iPod3,1", "iPod4,1", "iPhone1,1", "iPhone1,2", "iPhone2,1", "iPhone3,1", "iPhone5,2", "iPad1,1")

/** Version strings compared numerically: 3.1.10 after 3.1.3. */
private val versionOrder = Comparator<CatalogFirmware> { a, b ->
    val x = a.version.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.version.split('.').map { it.toIntOrNull() ?: 0 }
    (0 until maxOf(x.size, y.size)).map { (x.getOrElse(it) { 0 }).compareTo(y.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: a.build.compareTo(b.build)
}

/**
 * What preparing a firmware costs on a recent phone (Poco F3). The iPod touch 2G only writes files (iOS 4 adds a
 * 12 s keybag boot); later systems also boot iOS twice (the data-protection keybag, then iOS's first-start setup):
 * iPod touch 4G 6.1.6 took 195 s. The iPhone 5 (iOS 10) took 1221 s on the Poco and peaks at 8.0 GB plus its 2.0 GB IPSW.
 */
private data class PreparationCost(val time: String, val space: String, val note: String = "")
private fun preparationCost(firmware: CatalogFirmware?) = when (firmware?.board) {
    "n72ap" -> PreparationCost("大约一分钟", "1.5 GB")
    "n42ap" -> PreparationCost("20 到 40 分钟", "10 GB",
        "请保持手机连接电源。")
    else -> PreparationCost("几分钟", "5 GB")
}

/**
 * Builds a device on this phone from a stock IPSW: pick the device, then the iOS version, then get
 * the IPSW (downloaded, or one already on the phone) and the boot file, and prepare it.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun PrepareScreen(state: PrepareState, busy: Boolean, preparing: Boolean, onChooseIpsw: () -> Unit,
                           onChooseRom: () -> Unit, onPrepare: () -> Unit,
                           onUseIpswAnyway: () -> Unit = {}, onSwitchIpsw: () -> Unit = {}, onCancelIpswCheck: () -> Unit = {},
                           onCancel: () -> Unit, onRetryImport: () -> Unit, onClose: () -> Unit,
                           onSaveLogs: () -> Unit = {}, savingLogs: Boolean = false, onImport: () -> Unit = {}) {
    val run = state.preparation?.getString("state")
    val showProgress = preparing || run in listOf("complete", "failed", "cancelled")
    val back = {
        when {
            preparing -> {}
            showProgress -> onClose()
            state.step == PrepareStep.FILES -> state.step = PrepareStep.VERSION
            state.step == PrepareStep.VERSION -> state.step = PrepareStep.DEVICE
            // Backed all the way out: the next Prepare from an IPSW starts at the device list, not this choice.
            else -> { state.firmwareId = ""; onClose() }
        }
    }
    BackHandler { back() }
    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("prepare"), color = MaterialTheme.colorScheme.background) {
        // The setup wizard's backdrop, so moving between the two reads as one flow.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), Color.Transparent))))
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!preparing) IconButton(onClick = back, modifier = Modifier.testTag("prepare_back")) {
                    if (showProgress || state.step == PrepareStep.DEVICE) Icon(Icons.Filled.Close, "关闭") else Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                } else Spacer(Modifier.size(48.dp))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                when {
                    showProgress -> Progress(state, preparing, busy, onPrepare, onCancel, onRetryImport, onClose, onSaveLogs, savingLogs)
                    state.step == PrepareStep.DEVICE -> DeviceStep(state, onImport)
                    state.step == PrepareStep.VERSION -> VersionStep(state)
                    else -> FilesStep(state, busy, onChooseIpsw, onChooseRom, onPrepare, onUseIpswAnyway, onSwitchIpsw, onCancelIpswCheck)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Heading(title: String, detail: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium)
    Spacer(Modifier.height(8.dp))
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, Modifier.padding(top = 16.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ChoiceRow(icon: ImageVector?, title: String, detail: String, enabled: Boolean, tag: String, badge: Support? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.45f).padding(16.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (badge != null) SupportBadge(badge)
    }
}

@Composable
private fun SupportBadge(support: Support) {
    val color = when (support) {
        Support.TESTED -> MaterialTheme.colorScheme.primary
        Support.EXPERIMENTAL -> LtColors.Warning
        Support.UNTESTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(support.label, Modifier.padding(start = 12.dp).clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.14f))
        .padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, color = color)
}

@Composable
private fun DeviceStep(state: PrepareState, onImport: () -> Unit) {
    Heading("选择设备", "选择要模拟的设备，下一步选择它的 iOS 版本。")
    // The device list's ⋮ has this too; here for whoever came to add a device they already have elsewhere.
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("要从其他手机或电脑迁移设备？", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onImport, modifier = Modifier.testTag("prepare_import_device")) { Text("导入") }
    }
    val devices = state.catalog.groupBy { it.productType }.entries.sortedBy { deviceOrder.indexOf(it.key).let { i -> if (i < 0) 99 else i } }
    // One list; each device's badge says how far it has been tried (the iPhone OS 1 boards and the iPhone 5 say Experimental).
    for ((product, firmwares) in devices) {
        val versions = firmwares.filter { it.support.tested }.sortedWith(versionOrder).joinToString(", ") { "iOS ${it.label}" }
        val more = firmwares.count { !it.support.tested && it.prerelease.isEmpty() }
        DeviceRow(state, product, if (versions.isEmpty()) range(firmwares) else "已测试：$versions" + if (more > 0) " · 还有 $more 个可尝试" else "",
            firmwares.minOf { it.support })
    }
    if (state.catalog.isEmpty()) Text("正在载入固件列表…", style = MaterialTheme.typography.bodyMedium)
}

/** "iOS 1.0 to 3.1.3", or "iOS 10.3.4" for a device with one release. */
private fun range(firmwares: List<CatalogFirmware>): String {
    val sorted = firmwares.filter { it.prerelease.isEmpty() }.sortedWith(versionOrder).ifEmpty { firmwares.sortedWith(versionOrder) }
    return if (sorted.size == 1) "iOS ${sorted.first().label}" else "iOS ${sorted.first().version} 至 ${sorted.last().version}"
}

@Composable
private fun DeviceRow(state: PrepareState, product: String, detail: String, support: Support) {
    ChoiceRow(if (product.startsWith("iPad")) LtIcons.Tablet else LtIcons.Phone, shortProductName(product), detail, true, "prepare_device_$product", support) {
        state.productType = product
        if (state.firmware?.productType != product) state.firmwareId = ""
        state.step = PrepareStep.VERSION
    }
}

@Composable
private fun VersionStep(state: PrepareState) {
    val name = shortProductName(state.productType)
    Heading("为 $name 选择 iOS", "「已测试」的版本经过 Chestnut 验证；其余版本可以自行尝试。")
    val firmwares = state.catalog.filter { it.productType == state.productType }.sortedWith(versionOrder.reversed())
    val betas = firmwares.count { it.prerelease.isNotEmpty() }
    val shown = firmwares.filter { it.prerelease.isEmpty() || state.showBetas }
    for (support in Support.entries) {
        val group = shown.filter { it.support == support }
        if (group.isEmpty()) continue
        SectionLabel(support.label)
        Text(group.first().supportDetail, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (firmware in group.sortedBy { it.id != recommendedFirmware }) {
            val detail = (if (firmware.id == recommendedFirmware) "推荐 · " else "") + released(firmware)
            ChoiceRow(null, "iOS ${firmware.label}", detail, true, "prepare_version_${firmware.id}") {
                state.firmwareId = firmware.id; state.step = PrepareStep.FILES
            }
        }
    }
    if (betas > 0) TextButton(onClick = { state.showBetas = !state.showBetas }, modifier = Modifier.padding(top = 8.dp).testTag("prepare_show_betas")) {
        Text(if (state.showBetas) "隐藏测试版" else "显示 $betas 个测试版")
    }
}

private fun released(firmware: CatalogFirmware): String {
    val date = firmware.released.split('-').takeIf { it.size >= 2 }?.let { (year, month) ->
        val months = listOf("1 月", "2 月", "3 月", "4 月", "5 月", "6 月", "7 月", "8 月", "9 月", "10 月", "11 月", "12 月")
        months.getOrNull((month.toIntOrNull() ?: 0) - 1)?.let { "$year 年 $it" }
    }
    return listOfNotNull(date?.let { "发布于 $it" }, "版本号 ${firmware.build}").joinToString(" · ")
}

@Composable
private fun ColumnScope.FilesStep(state: PrepareState, busy: Boolean, onChooseIpsw: () -> Unit, onChooseRom: () -> Unit,
                                  onPrepare: () -> Unit, onUseIpswAnyway: () -> Unit, onSwitchIpsw: () -> Unit,
                                  onCancelIpswCheck: () -> Unit) {
    val firmware = state.firmware ?: return
    val name = shortProductName(firmware.productType)
    Heading("$name，iOS ${firmware.label}", "下载所需内容，并在这台手机上完成准备。")
    // IPSW: Apple's servers when ipsw.me lists the build, else the Internet Archive.
    val downloading = IpswDownload.running && IpswDownload.firmwareId == firmware.id
    val ipswError = state.ipswError.ifEmpty { IpswDownload.status.takeIf { IpswDownload.firmwareId == firmware.id && !downloading } ?: "" }
    // A chosen file that isn't this version's own, waiting for an answer (another version's check doesn't show here).
    val pending = state.ipswCheck?.takeIf { it.firmwareId == firmware.id }
    Card(icon = LtIcons.Layers, title = "iOS 固件", done = state.ipswReady,
        detail = if (state.ipswReady && state.ipswUnchecked) "不是该版本的 Apple 原版文件，可能无法使用"
            else if (state.ipswReady) "${java.io.File(state.ipswPath).name} · 已验证"
            else "${firmware.bytes / 1_000_000} MB · " + if (downloading) "正在下载" else "将为你下载",
        onChoose = onChooseIpsw, chooseEnabled = !busy && !state.autoPrepare && !downloading && state.ipswChecking.isEmpty(),
        chooseTag = "prepare_choose_ipsw") {
        when {
            pending != null -> {
                val warning = if (androidx.compose.foundation.isSystemInDarkTheme()) LtColors.Warning else Color(0xFF8A5300)
                Text(pending.message, Modifier.padding(top = 8.dp).testTag("prepare_ipsw_check"), style = MaterialTheme.typography.bodySmall, color = warning)
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (pending.switchTo.isNotEmpty()) FilledTonalButton(onClick = onSwitchIpsw, enabled = !busy, modifier = Modifier.testTag("prepare_ipsw_switch")) { Text(pending.switchLabel) }
                    else FilledTonalButton(onClick = onUseIpswAnyway, enabled = !busy, modifier = Modifier.testTag("prepare_ipsw_use_anyway")) { Text("仍然使用") }
                    TextButton(onClick = onCancelIpswCheck, enabled = !busy, modifier = Modifier.testTag("prepare_ipsw_cancel")) { Text("取消") }
                }
            }
            state.ipswReady -> {}
            downloading -> {
                Spacer(Modifier.height(8.dp))
                Text(IpswDownload.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                if (IpswDownload.progress >= 0f) LinearProgressIndicator(progress = { IpswDownload.progress }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = { IpswDownload.cancel() }, modifier = Modifier.testTag("prepare_cancel_download")) { Text("取消下载") }
            }
            state.ipswChecking.isNotEmpty() -> {
                Spacer(Modifier.height(8.dp))
                Text(state.ipswChecking, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp)); LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            ipswError.isNotEmpty() -> Text(ipswError, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    // The chip's boot ROM (from rom.sources, matched byte for byte; the same for every iOS version), on the devices
    // that start from one; the others start from what preparation makes and show no card.
    val rom = state.bootrom
    if (rom != null) Card(icon = LtIcons.Chip, title = "启动引导文件", done = state.romReady,
        detail = if (state.romReady) state.romLabel else "64 KB · 将为你下载",
        onChoose = onChooseRom, chooseEnabled = !busy && !state.autoPrepare && !state.romChecking, chooseTag = "prepare_choose_rom") {
        when {
            state.romReady -> {}
            state.romChecking -> LinearProgressIndicator(Modifier.padding(top = 8.dp).fillMaxWidth())
            state.romError.isNotEmpty() -> Text(state.romError, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    Spacer(Modifier.height(12.dp))
    // afc2 and Cydia with Substrate, from Legacy iOS Kit's bootstrap (firmwarekit downloads it while it prepares). Off
    // and locked, saying why, where the firmware can't be jailbroken.
    val jailbreakUnavailable = firmware.jailbreakUnavailable
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
        SwitchRow(LtIcons.Bag, "越狱", jailbreakUnavailable ?: "加入 Cydia 和 afc2",
            state.jailbreak && jailbreakUnavailable == null, tag = "prepare_jailbreak",
            enabled = jailbreakUnavailable == null) { if (!busy) state.jailbreak = it }
    }
    val cost = preparationCost(firmware)
    Text("需要 ${cost.time}，并需要约 ${cost.space} 可用空间。" + cost.note.ifEmpty { "准备期间你可以离开 Chestnut。" },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(20.dp))
    val fetching = state.autoPrepare || IpswDownload.running || state.romChecking
    Button(onClick = onPrepare, enabled = !busy && !fetching && state.ipswChecking.isEmpty() && pending == null,
        modifier = Modifier.align(Alignment.CenterHorizontally).height(52.dp).testTag("start_preparation"), contentPadding = PaddingValues(horizontal = 32.dp)) {
        Text(if (state.autoPrepare) "正在下载，然后准备…" else "准备设备", style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * A file preparation needs: its icon, name and state on one row, a check once it's there, and a folder button for a
 * copy of the user's own. [content] (progress, an error) goes below the row only when it draws something.
 */
@Composable
private fun Card(icon: ImageVector, title: String, done: Boolean, detail: String, onChoose: () -> Unit, chooseEnabled: Boolean,
                 chooseTag: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (done) Icon(Icons.Filled.CheckCircle, "已就绪", Modifier.padding(start = 8.dp), tint = MaterialTheme.colorScheme.primary)
            IconButton(onClick = onChoose, enabled = chooseEnabled, modifier = Modifier.testTag(chooseTag)) {
                Icon(LtIcons.Folder, if (done) "使用其他文件" else "使用我自己的文件",
                    tint = if (chooseEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
            }
        }
        Column(Modifier.padding(end = 8.dp).animateContentSize()) { content() }
    }
}

@Composable
private fun Progress(state: PrepareState, preparing: Boolean, busy: Boolean, onPrepare: () -> Unit, onCancel: () -> Unit, onRetryImport: () -> Unit, onClose: () -> Unit,
                     onSaveLogs: () -> Unit, savingLogs: Boolean) {
    val run = state.preparation
    val phase = run?.getString("state") ?: "starting"
    val firmware = state.firmware
    val title = firmware?.let { "${shortProductName(it.productType)}，iOS ${it.label}" } ?: "你的设备"
    Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            preparing -> {
                Text("正在准备 $title", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                // firmwarekit's detail is "What the step is doing — 45 s": the step centred, its time on a line of its own.
                val (stage, elapsed) = (run?.getString("stage") ?: "").split(" — ", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                Text(if (phase == "cancelling") "正在取消…" else stage.ifEmpty { "正在开始" }, Modifier.testTag("preparation_status"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                if (elapsed.isNotEmpty() && phase != "cancelling")
                    Text(elapsed, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(24.dp))
                val done = run?.getLong("done") ?: 0L; val total = run?.getLong("total") ?: 0L
                if (total > 0 && done > 0) LinearProgressIndicator(progress = { (done.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Text("这需要 ${preparationCost(firmware).time}。你可以离开 Chestnut，准备会在后台继续。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                OutlinedButton(onClick = onCancel, enabled = phase != "cancelling", modifier = Modifier.testTag("cancel_preparation")) { Text("取消") }
            }
            phase == "complete" && state.importError.isNotEmpty() -> {
                Text("$title 已准备完成", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text("无法将其添加为设备：${state.importError}", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                Button(onClick = onRetryImport, enabled = !busy) { Text("再次尝试添加") }
                TextButton(onClick = onSaveLogs, enabled = !savingLogs, modifier = Modifier.padding(top = 8.dp).testTag("save_logs")) { Text("保存日志") }
            }
            phase == "complete" -> {
                Text("正在添加 $title", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                val fraction = state.importProgress
                Text(state.importPhase.ifEmpty { "正在配置 iOS 系统…" } + if (fraction >= 0) " ${(fraction * 100).toInt()}%" else "",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(24.dp))
                if (fraction >= 0) LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            else -> {
                Text(if (phase == "cancelled") "准备已取消" else "准备失败", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                run?.getString("error")?.takeIf { it.isNotEmpty() && phase != "cancelled" }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { state.preparation = null }) { Text("返回") }
                    Button(onClick = onPrepare, enabled = !busy && state.ipswReady && state.romReady) { Text("重试") }
                }
                // For a bug report: the preparation's log, its one-shot boots and the phone they ran on.
                if (phase != "cancelled") TextButton(onClick = onSaveLogs, enabled = !savingLogs, modifier = Modifier.padding(top = 8.dp).testTag("save_logs")) { Text("保存日志") }
            }
        }
    }
}
