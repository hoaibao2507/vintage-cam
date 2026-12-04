package com.vintagecam.app.settings

import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import androidx.camera.core.ImageCapture
import com.vintagecam.filter.Look
import com.vintagecam.filter.Preset
import com.vintagecam.filter.Presets
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.StampFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

enum class ViewfinderMode(val label: String) { SMOOTH("Mượt (GPU)"), LCD("LCD cổ") }

enum class Resolution(val label: String, val longSide: Int) {
    MP2("2M", 1600), MP5("5M", 2592), MP8("8M", 3264), MP12("12M", 4000)
}

enum class JpegQuality(val label: String, val value: Int) {
    HIGH("Cao", 95), NORMAL("Thường", 85), OLD("Đời cũ", 55)
}

enum class AspectRatio(val label: String, val long: Int, val short: Int) {
    R4_3("4:3", 4, 3), R3_2("3:2", 3, 2), R1_1("1:1", 1, 1), R16_9("16:9", 16, 9);

    /** width / height of the viewfinder in the portrait UI. */
    val portrait: Float get() = short.toFloat() / long
}

/** Where photos are written. CAMERA puts them next to the phone camera's own shots. */
enum class SaveLocation(val label: String, val relativePath: String) {
    CAMERA("Thư viện chính", "DCIM/Camera"),
    ALBUM("Album riêng", "DCIM/VintageCam"),
}

