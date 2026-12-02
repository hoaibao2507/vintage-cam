package com.vintagecam.app.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vintagecam.app.BuildConfig
import com.vintagecam.app.settings.AppSettings
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.JpegQuality
import com.vintagecam.app.settings.Resolution
import com.vintagecam.app.settings.SettingsStore
import com.vintagecam.app.settings.ViewfinderMode
import com.vintagecam.filter.Preset
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.StampFormat
import java.time.LocalDate
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    s: AppSettings,
    store: SettingsStore,
    luts: List<Preset>,
    onImportLut: () -> Unit,
    onDeleteLut: (Preset) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xF2111113),
        contentColor = Silver,
        scrimColor = Color.Black.copy(alpha = 0.45f),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Cài đặt",
                style = UiLabel.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White),
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
            )

            GlassCard {
                Section("Khung ngắm", "Mượt: nét, 30–60 fps. LCD cổ: thô và hơi giật như màn hình máy ảnh 2005.") {
                    ViewfinderMode.entries.forEach { m ->
                        GlassChip(m.label, active = s.viewfinder == m) { store.update { it.copy(viewfinder = m) } }
                    }
                }
            }

            GlassCard {
                Section("Độ phân giải") {
                    Resolution.entries.forEach { r ->
                        GlassChip(r.label, active = s.resolution == r) { store.update { it.copy(resolution = r) } }
                    }
                }
                Divider()
                Title("Độ nét · ${sharpnessLabel(s.softness)}")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Nét", style = hint())
                    Slider(
                        value = s.softness,
                        onValueChange = { v -> store.update { it.copy(softness = (v * 20).roundToInt() / 20f) } },
                        valueRange = 0f..1f,
                        colors = sliderColors(),
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                    )
                    Text("Mềm", style = hint())
                }
                Divider()
                Section("Chất lượng JPEG", "Đời cũ: nén mạnh, có vết khối như ảnh thẻ nhớ năm 2004.") {
                    JpegQuality.entries.forEach { q ->
                        GlassChip(q.label, active = s.jpeg == q) { store.update { it.copy(jpeg = q) } }
                    }
                }
            }

            GlassCard {
                Section("Hiệu ứng") {
                    GlassChip("Hạt noise", active = s.grain) { store.update { it.copy(grain = !it.grain) } }
                    GlassChip("Vignette", active = s.vignette) { store.update { it.copy(vignette = !it.vignette) } }
                    GlassChip("Glow", active = s.glow) { store.update { it.copy(glow = !it.glow) } }
                }
                Divider()
                Section("Tỉ lệ khung") {
                    AspectRatio.entries.forEach { r ->
                        GlassChip(r.label, active = s.ratio == r) { store.update { it.copy(ratio = r) } }
                    }
                }
                Divider()
                Section("Lưới bố cục") {
                    GlassChip("Bật", active = s.grid) { store.update { it.copy(grid = true) } }
                    GlassChip("Tắt", active = !s.grid) { store.update { it.copy(grid = false) } }
                }
            }

            GlassCard {
                Section("Date stamp") {
                    GlassChip("Bật", active = s.dateOn) { store.update { it.copy(dateOn = true) } }
                    GlassChip("Tắt", active = !s.dateOn) { store.update { it.copy(dateOn = false) } }
                }
                Divider()
                val sample = s.customDate ?: LocalDate.now()
                Section("Định dạng") {
                    StampFormat.entries.forEach { f ->
                        GlassChip(f.format(sample), active = s.stampFormat == f) { store.update { it.copy(stampFormat = f) } }
                    }
                }
                Divider()
                Section("Màu chữ") {
                    StampColor.entries.forEach { c ->
                        GlassChip(
                            colorName(c),
                            active = s.stampColor == c,
                            swatch = Color(0xFF000000.toInt() or c.rgb),
                        ) { store.update { it.copy(stampColor = c) } }
                    }
                }
                Divider()
                Section("Ngày in trên ảnh", "Ảnh nhập từ thư viện dùng ngày chụp gốc khi chọn Hôm nay.") {
                    GlassChip("Hôm nay", active = s.customDate == null) { store.update { it.copy(customDate = null) } }
                    GlassChip(
                        s.customDate?.let { "Tự chọn: ${StampFormat.DOTS.format(it)}" } ?: "Tự chọn…",
                        active = s.customDate != null,
                    ) {
                        val d = s.customDate ?: LocalDate.now()
                        DatePickerDialog(
                            context,
                            { _, y, m, day -> store.update { it.copy(customDate = LocalDate.of(y, m + 1, day)) } },
                            d.year, d.monthValue - 1, d.dayOfMonth,
                        ).show()
                    }
                }
            }

            GlassCard {
                Section("LUT .cube", "LUT 3D từ Lightroom, Photoshop, Resolve… Nhấn giữ tông LUT ở màn hình chính để xóa.") {
                    GlassChip("Nhập file .cube", icon = Icons.Rounded.Add, onClick = onImportLut)
                    luts.forEach { p -> GlassChip(p.name, icon = Icons.Rounded.Close) { onDeleteLut(p) } }
                }
            }

            Text(
                "Vintage Cam ${BuildConfig.VERSION_NAME} · ảnh lưu ở DCIM/VintageCam",
                style = hint(),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Section(title: String, hint: String? = null, content: @Composable () -> Unit) {
    Title(title)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
    if (hint != null) {
        Spacer(Modifier.height(6.dp))
        Text(hint, style = hint())
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text,
        style = UiLabel.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
    )
}

@Composable
private fun Divider() {
    Spacer(Modifier.height(10.dp))
}

private fun hint() = UiLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.Normal, color = SilverDark)

private fun colorName(c: StampColor) = when (c) {
    StampColor.ORANGE -> "Cam"
    StampColor.YELLOW -> "Vàng"
    StampColor.RED -> "Đỏ"
}

private fun sharpnessLabel(s: Float) = when {
    s < 0.3f -> "nét căng"
    s < 0.5f -> "tự nhiên"
    s < 0.75f -> "mềm CCD"
    else -> "rất mềm"
}
