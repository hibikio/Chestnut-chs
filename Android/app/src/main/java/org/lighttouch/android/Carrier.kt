package org.lighttouch.android

import android.os.Bundle
import android.os.Handler
import android.os.RemoteException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.json.JSONObject

// Carrier: the fake cellular network of a device with a modem (iPhone 3GS, iPhone 4), like Light Touch for Mac's
// Carrier panel. The settings are the device's, saved with its record by the shared core, which applies them at every
// boot and to a running modem (EngineService.setCarrier). Calls and texts go straight to the running modem.

/** A device's carrier settings (Portable lt_carrier). */
data class CarrierSettings(
    val carrier: String, val mccMnc: String, val registered: Boolean, val simPresent: Boolean, val bars: Int,
    val lastCaller: String, val lastSender: String,
) {
    val mcc get() = mccMnc.take(3)
    val mnc get() = mccMnc.drop(3)
    val summary get() = when {
        !simPresent -> "无 SIM 卡"
        !registered -> "无服务"
        else -> "$carrier · $bars 格"
    }

    fun toBundle() = Bundle().apply {
        putString("carrier", carrier); putString("mccMnc", mccMnc); putBoolean("registered", registered)
        putBoolean("simPresent", simPresent); putInt("bars", bars)
        putString("lastCaller", lastCaller); putString("lastSender", lastSender)
    }

    companion object {
        fun of(b: Bundle) = CarrierSettings(b.getString("carrier") ?: "", b.getString("mccMnc") ?: "", b.getBoolean("registered"),
            b.getBoolean("simPresent"), b.getInt("bars"), b.getString("lastCaller") ?: "", b.getString("lastSender") ?: "")
    }
}

/** The modem's state as the core reports it (lt_runtime_modem_status). */
data class ModemStatus(
    val carrier: String, val callState: String, val lastDialed: String, val lastMoSms: String, val moSmsCount: Long,
    val gps: Boolean, val error: String?, val pending: Boolean,
) {
    /** The other end of the call the device is placing can pick up. */
    val canAnswer get() = callState == "dialing" || callState == "alerting"
    val inCall get() = callState.isNotEmpty() && callState != "idle"
    val callLabel get() = when (callState) {
        "dialing" -> "正在拨号"; "alerting" -> "正在拨号（对方振铃）"; "incoming" -> "来电振铃"
        "active" -> "已接通"; "held" -> "保持中"; else -> "无通话"
    }
    /** The last text the device sent, as (number, text); "|" (none yet) has no number. */
    val lastSent get() = lastMoSms.indexOf('|').takeIf { it > 0 }?.let { lastMoSms.take(it) to lastMoSms.drop(it + 1) }

    companion object {
        fun parse(json: String): ModemStatus? = runCatching {
            val o = JSONObject(json)
            ModemStatus(o.optString("carrier"), o.optString("call-state", "idle"), o.optString("last-dialed"),
                o.optString("last-mo-sms"), o.optLong("mo-sms-count"), o.optBoolean("gps"),
                if (o.isNull("error")) null else o.optString("error").ifEmpty { null }, o.optBoolean("pending"))
        }.getOrNull()
    }
}

/** The modem's refusal in words for people: the engine's own sentences name AT-level conditions. */
internal fun refusalText(error: String) = if (error.startsWith("the modem is not in a state"))
    "设备尚未接入网络：iOS 可能仍在启动，或者「已注册」或 SIM 卡处于关闭状态" else error

/** The modem's rules (Portable Carrier.hpp), for hints while typing; the core checks again when saving or sending. */
internal object CarrierRules {
    fun numberOk(s: String): Boolean { val d = s.removePrefix("+"); return d.length in 1..20 && d.all { it in '0'..'9' } }
    fun carrierOk(s: String): Boolean { val bytes = s.toByteArray(); return bytes.size in 1..32 && s.none { it < ' ' || it == '\u007f' || it == '"' } }
    fun plmnOk(mcc: String, mnc: String) = mcc.length == 3 && mnc.length in 2..3 && (mcc + mnc).all { it in '0'..'9' }

    private val single = ("@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑ§¿" +
        " abcdefghijklmnopqrstuvwxyzäöüñà").toSet()
    private val escaped = "^{}\\[]|€".toSet()

    /** (used, limit): GSM 7-bit septets of 160 when every character is in that alphabet, else UTF-16 units of 70;
     *  limit 0 for characters beyond U+FFFF, which the modem can't send. */
    fun smsLength(text: String): Pair<Int, Int> {
        if (text.any { it.isSurrogate() }) return text.length to 0
        if (text.all { it in single || it in escaped }) return text.length + text.count { it in escaped } to 160
        return text.length to 70
    }
    fun smsOk(text: String) = text.isNotEmpty() && smsLength(text).let { (used, limit) -> used <= limit }
}

