package org.lighttouch.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Where an archived copy may come from: Legacy Store itself, or the Internet Archive it sends downloads to, over
 * https. Every hop of a download is held to this, not only the address the catalog names.
 */
internal fun acceptsStoreDownload(url: URL?): Boolean {
    val host = url?.host?.lowercase() ?: return false
    return url.protocol == "https" && url.userInfo == null &&
        (host == "legacystore.app" || host == "archive.org" || host.endsWith(".archive.org"))
}

/** The guest a search or download is checked against: what it runs, not the Android host. */
data class StoreTarget(val productType: String, val ios: String, val arch: String, val family: String = "1") {
    /** Whether the user's apps can be installed here ([managesApps]). */
    val managesApps get() = managesApps(ios)

    companion object {
        /** What every install entry point says on a firmware that doesn't take installs. */
        const val NO_INSTALLS = "安装 App 需要 iPhone OS 2 或更高版本。"

        /**
         * The one rule for whether a firmware takes app installs (the desktop's target::manages_apps): iPhone OS 1
         * has no installation service. iOS 10 (the iPhone 5's 10.3.4) takes them through libappsync's load in
         * installd and amfid, which its preparation sets up.
         */
        fun managesApps(ios: String): Boolean = (ios.substringBefore('.').toIntOrNull() ?: 2) in 2..10

        private val armv6 = setOf("iPod1,1", "iPod2,1", "iPhone1,1", "iPhone1,2")
        fun of(productType: String, ios: String) =
            StoreTarget(productType, ios, if (productType in armv6) "armv6" else "armv7", if (productType.startsWith("iPad")) "2" else "1")
    }
}

/** A category (the API calls it a genre). */
data class StoreGenre(val id: String, val name: String, val count: Int)
data class StoreCollection(val slug: String, val title: String, val subtitle: String?, val count: Int)
/** App rows from a listing; [next] is the address of the following page, which only the paged listings have. */
data class StorePage(val rows: List<JSONObject>, val total: Int, val next: String?)
/** One chart position. [app] is null for an app the archive has not preserved. */
data class ChartRow(val position: Int, val name: String, val developer: String?, val app: JSONObject?)
/** One archived chart snapshot: [date] is the snapshot nearest the one asked for, [dates] every snapshot of this chart. */
data class StoreChart(val title: String, val date: String, val dates: List<String>, val rows: List<ChartRow>)
data class StoreShot(val url: String, val width: Int, val height: Int)

/** The charts the website offers, as the API names them (slug to title). */
val CHART_TYPES = listOf("top-free" to "免费榜", "top-paid" to "付费榜", "top-grossing" to "畅销榜",
    "new-noteworthy" to "新品推荐", "new-free" to "新品免费", "new-paid" to "新品付费")
/** How the app lists can be ordered (the API's sort values). */
val CATEGORY_SORTS = listOf("versions" to "存档最多", "newest" to "最新", "first_date" to "最早", "name" to "A 到 Z")

/** [status] is the HTTP status when the catalog answered with an error, else 0. */
class StoreError(message: String, val status: Int = 0) : Exception(message)

/** One archived copy of one version, as the version picker lists it. */
data class StoreCopy(val ipaId: Int, val version: String, val size: Long?, val minimumOS: String?)

/**
 * Legacy Store (legacystore.app) client, as the desktop app's crates/lighttouch-catalog/src/store.rs.
 * Nothing is downloaded until download() is called, and a copy is rechecked against the target
 * immediately before transfer.
 * MD5 checks archive integrity, not publisher authenticity.
 */
object LegacyStore {
    private const val BASE = "https://legacystore.app"
    // Still LightTouch's name from before the rename, until Legacy Store says it keys nothing on it.
    private val USER_AGENT = "LightTouchAndroid/${BuildConfig.VERSION_NAME} (+https://github.com/blake-lucas/Chestnut)"
    private const val JSON_LIMIT = 8 shl 20
    private const val DOWNLOAD_LIMIT = 2L shl 30
    /** Archived copies whose executable is cut short (no device can load it), each with an intact copy of the same version. */
    private val BROKEN = mapOf(59853 to 179589)   // Fruit Ninja 1.7.4: the search row's copy
    /** The copy to select first for a search row that names [ipaId]. */
    fun preferred(ipaId: Int) = BROKEN[ipaId] ?: ipaId