enum class WhiteBalance(val label: String, val awbMode: Int) {
    AUTO("WB Auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Nắng", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Mây", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    TUNGSTEN("Đèn vàng", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("Huỳnh quang", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
}

data class AppSettings(
    val presetId: String = Presets.IXUS.id,
    val intensities: Map<String, Float> = emptyMap(),
    val grain: Boolean = true,
    val vignette: Boolean = true,
    val glow: Boolean = true,
    val softness: Float = Look.DEFAULT_SOFTNESS,
    val viewfinder: ViewfinderMode = ViewfinderMode.SMOOTH,
    val resolution: Resolution = Resolution.MP5,
    val jpeg: JpegQuality = JpegQuality.HIGH,
    val ratio: AspectRatio = AspectRatio.R4_3,
    val grid: Boolean = false,
    val dateOn: Boolean = true,
    val stampFormat: StampFormat = StampFormat.SHORT,
    val stampColor: StampColor = StampColor.ORANGE,
    /** null = today's date. */
    val customDate: LocalDate? = null,
    val flash: Int = ImageCapture.FLASH_MODE_OFF,
    /** Self-timer in seconds: 0, 3 or 10. */
    val timer: Int = 0,
    /** Photos per shutter press: 1, 3 or 5. */
    val burst: Int = 1,
    val wb: WhiteBalance = WhiteBalance.AUTO,
    /** Exposure compensation in EV, -2..+2. */
    val ev: Float = 0f,
    val saveTo: SaveLocation = SaveLocation.CAMERA,
    /** Brighter viewfinder in the dark, on phones whose camera offers it (Android 15+). */
    val lowLight: Boolean = false,
    /** The phone maker's portrait (background blur) mode, on phones that offer it to apps. */
    val bokeh: Boolean = false,
    /** Smart look ([Look.smart]): adapts each photo to the faces in it. */
    val smart: Boolean = true,
    /** Fisheye converter accessory ([Look.fisheye]). */
    val fisheye: Boolean = true,
    /** Edge blur accessory ([Look.edgeBlur]). */
    val edgeBlur: Boolean = true,
) {
    fun intensityFor(id: String): Float = intensities[id] ?: 1f

    fun look(preset: Preset) = Look(
        preset = preset,
        intensity = intensityFor(preset.id),
        grain = grain,
        vignette = vignette,
        glow = glow,
        softness = softness,
        smart = smart,
        fisheye = fisheye,
        edgeBlur = edgeBlur,
    )
}

/** SharedPreferences-backed settings exposed as a StateFlow. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("vintagecam", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state

    // Slider drags fire many updates per second: write to disk once they settle.
    private val handler = Handler(Looper.getMainLooper())
    private val saveTask = Runnable { save(_state.value) }

    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(_state.value)
        if (next == _state.value) return
        _state.value = next
        handler.removeCallbacks(saveTask)
        handler.postDelayed(saveTask, 300)
    }

    /** Writes any pending change immediately (call when the app goes to the background). */
    fun flush() {
        if (handler.hasCallbacks(saveTask)) {
            handler.removeCallbacks(saveTask)
            save(_state.value)
        }
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        val intensities = prefs.all
            .filterKeys { it.startsWith(INTENSITY) }
            .mapNotNull { (k, v) -> (v as? Float)?.let { k.removePrefix(INTENSITY) to it } }
            .toMap()
        return AppSettings(
            presetId = prefs.getString("preset", d.presetId) ?: d.presetId,
            intensities = intensities,
            grain = prefs.getBoolean("grain", d.grain),
            vignette = prefs.getBoolean("vignette", d.vignette),
            glow = prefs.getBoolean("glow", d.glow),
            softness = prefs.getFloat("softness", d.softness),
            viewfinder = enumOr("viewfinder", d.viewfinder),
            resolution = enumOr("resolution", d.resolution),
            jpeg = enumOr("jpeg", d.jpeg),
            ratio = enumOr("ratio", d.ratio),
            grid = prefs.getBoolean("grid", d.grid),
            dateOn = prefs.getBoolean("date", d.dateOn),
            stampFormat = enumOr("stampFormat", d.stampFormat),
            stampColor = enumOr("stampColor", d.stampColor),
            customDate = prefs.getString("customDate", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            flash = prefs.getInt("flash", d.flash),
            timer = prefs.getInt("timer", d.timer),
            burst = prefs.getInt("burst", d.burst),
            wb = enumOr("wb", d.wb),
            ev = prefs.getFloat("ev", d.ev),
            saveTo = enumOr("saveTo", d.saveTo),
            lowLight = prefs.getBoolean("lowLight", d.lowLight),
            bokeh = prefs.getBoolean("bokeh", d.bokeh),
            smart = prefs.getBoolean("smart", d.smart),
            fisheye = prefs.getBoolean("fisheye", d.fisheye),
            edgeBlur = prefs.getBoolean("edgeBlur", d.edgeBlur),
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit().apply {
            putString("preset", s.presetId)
            prefs.all.keys.filter { it.startsWith(INTENSITY) }.forEach { remove(it) }
            s.intensities.forEach { (id, v) -> putFloat(INTENSITY + id, v) }
            putBoolean("grain", s.grain)
            putBoolean("vignette", s.vignette)
            putBoolean("glow", s.glow)
            putFloat("softness", s.softness)
            putString("viewfinder", s.viewfinder.name)
            putString("resolution", s.resolution.name)
            putString("jpeg", s.jpeg.name)
            putString("ratio", s.ratio.name)
            putBoolean("grid", s.grid)
            putBoolean("date", s.dateOn)
            putString("stampFormat", s.stampFormat.name)
            putString("stampColor", s.stampColor.name)
            if (s.customDate != null) putString("customDate", s.customDate.toString()) else remove("customDate")
            putInt("flash", s.flash)
            putInt("timer", s.timer)
            putInt("burst", s.burst)
            putString("wb", s.wb.name)
            putFloat("ev", s.ev)
            putString("saveTo", s.saveTo.name)
            putBoolean("lowLight", s.lowLight)
            putBoolean("bokeh", s.bokeh)
            putBoolean("smart", s.smart)
            putBoolean("fisheye", s.fisheye)
            putBoolean("edgeBlur", s.edgeBlur)
        }.apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(key: String, default: E): E =
        prefs.getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    private companion object {
        const val INTENSITY = "intensity_"
    }
}
