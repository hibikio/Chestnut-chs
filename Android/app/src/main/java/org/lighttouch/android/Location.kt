package org.lighttouch.android

// Settings > Location: where the devices are, one position for the whole app. The iPhone 3GS's and iPhone 5's GPS
// report it to iOS. Live GPS follows the phone's own location instead, only while an app on the device asks for its
// position (EngineService's LocationFeed); without the permission or with the phone's location off, the set position.

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun degrees(value: Double) = "%.6f".format(java.util.Locale.ROOT, value)

/** The Settings row's summary: "Live GPS", or the set position. */
internal fun locationSummary(s: AppSettings): String = if (s.liveGps) "实时 GPS" else {
    val (latitude, longitude) = s.location
    "${degrees(latitude)}, ${degrees(longitude)}" + if (s.location == AppSettings.APPLE_PARK) " (Apple Park)" else ""
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun LocationScreen(host: GuestHost, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val s = host.settings
    val saved = s.location
    var latitude by remember(saved) { mutableStateOf(degrees(saved.first)) }
    var longitude by remember(saved) { mutableStateOf(degrees(saved.second)) }
    val lat = latitude.trim().toDoubleOrNull()
    val lon = longitude.trim().toDoubleOrNull()
    val valid = lat != null && lon != null && AppSettings.locationValid(lat, lon)
    // How Live GPS stands in the running worker, once a second while the page is open.
    var live by remember { mutableStateOf<android.os.Bundle?>(null) }
    LaunchedEffect(s.liveGps) {
        while (true) {
            live = withContext(Dispatchers.IO) { host.locationState() }
            delay(1000)
        }
    }
    fun save(position: Pair<Double, Double>) { s.location = position; host.applySettings() }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun permitted() = listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
    // Why Chestnut wants the location, before Android's own prompt.
    var explain by remember { mutableStateOf(false) }
    if (explain) AlertDialog(onDismissRequest = { explain = false }, icon = { Icon(LtIcons.Place, null) },
        title = { Text("使用你的位置？", style = MaterialTheme.typography.titleMedium) },
        text = { Text("设备上的应用会看到你所在的位置。Chestnut 只会在其中某个应用请求时查询。") },
        confirmButton = { TextButton(onClick = { explain = false; host.enableLiveGps() }, Modifier.testTag("live_gps_continue")) { Text("继续") } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text("暂不") } })
    Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("location_back")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Text("位置", style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("location_settings")) {
                SettingsGroup("实时 GPS") {
                    SwitchRow(LtIcons.Place, "使用这台手机的位置", null,
                        s.liveGps, "live_gps_toggle") {
                        when { !it -> { s.liveGps = false; host.applySettings() }; permitted() -> host.enableLiveGps(); else -> explain = true }
                    }
                    if (s.liveGps) {
                        val state = live?.getString("state")?.let { name -> LocationFeed.State.entries.firstOrNull { it.name == name } }
                        val fix = live?.takeIf { it.containsKey("latitude") }?.let {
                            "${degrees(it.getDouble("latitude"))}, ${degrees(it.getDouble("longitude"))}" +
                                (it.getFloat("accuracy").takeIf { a -> a > 0 }?.let { a -> " (±${a.toInt()} m)" } ?: "")
                        }
                        Text(listOfNotNull(state?.label ?: LocationFeed.State.IDLE.label, fix).joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 54.dp, end = 16.dp, bottom = 10.dp).testTag("live_gps_state"))
                        if (state == LocationFeed.State.DENIED)
                            TextButton({ explain = true }, Modifier.padding(start = 46.dp)) { Text("允许定位") }
                    }
                }
                SettingsGroup("设置位置") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(latitude, { latitude = it }, label = { Text("纬度") }, singleLine = true, isError = lat == null || !valid,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f).testTag("location_latitude"))
                            Spacer(Modifier.width(8.dp))
                            OutlinedTextField(longitude, { longitude = it }, label = { Text("经度") }, singleLine = true, isError = lon == null || !valid,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f).testTag("location_longitude"))
                        }
                        if (!valid) Text("纬度范围 -90 到 90，经度范围 -180 到 180", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                        Row(Modifier.padding(top = 8.dp)) {
                            Button({ save(lat!! to lon!!) }, enabled = valid && (lat to lon) != saved, modifier = Modifier.testTag("location_set")) { Text("设置") }
                            Spacer(Modifier.width(8.dp))
                            TextButton({ save(AppSettings.APPLE_PARK) }, enabled = saved != AppSettings.APPLE_PARK,
                                modifier = Modifier.testTag("location_apple_park")) { Text("Apple Park") }
                        }
                    }
                }
                Text("用于所有设备，包括 iPhone 3GS、iPhone 4 和 iPhone 5。如果某个应用找不到位置，请在设备的「设置」应用中开启定位服务。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                // Apple retired the servers iOS 6 and 7 Maps load from (docs/NETWORK.md); the position still reaches them.
                Text("iOS 6 和 7 上的 Apple 地图只显示空白网格：Apple 已关闭相关服务器。iOS 4 和 5 上的地图（Google）以及 iPhone 5 上的地图仍可加载。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp))
            }
        }
    }
}