    fun version(value: String?): List<Int>? = StoreVersions.parse(value)
    fun newer(a: List<Int>, b: List<Int>) = StoreVersions.newer(a, b)
    private fun requires(minimum: String?, target: StoreTarget): Boolean {
        if (minimum == null) return false
        val need = version(minimum) ?: throw StoreError("无法确认最低 iOS 版本。")
        return newer(need, version(target.ios) ?: throw StoreError("模拟设备的 iOS 版本无效。"))
    }

    /** Why a search row cannot be installed on the target, or null. Mirrors catalog.py's wording. */
    fun incompatibility(app: JSONObject): String? {
        val compat = app.optJSONObject("compat") ?: return null
        if (compat.optBoolean("compatible", true)) return null
        val reason = compat.optJSONArray("reasons")?.optString(0) ?: ""
        return when {
            reason == "armv6_slice_contains_armv7_code" || (reason.startsWith("no_") && reason.endsWith("_slice")) -> "需要更新的处理器"
            reason.startsWith("requires_ios_") -> "需要 iOS " + reason.removePrefix("requires_ios_")
            reason.startsWith("capability:!") || reason.endsWith("device_family") || reason == "family_not_requested" -> "不是为此设备制作的"
            reason.startsWith("capability:") -> "需要此设备没有的硬件"
            reason == "encrypted" -> "已加密，无法在 Chestnut 中运行"
            reason == "unavailable" -> "下载已不可用"
            reason == "not_analyzed" -> "尚未检查兼容性"
            else -> "与此设备不兼容"
        }
    }

    private val throttle = StoreThrottle()

    /**
     * One request, after its turn at the gate ([StoreThrottle]). [patient] ones (images, loaded in the background)
     * wait out a pause the server asks for and then try once more; the rest fail with how long the pause has left.
     * With [allowed], redirects are followed by hand, each only where [allowed] accepts.
     */
    private fun open(url: String, patient: Boolean = false, allowed: ((URL) -> Boolean)? = null): HttpURLConnection {
        val parsed = URL(url)
        if (parsed.protocol != "https" || parsed.host.isNullOrEmpty() || parsed.userInfo != null) throw StoreError("目录提供了无效的 HTTPS 地址。")
        var tries = if (patient) 2 else 1
        while (true) {
            tries--
            try { throttle.enter(patient) } catch (e: StoreThrottle.Paused) { throw StoreError(e.message ?: "", 429) }
            val (connection, code) = try {
                var current = parsed
                var hops = 0
                var answered: Pair<HttpsURLConnection, Int>? = null
                while (answered == null) {
                    val connection = current.openConnection() as HttpsURLConnection
                    connection.connectTimeout = 30_000; connection.readTimeout = 30_000
                    connection.setRequestProperty("User-Agent", USER_AGENT)
                    // HttpURLConnection never follows a redirect across protocols, so an https
                    // request cannot be downgraded; the final URL is checked again below.
                    if (allowed != null) connection.instanceFollowRedirects = false
                    val code = try { connection.responseCode } catch (e: java.net.UnknownHostException) {
                        // GrapheneOS's Network permission and LineageOS's per-app network access both look like no DNS.
                        throw StoreError("无法连接 Legacy Store。请检查网络连接，并在 Android 的应用设置中允许 Chestnut 访问网络。")
                    } catch (e: java.io.IOException) {
                        throw StoreError("无法连接 Legacy Store：${e.message}")
                    }
                    if (allowed == null || code !in 300..399) { answered = connection to code; continue }
                    val location = connection.getHeaderField("Location").orEmpty()
                    connection.disconnect()
                    val next = try { URL(current, location) } catch (_: java.net.MalformedURLException) { null }
                    if (next == null || location.isEmpty() || !allowed(next) || ++hops > 10)
                        throw StoreError("Legacy Store 将下载重定向到了「${next?.host ?: location.take(80)}」，Chestnut 不接受该地址。")
                    current = next
                }
                checkNotNull(answered)
            } finally { throttle.leave() }
            if (connection.url.protocol != "https") { connection.disconnect(); throw StoreError("目录重定向到了不安全的地址。") }
            if (code == 200) return connection
            val pause = throttle.answered(code, connection.getHeaderField("Retry-After"))
            val body = connection.errorStream?.use { it.readNBytes(4096) }?.decodeToString() ?: ""
            connection.disconnect()
            if (pause != null && tries > 0) continue
            throw StoreError(when {
                pause != null -> StoreThrottle.slowDown(pause)
                code == 400 && "device must be one of" in body -> "Legacy Store 尚不支持此设备。"
                code == 503 -> "Internet Archive 繁忙，请稍后重试。"
                else -> "Legacy Store 无法应答该请求（HTTP $code）。"
            }, code)
        }
    }

