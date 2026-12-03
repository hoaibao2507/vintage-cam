package com.vintagecam.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.vintagecam.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Self-update from the GitHub Releases that CI publishes on every push to main.
 *
 * Android never lets a sideloaded app replace itself silently the first time: the user confirms
 * once in the system dialog (and allows "install unknown apps" for Vintage Cam once). From then on
 * the app is the installer of record, so on Android 12+ later updates usually go through without
 * the extra confirmation.
 */
object AppUpdater {

    data class Release(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val size: Long,
        val notes: String,
        /** Hex SHA-256 of the APK, from version.json; null for older releases (then not checked). */
        val sha256: String? = null,
    )

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        /** The user must allow "install unknown apps" for Vintage Cam before we can install. */
        data class NeedsPermission(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data class Installing(val release: Release) : State
        data class Failed(val message: String, val release: Release? = null) : State
    }

    private const val TAG = "AppUpdater"
    private const val PREFS = "updater"
    private const val KEY_SKIPPED = "skipped"
    private const val ACTION_STATUS = "com.vintagecam.app.UPDATE_STATUS"

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    /**
     * Looks for a newer release. [manual] = the user pressed "check": show "up to date" and
     * ignore a version they previously dismissed.
     */
    suspend fun check(context: Context, manual: Boolean) {
        val busy = _state.value
        if (busy is State.Checking || busy is State.Downloading || busy is State.Installing) return
        if (BuildConfig.GITHUB_REPO.isBlank()) return
        _state.value = State.Checking
        _state.value = try {
            val latest = withContext(Dispatchers.IO) { fetchLatest() }
            val skipped = prefs(context).getInt(KEY_SKIPPED, 0)
            when {
                latest == null || latest.versionCode <= BuildConfig.VERSION_CODE ->
                    if (manual) State.UpToDate else State.Idle
                !manual && latest.versionCode == skipped -> State.Idle
                else -> State.Available(latest)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "update check failed", t)
            if (manual) State.Failed("Không kiểm tra được bản mới (${t.message ?: "lỗi mạng"}). Thử lại sau ít phút.") else State.Idle
        }
    }

    /** "Để sau": hide the banner for this version until the user checks manually. */
    fun dismiss(context: Context) {
        val s = _state.value
        val release = when (s) {
            is State.Available -> s.release
            is State.NeedsPermission -> s.release
            is State.Failed -> s.release
            else -> null
        }
        release?.let { prefs(context).edit().putInt(KEY_SKIPPED, it.versionCode).apply() }
        _state.value = State.Idle
    }

    fun clearMessage() {
        val s = _state.value
        if (s is State.UpToDate || (s is State.Failed && s.release == null)) _state.value = State.Idle
    }