/** The carrier controls' state for the current device, held by the activity. Engine calls run on a background thread. */
class CarrierController(private val engine: () -> IEngine?, private val handler: Handler, private val onError: (String) -> Unit) {
    var deviceId by mutableStateOf(""); private set
    var settings by mutableStateOf<CarrierSettings?>(null); private set
    var status by mutableStateOf<ModemStatus?>(null); private set
    /** What the modem or the core refused last, until the next action. */
    var message by mutableStateOf(""); private set
    /** Texts the device sent this session (number, text), oldest first. */
    val sent = mutableStateListOf<Pair<String, String>>()

    private fun background(name: String, work: (IEngine) -> String) {
        val worker = engine() ?: return
        Thread({
            val result = try { work(worker) } catch (e: RemoteException) { e.message ?: "工作进程不可用" }
            handler.post { if (result.isNotEmpty()) { message = result; onError("运营商：$result") } }
        }, name).start()
    }

    /** Follow the current device: load its settings when it changes (devices without a modem have none). */
    fun follow(device: DeviceSummary?) {
        val id = device?.takeIf { it.cellular }?.id ?: ""
        if (id == deviceId) return
        deviceId = id; settings = null; status = null; message = ""; sent.clear()
        if (id.isEmpty()) return
        val worker = engine() ?: return
        Thread({
            val b = try { worker.carrier(id) } catch (_: RemoteException) { null }
            handler.post { if (deviceId == id && b != null && b.getString("error").isNullOrEmpty()) settings = CarrierSettings.of(b) }
        }, "carrier-load").start()
    }

    /** Save (a running device takes what changed); shown at once, put back if the core refuses. */
    fun save(next: CarrierSettings) {
        val id = deviceId.takeIf { it.isNotEmpty() } ?: return
        val previous = settings
        settings = next; message = ""
        val worker = engine() ?: return
        Thread({
            val result = try { worker.setCarrier(id, next.toBundle()) } catch (e: RemoteException) { e.message ?: "工作进程不可用" }
            handler.post { if (result.isNotEmpty() && deviceId == id) { message = result; onError("运营商：$result"); if (settings == next) settings = previous } }
        }, "carrier-save").start()
    }

    private fun modem(action: String, value: String) { message = ""; background("carrier-modem") { it.modem(action, value) } }

    fun ring(number: String) {
        val n = number.trim()
        settings?.let { if (it.lastCaller != n) save(it.copy(lastCaller = n)) }
        modem("incoming-call", n)
    }
    fun text(number: String, body: String) {
        val n = number.trim()
        settings?.let { if (it.lastSender != n) save(it.copy(lastSender = n)) }
        modem("incoming-sms", "$n|$body")
    }
    fun answer() = modem("remote-answer", "1")
    fun hangUp() = modem("remote-hangup", "1")

    /** One poll, on the activity's poll thread: the modem's state while the device runs. */
    fun poll(worker: IEngine?, running: Boolean) {
        if (deviceId.isEmpty()) return
        val json = if (running) try { worker?.modemStatus() ?: "" } catch (_: RemoteException) { "" } else ""
        val next = ModemStatus.parse(json)
        handler.post {
            val old = status
            if (next != null && old != null && next.moSmsCount > old.moSmsCount) next.lastSent?.let { sent.add(it); if (sent.size > 20) sent.removeAt(0) }
            if (next != null && !next.pending && next.error != null && (old?.error != next.error || old.pending)) {
                message = refusalText(next.error); onError("运营商：$message")
            }
            status = next
        }
    }
}

private enum class CarrierDialog { CALL, TEXT }