    private fun url(path: String, query: Map<String, String>) = BASE + path + if (query.isEmpty()) "" else "?" + query.entries.joinToString("&") {
        URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }

    /** Browsing answers, kept for ten minutes: the catalog asks to be cached, and tabs get revisited. */
    private val responses = LruCache<String, Pair<Long, JSONObject>>(64)
    private const val CACHE_MS = 10 * 60_000L

    /** [cached] is for browsing only: what is checked right before a download is always asked for afresh. */
    private fun json(path: String, query: Map<String, String> = emptyMap(), cached: Boolean = false): JSONObject = fetch(url(path, query), cached)

    private fun fetch(url: String, cached: Boolean): JSONObject {
        if (cached) responses.get(url)?.let { (time, value) -> if (System.currentTimeMillis() - time < CACHE_MS) return value }
        val connection = open(url)
        val body = try { connection.inputStream.use { it.readNBytes(JSON_LIMIT + 1) } } finally { connection.disconnect() }
        if (body.size > JSON_LIMIT) throw StoreError("目录响应超出大小限制。")
        val value = try { JSONObject(body.decodeToString()) } catch (_: org.json.JSONException) { throw StoreError("Legacy Store 发来的响应无法读取。") }
        if (cached) responses.put(url, System.currentTimeMillis() to value)
        return value
    }

    private fun apps(query: Map<String, String>, target: StoreTarget): List<JSONObject> {
        val list = json("/api/emulator/apps", query + mapOf("device" to target.productType, "os" to target.ios)).optJSONArray("apps")
            ?: throw StoreError("Legacy Store 发来的应用列表无法读取。")
        if (list.length() > 500) throw StoreError("Legacy Store 发来的应用列表无法读取。")
        return (0 until list.length()).map { index ->
            val app = list.optJSONObject(index)
            if (app == null || app.optInt("ipa_id") <= 0 || app.optString("name").isEmpty() || app.optString("download_url").isEmpty())
                throw StoreError("Legacy Store 发来的应用条目无法读取。")
            app
        }
    }

    /** Empty query lists the catalog's featured compatible apps; a query includes incompatible rows. */
    fun search(query: String, target: StoreTarget): List<JSONObject> =
        apps(if (query.isBlank()) mapOf("limit" to "50") else mapOf("limit" to "50", "q" to query.trim(), "incompatible" to "include"), target)

    fun compatibleCopy(ipaId: Int, target: StoreTarget): JSONObject {
        val found = apps(mapOf("ipa_id" to ipaId.toString()), target)
        if (found.size != 1 || found[0].optInt("ipa_id") != ipaId) throw StoreError("此副本已不可用。")
        incompatibility(found[0])?.let { throw StoreError(it) }
        return found[0]
    }

    fun copyDetails(ipaId: Int): JSONObject {
        val copy = json("/api/v1/copies/$ipaId")
        if (copy.optString("ipa_id") != ipaId.toString()) throw StoreError("Legacy Store 返回了另一个存档副本。")
        return copy
    }

    private fun runs(architectures: JSONArray?, target: StoreTarget): Boolean =
        architectures != null && (0 until architectures.length()).map { architectures.optString(it) }
            .any { it == target.arch || (target.arch == "armv7" && it == "armv6") }