    /** Downloads the APK into a PackageInstaller session and hands it to the system installer. */
    suspend fun install(context: Context, release: Release) {
        val app = context.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            _state.value = State.NeedsPermission(release)
            return
        }
        _state.value = State.Downloading(release, 0f)
        try {
            withContext(Dispatchers.IO) { downloadAndCommit(app, release) }
            _state.value = State.Installing(release)
        } catch (t: Throwable) {
            Log.e(TAG, "update failed", t)
            _state.value = State.Failed("Tải bản cập nhật thất bại: ${t.message ?: "lỗi mạng"}", release)
        }
    }

    /** Opens the system page where the user allows Vintage Cam to install updates. */
    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Call when the app comes back to the foreground: continue if the permission was just granted. */
    suspend fun onResume(context: Context) {
        val s = _state.value
        if (s is State.NeedsPermission && context.packageManager.canRequestPackageInstalls()) {
            install(context, s.release)
        }
    }

    // ── internals ────────────────────────────────────────────────────────

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "VintageCam-Updater")
        }

    /**
     * Finds the newest release without relying on api.github.com, whose anonymous limit
     * (60 requests/hour per IP, shared by everyone behind the same Wi-Fi or carrier NAT) made
     * the check fail. Tries, in order:
     * 1. `version.json` attached to the latest release (plain release download, no API limit);
     * 2. the `releases/latest` web redirect, whose target names the tag `build-N`;
     * 3. the REST API, as a last resort.
     */
    private fun fetchLatest(): Release? {
        val errors = mutableListOf<String>()
        val sources = listOf<() -> Release?>({ fromVersionJson() }, { fromLatestRedirect() }, { fromApi() })
        for (source in sources) {
            try {
                return source() ?: continue
            } catch (t: Throwable) {
                Log.w(TAG, "update source failed", t)
                errors += t.message ?: t.javaClass.simpleName
            }
        }
        if (errors.isNotEmpty()) throw IllegalStateException(errors.last())
        return null
    }

    private val repo get() = BuildConfig.GITHUB_REPO

    /** CI names the APK of build N "VintageCam-1.0.N.apk" and tags the release "build-N". */
    private fun releaseFor(code: Int, notes: String = "", size: Long = -1L) = Release(
        versionCode = code,
        versionName = "1.0.$code",
        apkUrl = "https://github.com/$repo/releases/download/build-$code/VintageCam-1.0.$code.apk",
        size = size,
        notes = notes,
    )

    private fun fromVersionJson(): Release? {
        val conn = open("https://github.com/$repo/releases/latest/download/version.json")
        try {
            val code = conn.responseCode
            if (code == 404) return null // older releases have no version.json
            if (code != 200) error("HTTP $code")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val versionCode = json.optInt("versionCode", -1).takeIf { it > 0 } ?: return null
            val apk = json.optString("apk").takeIf { it.isNotBlank() }
            val sha = normalizeSha256(json.optString("sha256"))
            return releaseFor(versionCode, json.optString("notes").trim()).let { r ->
                val withHash = r.copy(sha256 = sha)
                if (apk == null) withHash
                else withHash.copy(apkUrl = "https://github.com/$repo/releases/download/build-$versionCode/$apk")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun fromLatestRedirect(): Release? {
        val conn = open("https://github.com/$repo/releases/latest").apply { instanceFollowRedirects = false }
        try {
            val code = conn.responseCode
            if (code !in 300..399) error("HTTP $code")
            val location = conn.getHeaderField("Location") ?: return null
            val n = Regex("""/tag/build-(\d+)""").find(location)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return releaseFor(n)
        } finally {
            conn.disconnect()
        }
    }

    private fun fromApi(): Release? {
        val conn = open("https://api.github.com/repos/$repo/releases/latest")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")
            // CI tags releases "build-<run number>"; the run number is also the versionCode.
            val code = versionCodeOfTag(tag) ?: return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                    return Release(
                        versionCode = code,
                        versionName = "1.0.$code",
                        apkUrl = a.getString("browser_download_url"),
                        size = a.optLong("size", -1L),
                        notes = json.optString("body").trim(),
                    )
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** CI tags releases "build-<run number>": the trailing number, which is also the versionCode. */
    internal fun versionCodeOfTag(tag: String): Int? =
        Regex("""(\d+)\s*$""").find(tag)?.groupValues?.get(1)?.toIntOrNull()

    /** [raw] as 64 lowercase hex digits, or null if it is not a SHA-256 (then nothing is checked). */
    internal fun normalizeSha256(raw: String?): String? =
        raw?.trim()?.lowercase()?.takeIf { s -> s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' } }

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun downloadAndCommit(context: Context, release: Release) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (release.size > 0) setSize(release.size)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                val conn = open(release.apkUrl)
                try {
                    if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.size
                    val digest = MessageDigest.getInstance("SHA-256")
                    conn.inputStream.use { input ->
                        session.openWrite("base.apk", 0, total).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastReported = 0f
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val p = (done.toFloat() / total).coerceIn(0f, 1f)
                                    if (p - lastReported >= 0.01f) {
                                        lastReported = p
                                        _state.value = State.Downloading(release, p)
                                    }
                                }
                            }
                            session.fsync(out)
                        }
                    }
                    // Refuse a file that is not the one CI published (the session is abandoned below).
                    val expected = release.sha256
                    if (expected != null) {
                        val actual = hex(digest.digest())
                        check(actual == expected) { "APK không khớp mã kiểm tra SHA-256" }
                    }
                } finally {
                    conn.disconnect()
                }
                val intent = Intent(context, UpdateReceiver::class.java).setAction(ACTION_STATUS)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (t: Throwable) {
            runCatching { installer.abandonSession(sessionId) }
            throw t
        }
    }

    internal fun onInstallStatus(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }.onFailure {
                        _state.value = State.Failed("Không mở được trình cài đặt: ${it.message}")
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // the process is replaced by the new version
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                val s = _state.value
                _state.value = if (s is State.Installing) State.Available(s.release) else State.Idle
            }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val s = _state.value
                _state.value = State.Failed(
                    "Cài bản mới thất bại" + (msg?.let { ": $it" } ?: ""),
                    (s as? State.Installing)?.release,
                )
            }
        }
    }
}

/** Receives the result of the PackageInstaller session. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AppUpdater.onInstallStatus(context, intent)
    }
}
