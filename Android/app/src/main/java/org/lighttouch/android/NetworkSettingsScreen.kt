package org.lighttouch.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun NetworkSettingsScreen(host: GuestHost, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val settings = host.settings
    val config = settings.network
    var showDate by rememberSaveable { mutableStateOf(false) }
    var showHttps by rememberSaveable { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val update: (NetworkConfiguration) -> Unit = { next ->
        try { settings.network = next; host.applySettings(); saveError = null }
        catch (_: Exception) { saveError = "无法保存网络设置。请检查可用存储空间后重试。" }
    }
    if (showDate) {
        val today = LocalDate.now()
        val picker = rememberDatePickerState(initialSelectedDateMillis = config.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = 1996..today.year,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate() <= today
            })
        DatePickerDialog(onDismissRequest = { showDate = false },
            confirmButton = { TextButton(enabled = picker.selectedDateMillis != null, onClick = {
                picker.selectedDateMillis?.let { selected ->
                    update(config.copy(archiveDate = Instant.ofEpochMilli(selected).atZone(ZoneOffset.UTC).toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE)))
                }; showDate = false
            }, modifier = Modifier.testTag("network_date_confirm")) { Text("使用此日期") } },
            dismissButton = { TextButton(onClick = { showDate = false }) { Text("取消") } }) {
            DatePicker(state = picker, title = { Text("存档日期", Modifier.padding(start = 24.dp, top = 16.dp)) })
        }
    }
    if (showHttps) AlertDialog(onDismissRequest = { showHttps = false },
        title = { Text("HTTPS 兼容") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("旧版 iOS 如今无法连接许多 HTTPS 网站。Chestnut 会为模拟设备提供自己的代理证书，然后用现代 TLS 和你 Android 手机上受信任的证书去连接网站。")
            Text("该证书只在模拟设备内受信任。Android 的证书设置保持不变。固定证书的应用仍可能拒绝连接。")
            Text("客户机工具就绪后就会配置，在启动时或你开启网络时进行。如果配置失败，请更新客户机工具并重新启动设备。")
        } }, confirmButton = { TextButton(onClick = { showHttps = false }) { Text("知道了") } })
    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("network_back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回设置") }
                Text("网络", style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("network_settings")) {
                SettingsGroup("连接") {
                    SwitchRow(LtIcons.Network, "启用网络", "让模拟设备通过这台手机的网络连接上网", config.enabled, "network_enabled") { update(config.copy(enabled = it)) }
                }
                Text("更改会立即生效，即使设备正在运行：重新载入页面即可使用。每次会话中第一次开启网络时，设备需要几秒钟完成配置。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp).testTag("network_live_note"))
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp)) }
                SettingsGroup("浏览方式") {
                    RouteRow(NetworkRoute.DIRECT, "按网站当前的样貌连接", config.route) { update(config.copy(route = it)) }
                    RouteRow(NetworkRoute.ARCHIVE, "访问互联网档案馆保存的页面", config.route) { update(config.copy(route = it)) }
                    if (config.route == NetworkRoute.ARCHIVE) {
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        ActionRow(LtIcons.History, "存档日期", config.date.format(DateTimeFormatter.ofPattern("d MMMM yyyy")), tag = "network_archive_date") { showDate = true }
                        Text("使用最接近的可用存档快照。部分页面、图片和在线服务未被存档。表单和登录需要使用「直连」方式。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 54.dp, end = 16.dp, bottom = 16.dp))
                    }
                }
                SettingsGroup("兼容性") {
                    ActionRow(LtIcons.Info, "HTTPS 兼容", "让旧版 iOS 连接现代的 HTTPS 网站", tag = "network_https_info") { showHttps = true }
                    if (config.route == NetworkRoute.DIRECT) SwitchRow(LtIcons.Network, "允许访问局域网", "访问你所在 Wi-Fi 网络中的其他设备。默认关闭", config.localNetwork, "network_local") { update(config.copy(localNetwork = it)) }
                }
                if (host.active) SettingsGroup("当前会话") {
                    NetworkSessionInfo(host.networkSessionStatus, host.networkChangeNotice)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
internal fun NetworkSessionInfo(status: NetworkSessionStatus, changeNotice: String) {
    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("network_status"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Icon(LtIcons.Info, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("本次会话的连接信息", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!status.available) {
            Text("正在等待网络状态…", style = MaterialTheme.typography.bodyMedium)
        } else {
            SessionInfoLine("连接", when (status.mode) {
                1 -> NetworkRoute.DIRECT.label
                2 -> NetworkRoute.ARCHIVE.label
                else -> "网络已关闭"
            }, "network_session_connection")
            if (status.mode == 2) {
                val date = runCatching { LocalDate.parse(status.archiveDate, DateTimeFormatter.BASIC_ISO_DATE)
                    .format(DateTimeFormatter.ofPattern("d MMMM yyyy")) }.getOrDefault(status.archiveDate)
                SessionInfoLine("存档日期", date, "network_session_date")
            }
            if (status.mode != 0) {
                SessionInfoLine(if (status.setupError) "客户机配置需要处理" else "客户机配置", if (status.setup == "Ready") "就绪 — 证书与代理设置已安装" else status.setup,
                    "network_session_setup", status.setupError)
                SessionInfoLine("网络活动", status.activity, "network_session_activity")
                if (status.connections > 0) SessionInfoLine("会话总计",
                    "收到的连接：${status.connections}\n已完成：${status.completed} · 错误：${status.failed}", "network_session_totals")
                if (status.lastResult.isNotEmpty()) SessionInfoLine(if (status.lastResultError) "最近结果（错误）" else "最近结果", status.lastResult, "network_session_result", status.lastResultError)
                if (status.setup == "Ready" && status.connections == 0L) {
                    Text("配置已完成。在 Safari 中打开一个页面以检查连接。显示就绪并不代表某个网站一定能加载。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (changeNotice.isNotEmpty()) SessionInfoLine("设置更新", changeNotice, "network_change_notice")
    }
}

@Composable
private fun SessionInfoLine(label: String, value: String, tag: String, error: Boolean = false) {
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun RouteRow(route: NetworkRoute, subtitle: String, selected: NetworkRoute, onSelect: (NetworkRoute) -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected == route, role = Role.RadioButton, onClick = { onSelect(route) })
        .testTag(if (route == NetworkRoute.DIRECT) "network_direct" else "network_wayback")
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (route == NetworkRoute.DIRECT) LtIcons.Network else LtIcons.History, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(route.label, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        RadioButton(selected == route, onClick = null)
    }
}