    /** How the catalog addresses an app: its App Store id, or its bundle id (which the catalog redirects), URL-escaped for a path. */
    fun appKey(app: JSONObject): String? =
        (app.text("app_store_id") ?: app.text("bundle_id") ?: app.text("app_url")?.trimEnd('/')?.substringAfterLast('/'))
            ?.let { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    /**
     * Every archived copy of the app that could run on the target, newest first. The
     * copy the search row named is always kept so the picker can show it selected, unless it is broken.
     */
    fun versions(app: JSONObject, target: StoreTarget): List<StoreCopy> {
        val key = appKey(app) ?: throw StoreError("此 App 没有目录标识符。")
        val data = json("/api/v1/apps/$key/versions", cached = true).optJSONArray("data")
            ?: throw StoreError("Legacy Store 发来的版本信息无法读取。")
        return runnableCopies(data, app.optInt("ipa_id"), target)
    }

    /** The copies in a catalog version list that run on [target], plus the one named [chosen] (if any) whether it runs or not. */
    private fun runnableCopies(data: JSONArray, chosen: Int, target: StoreTarget): List<StoreCopy> {
        val rows = mutableListOf<StoreCopy>()
        for (v in 0 until data.length()) {
            val entry = data.optJSONObject(v) ?: continue
            val minimum = entry.optString("minimum_os_version").ifEmpty { null }
            val copies = entry.optJSONArray("copies") ?: continue
            for (c in 0 until copies.length()) {
                val copy = copies.optJSONObject(c) ?: continue
                val id = copy.optString("ipa_id").toIntOrNull()?.takeIf { it !in BROKEN } ?: continue
                val machoMinimum = copy.optString("macho_min_os").ifEmpty { null }
                val fits = copy.optString("install_status") == "installable" && runs(copy.optJSONArray("architectures"), target) &&
                    runCatching { !requires(minimum, target) && !requires(machoMinimum, target) }.getOrDefault(false)
                if (fits || id == chosen) rows += StoreCopy(id, entry.optString("version", "未知"),
                    copy.optLong("size").takeIf { it > 0 }, listOfNotNull(minimum, machoMinimum).maxWithOrNull { a, b ->
                        val x = version(a) ?: listOf(0, 0, 0); val y = version(b) ?: listOf(0, 0, 0)
                        if (newer(x, y)) 1 else if (newer(y, x)) -1 else 0 })
            }
        }
        return rows
    }

    /** An installed app the catalog knows: a listing row for its page, and the newest version that runs on the device. */
    class Known(val app: JSONObject, val newest: String?)

    /**
     * The catalog's entry for a bundle id (the catalog redirects the bundle id to the app), or null when it has
     * none. One cached request: the app's own answer lists its versions. Another identity coming back is "none".
     */
    fun lookup(bundleId: String, target: StoreTarget): Known? {
        val body = try { json("/api/v1/apps/" + URLEncoder.encode(bundleId, "UTF-8").replace("+", "%20"), cached = true) }
            catch (e: StoreError) { if (e.status == 404) return null else throw e }
        if (!body.optString("bundle_id").equals(bundleId, ignoreCase = true)) return null
        val app = JSONObject().put("bundle_id", body.optString("bundle_id")).put("name", body.text("name") ?: body.text("display_name") ?: bundleId)
        for (key in listOf("app_store_id", "developer", "icon_url")) body.text(key)?.let { app.put(key, it) }
        val versions = body.optJSONArray("versions")?.let { runnableCopies(it, 0, target) } ?: emptyList()
        return Known(app, StoreVersions.newest(versions.map { it.version }))
    }

    /** catalog.py check_copy: identity, availability, slice, family and minimum OS. */
    fun checkCopy(copy: JSONObject, app: JSONObject, target: StoreTarget) {
        if (copy.optString("ipa_id") != app.optInt("ipa_id").toString() || copy.optString("bundle_id") != app.optString("bundle_id"))
            throw StoreError("存档副本已与此 App 不再匹配。")
        if (!copy.optBoolean("available", false)) throw StoreError("此存档下载已不可用。")
        val binary = copy.optJSONObject("binary") ?: throw StoreError("此副本尚未检查兼容性。")
        if (binary.optString("install_status") != "installable") throw StoreError("此副本已加密，或尚未被归类为可安装。")
        if (!runs(binary.optJSONArray("architectures"), target) || (target.arch == "armv6" && binary.optBoolean("armv7_code", false)))
            throw StoreError("此副本需要比此设备更新的处理器。")
        binary.optJSONArray("device_family_macho")?.let { families ->
            if (families.length() > 0 && (0 until families.length()).none { families.optString(it) == target.family })
                throw StoreError("此副本不是为此设备制作的。")
        }
        for (minimum in listOf(app.optString("min_os"), binary.optString("macho_min_os")).filter { it.isNotEmpty() && it != "null" })
            if (requires(minimum, target)) throw StoreError("需要 iOS $minimum；此设备运行 iOS ${target.ios}。")
    }

    /** Download one revalidated copy into a fresh private directory; the caller deletes it after install. */
    fun download(app: JSONObject, target: StoreTarget, scratch: File, progress: (Long, Long?) -> Unit, cancelled: () -> Boolean): File {
        val current = compatibleCopy(app.optInt("ipa_id"), target)
        if (current.optString("bundle_id") != app.optString("bundle_id")) throw StoreError("存档副本已与此 App 不再匹配。")
        val details = copyDetails(current.optInt("ipa_id"))
        checkCopy(details, current, target)
        val checksum = details.optString("md5").takeIf { it.isNotEmpty() && it != "null" }
        if (checksum != null && !Regex("[0-9a-fA-F]{32}").matches(checksum)) throw StoreError("存档提供的文件校验和无效。")
        val size = if (details.isNull("size")) null else details.optLong("size").also {
            if (it !in 1..DOWNLOAD_LIMIT) throw StoreError("存档提供的文件大小无效。")
        }
        val directory = File(scratch, "catalog-${current.optInt("ipa_id")}-${System.nanoTime()}")
        if (!directory.mkdirs()) throw StoreError("无法创建下载文件夹。")
        val partial = File(directory, "download.partial"); val final = File(directory, "App.ipa")
        try {
            val address = current.optString("download_url")
            if (!acceptsStoreDownload(try { URL(address) } catch (_: java.net.MalformedURLException) { null }))
                throw StoreError("Legacy Store 指定的下载地址 Chestnut 不接受。")
            val connection = open(address, allowed = ::acceptsStoreDownload)
            val digest = MessageDigest.getInstance("MD5")
            var count = 0L
            try {
                connection.inputStream.use { input: InputStream -> partial.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        if (cancelled()) throw StoreError("下载已取消。")
                        val read = input.read(buffer)
                        if (read < 0) break
                        count += read
                        if (count > DOWNLOAD_LIMIT || (size != null && count > size)) throw StoreError("下载内容比存档标明的大小更大。")
                        output.write(buffer, 0, read); digest.update(buffer, 0, read)
                        progress(count, size)
                    }
                    output.fd.sync()
                } }
            } finally { connection.disconnect() }
            if (count == 0L || (size != null && count != size)) throw StoreError("下载不完整，或与存档的大小不符。")
            if (checksum != null && digest.digest().joinToString("") { "%02x".format(it) } != checksum.lowercase())
                throw StoreError("下载的 IPA 未通过校验和检查。")
            if (!partial.renameTo(final)) throw StoreError("无法保存下载文件。")
            return final
        } catch (e: Exception) {
            directory.deleteRecursively()
            throw if (e is StoreError) e else StoreError("下载失败：${e.message}")
        }
    }

    private fun rows(list: org.json.JSONArray?, what: String): List<JSONObject> {
        if (list == null || list.length() > 500) throw StoreError("Legacy Store 发来的$what无法读取。")
        return (0 until list.length()).map { index ->
            val app = list.optJSONObject(index)
            if (app == null || app.optString("name").isEmpty()) throw StoreError("Legacy Store 发来的应用条目无法读取。")
            app
        }
    }

    /** The categories that have apps, A to Z. */
    fun genres(): List<StoreGenre> {
        val data = json("/api/v1/genres", cached = true).optJSONArray("data") ?: throw StoreError("Legacy Store 发来的分类列表无法读取。")
        return (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            .map { StoreGenre(it.optString("genre_id"), it.optString("name"), it.optInt("app_count")) }
            .filter { it.id.isNotEmpty() && it.name.isNotEmpty() && it.count > 0 }.sortedBy { it.name.lowercase() }
    }

    /** The first page of a category's apps, in [CATEGORY_SORTS] order; [page] follows [StorePage.next]. */
    fun genreApps(genreId: String, sort: String): StorePage =
        page(url("/api/v1/apps", mapOf("genre" to genreId, "sort" to sort, "limit" to "50")))

    /** A page of a paged listing, from the address the catalog gave for it. Only the catalog's own addresses are followed. */
    fun page(address: String): StorePage {
        if (URL(address).host != URL(BASE).host) throw StoreError("目录提供了意外的地址。")
        val body = fetch(address, true)
        return StorePage(rows(body.optJSONArray("data"), "应用列表"), body.optInt("total"), body.text("next_url"))
    }

    fun collections(): List<StoreCollection> {
        val data = json("/api/v1/collections", cached = true).optJSONArray("data") ?: throw StoreError("Legacy Store 发来的合集列表无法读取。")
        return (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            .map { StoreCollection(it.optString("slug"), it.optString("title"), it.text("subtitle") ?: it.text("series"), it.optInt("app_count")) }
            .filter { it.slug.isNotEmpty() && it.title.isNotEmpty() }
    }

    /** A collection's apps in the editors' order; a member's note, if it has one, rides along as "label". */
    fun collection(slug: String): StorePage {
        val members = json("/api/v1/collections/" + URLEncoder.encode(slug, "UTF-8"), cached = true).optJSONArray("members")
            ?: throw StoreError("Legacy Store 发来的合集无法读取。")
        val apps = (0 until members.length()).mapNotNull { members.optJSONObject(it) }.mapNotNull { member ->
            // A member the archive has not preserved has only its label, and is listed greyed out.
            member.optJSONObject("app")?.also { app -> member.text("label")?.let { app.put("label", it) } }
                ?: member.text("label")?.let { JSONObject().put("name", it).put("ghost", true) }
        }
        return StorePage(rows(org.json.JSONArray(apps), "合集"), apps.size, null)
    }

    /** One archived chart. [date] (YYYY-MM-DD) picks the snapshot nearest it; the newest when null. */
    fun chart(type: String, device: String, genreId: String?, date: String?): StoreChart {
        val query = mutableMapOf("type" to type, "device" to device)
        genreId?.let { query["genre"] = it }; date?.let { query["date"] = it }
        val body = try { json("/api/v1/charts", query, cached = true) } catch (e: StoreError) {
            // Most type, category and device combinations were never captured.
            throw if (e.status == 404) StoreError("此选择没有已存档的榜单。", 404) else e
        }
        val positions = body.optJSONArray("positions") ?: throw StoreError("Legacy Store 发来的榜单无法读取。")
        val dates = body.optJSONArray("available_dates")?.let { list -> (0 until list.length()).map { list.optString(it) } } ?: emptyList()
        return StoreChart(body.optJSONObject("chart_type")?.optString("name") ?: type, body.optString("snapshot_date"), dates,
            (0 until positions.length()).mapNotNull { positions.optJSONObject(it) }.map {
                ChartRow(it.optInt("position"), it.optString("name"), it.text("developer"), it.optJSONObject("app"))
            })
    }

    /** What the catalog says about an app beyond its listing row: category, first release, copyright. */
    fun appInfo(app: JSONObject): JSONObject {
        val key = appKey(app) ?: throw StoreError("此 App 没有目录标识符。")
        return json("/api/v1/apps/$key", cached = true)
    }

    /** The newest archived set of screenshots (the catalog has no app descriptions). */
    fun screenshots(app: JSONObject): List<StoreShot> {
        val key = appKey(app) ?: return emptyList()
        val sets = json("/api/v1/apps/$key/screenshots", cached = true).optJSONArray("data") ?: return emptyList()
        val shots = (0 until sets.length()).mapNotNull { sets.optJSONObject(it)?.optJSONArray("shots") }.firstOrNull { it.length() > 0 } ?: return emptyList()
        return (0 until shots.length()).mapNotNull { shots.optJSONObject(it) }
            .filter { it.optString("url").isNotEmpty() }.map { StoreShot(it.optString("url"), it.optInt("width"), it.optInt("height")) }
    }

    private val screens = LruCache<String, Bitmap>(24)
    /** A screenshot at about 400 px wide, which is plenty for a strip; null when it can't be had. */
    fun screenshot(url: String): Bitmap? {
        screens.get(url)?.let { return it }
        return runCatching {
            val connection = open(url, patient = true)
            val bytes = try { connection.inputStream.use { it.readNBytes(JSON_LIMIT) } } finally { connection.disconnect() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            val options = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((bounds.outWidth / 400).coerceAtLeast(1)) }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()?.also { screens.put(url, it) }
    }

    private val icons = LruCache<String, Bitmap>(128)
    /** Small app icons for the result list; failures just leave the row without one. */
    fun icon(url: String): Bitmap? {
        icons.get(url)?.let { return it }
        return runCatching {
            val connection = open(url, patient = true)
            try { connection.inputStream.use { BitmapFactory.decodeStream(it) } } finally { connection.disconnect() }
        }.getOrNull()?.also { icons.put(url, it) }
    }
}
