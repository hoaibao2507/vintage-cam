package com.vintagecam.app.camera

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.vintagecam.filter.Lut3D
import com.vintagecam.filter.Preset
import com.vintagecam.filter.Presets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

/** Imported `.cube` LUTs, copied into app storage and exposed as extra presets. */
class LutStore(private val context: Context) {

    private val dir = File(context.filesDir, "luts").apply { mkdirs() }
    private val _presets = MutableStateFlow<List<Preset>>(emptyList())
    val presets: StateFlow<List<Preset>> = _presets

    suspend fun load() = withContext(Dispatchers.IO) {
        _presets.value = dir.listFiles { f -> f.extension.equals("cube", ignoreCase = true) }
            .orEmpty()
            .sortedBy { it.name.lowercase() }
            .mapNotNull { f -> runCatching { toPreset(f, Lut3D.parseCube(f.readText())) }.getOrNull() }
    }

    /** Copies and validates a .cube file. Throws with a readable message if it is not a usable LUT. */
    suspend fun import(uri: Uri): Preset = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val display = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "LUT.cube"
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalArgumentException("Không đọc được file")
        require(bytes.size <= 40 * 1024 * 1024) { "File quá lớn" }
        val lut = Lut3D.parseCube(String(bytes, Charsets.UTF_8))

        val base = display.substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_-]+"), "_")
            .trim('_')
            .ifEmpty { "LUT" }
            .take(40)
        var file = File(dir, "$base.cube")
        var n = 2
        while (file.exists()) file = File(dir, "${base}_${n++}.cube")
        file.writeBytes(bytes)

        val preset = toPreset(file, lut)
        _presets.update { (it + preset).sortedBy { p -> p.name } }
        preset
    }

    fun delete(preset: Preset) {
        File(dir, preset.id.removePrefix(PREFIX) + ".cube").delete()
        _presets.update { list -> list.filterNot { it.id == preset.id } }
    }

    private fun toPreset(file: File, lut: Lut3D): Preset {
        val stem = file.nameWithoutExtension
        return Presets.fromLut(PREFIX + stem, stem.replace('_', ' ').uppercase().take(14), lut)
    }

    companion object {
        const val PREFIX = "lut:"
    }
}