/** Call… and Send text…, asked from the dock's menu or full screen's. */
@Composable
private fun CarrierDialogs(carrier: CarrierController, dialog: CarrierDialog?, onDismiss: () -> Unit) {
    val saved = carrier.settings ?: return
    when (dialog) {
        CarrierDialog.CALL -> {
            var number by rememberSaveable { mutableStateOf(saved.lastCaller) }
            val valid = CarrierRules.numberOk(number.trim())
            AlertDialog(onDismissRequest = onDismiss, modifier = DialogTags,
                icon = { Icon(LtIcons.Call, null) },
                title = { Text("呼叫设备", style = MaterialTheme.typography.titleMedium) },
                text = {
                    Column {
                        Text("设备会从这个号码收到来电；请在设备上接听。", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(number, { number = it }, label = { Text("来电号码") }, singleLine = true,
                            isError = number.isNotBlank() && !valid,
                            supportingText = { if (number.isNotBlank() && !valid) Text("1 到 20 位数字，可在前面加 +") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.testTag("carrier_caller"))
                    }
                },
                confirmButton = { Button(onClick = { onDismiss(); carrier.ring(number) }, enabled = valid, modifier = Modifier.testTag("carrier_call")) { Text("呼叫") } },
                dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
        }
        CarrierDialog.TEXT -> {
            var number by rememberSaveable { mutableStateOf(saved.lastSender) }
            var body by rememberSaveable { mutableStateOf("") }
            val numberOk = CarrierRules.numberOk(number.trim())
            val (used, limit) = CarrierRules.smsLength(body)
            AlertDialog(onDismissRequest = onDismiss, modifier = DialogTags,
                icon = { Icon(LtIcons.Sms, null) },
                title = { Text("向设备发送短信", style = MaterialTheme.typography.titleMedium) },
                text = {
                    Column {
                        OutlinedTextField(number, { number = it }, label = { Text("发送号码") }, singleLine = true,
                            isError = number.isNotBlank() && !numberOk,
                            supportingText = { if (number.isNotBlank() && !numberOk) Text("1 到 20 位数字，可在前面加 +") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.testTag("carrier_sender"))
                        OutlinedTextField(body, { body = it }, label = { Text("短信内容") }, minLines = 3, maxLines = 6,
                            isError = used > limit,
                            supportingText = { Text(if (limit == 0) "这种老式短信无法发送表情符号" else "$used / $limit") },
                            modifier = Modifier.fillMaxWidth().testTag("carrier_message"))
                    }
                },
                confirmButton = { Button(onClick = { onDismiss(); carrier.text(number, body) }, enabled = numberOk && body.isNotEmpty() && used <= limit,
                    modifier = Modifier.testTag("carrier_send")) { Text("发送") } },
                dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
        }
        null -> {}
    }
}

/** The Carrier menu's items: the call's state and controls, Call…, Send text… and the settings. */
@Composable
private fun CarrierMenuItems(host: GuestHost, close: () -> Unit, ask: (CarrierDialog) -> Unit) {
    val carrier = host.carrier
    val status = carrier.status
    val onNetwork = carrier.settings?.let { it.registered && it.simPresent } ?: false
    Text(status?.callLabel ?: "无通话", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("carrier_call_state"))
    if (status?.canAnswer == true) DropdownMenuItem(text = { Text("接听") }, leadingIcon = { Icon(LtIcons.Call, null) },
        onClick = { close(); carrier.answer() }, modifier = Modifier.testTag("carrier_answer"))
    if (status?.inCall == true) DropdownMenuItem(text = { Text("挂断", color = LtColors.Danger) }, leadingIcon = { Icon(LtIcons.CallEnd, null, tint = LtColors.Danger) },
        onClick = { close(); carrier.hangUp() }, modifier = Modifier.testTag("carrier_hang_up"))
    DropdownMenuItem(text = { Text("呼叫…") }, leadingIcon = { Icon(LtIcons.Call, null) }, enabled = onNetwork && status?.inCall != true,
        onClick = { close(); ask(CarrierDialog.CALL) }, modifier = Modifier.testTag("carrier_menu_call"))
    DropdownMenuItem(text = { Text("发送短信…") }, leadingIcon = { Icon(LtIcons.Sms, null) }, enabled = onNetwork,
        onClick = { close(); ask(CarrierDialog.TEXT) }, modifier = Modifier.testTag("carrier_menu_text"))
    HorizontalDivider()
    DropdownMenuItem(text = { Text("运营商设置…") }, leadingIcon = { Icon(LtIcons.Signal, null) },
        onClick = { close(); host.navigate(Screen.CARRIER) }, modifier = Modifier.testTag("carrier_menu_settings"))
}

/** Whether the session shows the Carrier button: the device runs, has a modem, and the (app-wide) setting is on. */
internal val GuestHost.carrierButton get() = active && selected?.cellular == true && settings.carrierButton

/** The dock's Carrier button and its menu. */
@Composable
internal fun CarrierDockButton(host: GuestHost, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<CarrierDialog?>(null) }
    val inCall = host.carrier.status?.inCall == true
    Box(modifier) {
        DockButton(LtIcons.Signal, "运营商", { menu = true }, Modifier.fillMaxWidth(), enabled = host.shownStatus in listOf("running", "paused"),
            tint = if (inCall) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, tag = "carrier_button")
        DropdownMenu(menu, { menu = false }) { CarrierMenuItems(host, { menu = false }) { dialog = it } }
    }
    CarrierDialogs(host.carrier, dialog) { dialog = null }
}

/** Full screen's Carrier key: the same menu. */
@Composable
internal fun CarrierKey(host: GuestHost, key: @Composable (onClick: () -> Unit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<CarrierDialog?>(null) }
    Box {
        key { menu = true }
        DropdownMenu(menu, { menu = false }) { CarrierMenuItems(host, { menu = false }) { dialog = it } }
    }
    CarrierDialogs(host.carrier, dialog) { dialog = null }
}

/** Settings → Carrier: the device's network, the dock button, and calls and texts. Its position is Settings → Location's. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun CarrierScreen(host: GuestHost, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val carrier = host.carrier
    val device = host.selected
    val saved = carrier.settings
    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("carrier_back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Column {
                    Text("运营商", style = MaterialTheme.typography.titleLarge)
                    device?.let { Text(it.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (saved == null || device?.cellular != true) {
                Text(if (device?.cellular == false) "此设备没有蜂窝基带。" else "正在载入…", Modifier.padding(24.dp))
                return@Column
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("carrier_settings")) {
                NetworkGroup(saved, carrier::save)
                Text("随此设备保存，每次启动都会使用。更改会立即送达正在运行的设备；iOS 可能需要几秒钟才更新状态栏。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                SettingsGroup("会话停靠栏") {
                    SwitchRow(LtIcons.Signal, "显示运营商按钮", "在每个 iPhone 上：用停靠栏按钮呼叫设备、发送短信以及打开这些设置",
                        host.settings.carrierButton, "carrier_dock_toggle") { host.settings.carrierButton = it }
                }
                // The calls and texts themselves are the dock button's (one control per action): this shows how they stand.
                SettingsGroup("本次会话") {
                    if (host.shownStatus !in listOf("running", "paused")) Text("启动设备后，这里会显示它的通话和短信。",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
                    else {
                        val status = carrier.status
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(LtIcons.Call, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(status?.let { if (it.canAnswer && it.lastDialed.isNotEmpty()) "${it.callLabel}: ${it.lastDialed}" else it.callLabel } ?: "无通话",
                                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("carrier_page_call_state"))
                                Text(if (host.settings.carrierButton) "停靠栏的运营商按钮可呼叫设备、发送短信、接听和挂断"
                                    else "开启「显示运营商按钮」即可从停靠栏呼叫设备、发送短信",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Column(Modifier.padding(start = 54.dp, end = 16.dp, bottom = 12.dp)) {
                            if (carrier.sent.isEmpty()) Text("设备发出的短信会显示在这里。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                Text("设备发出的短信", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                for ((number, text) in carrier.sent.takeLast(5).reversed()) {
                                    Text("发给 $number", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                                    Text(text, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
                if (carrier.message.isNotEmpty()) Text(carrier.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp).testTag("carrier_message_text"))
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun NetworkGroup(saved: CarrierSettings, save: (CarrierSettings) -> Unit) {
    var name by remember(saved.carrier) { mutableStateOf(saved.carrier) }
    var mcc by remember(saved.mccMnc) { mutableStateOf(saved.mcc) }
    var mnc by remember(saved.mccMnc) { mutableStateOf(saved.mnc) }
    SettingsGroup("网络") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("运营商名称") }, singleLine = true,
                isError = !CarrierRules.carrierOk(name), supportingText = { Text("显示在状态栏中。1 到 32 个字符，不能包含引号") },
                modifier = Modifier.fillMaxWidth().testTag("carrier_name"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(mcc, { mcc = it.filter(Char::isDigit).take(3) }, label = { Text("MCC") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(96.dp).testTag("carrier_mcc"))
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(mnc, { mnc = it.filter(Char::isDigit).take(3) }, label = { Text("MNC") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(96.dp).testTag("carrier_mnc"))
                Spacer(Modifier.weight(1f))
                val edited = name != saved.carrier || mcc + mnc != saved.mccMnc
                val valid = CarrierRules.carrierOk(name) && CarrierRules.plmnOk(mcc, mnc)
                if (edited) Button({ save(saved.copy(carrier = name, mccMnc = mcc + mnc)) }, enabled = valid,
                    modifier = Modifier.testTag("carrier_apply")) { Text("应用") }
            }
            Text("001 01 是测试网络", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp))
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LtIcons.Signal, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                Text("信号", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text("${saved.bars} 格", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Slider(saved.bars.toFloat(), { if (it.toInt() != saved.bars) save(saved.copy(bars = it.toInt())) }, valueRange = 0f..5f, steps = 4,
                modifier = Modifier.padding(start = 38.dp).testTag("carrier_bars"))
        }
        SwitchRow(LtIcons.Antenna, "已注册", "已接入网络。关闭后，iOS 显示“无服务”", saved.registered, "carrier_registered") { save(saved.copy(registered = it)) }
        SwitchRow(LtIcons.SimCard, "SIM 卡", "关闭后，iOS 显示“无 SIM 卡”", saved.simPresent, "carrier_sim") { save(saved.copy(simPresent = it)) }
    }
}
