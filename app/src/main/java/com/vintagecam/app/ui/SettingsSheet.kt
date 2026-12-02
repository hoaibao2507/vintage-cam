package com.vintagecam.app.ui

import android.app.DatePickerDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vintagecam.app.settings.AppSettings
import com.vintagecam.app.settings.AspectRatio
import com.vintagecam.app.settings.JpegQuality
import com.vintagecam.app.settings.Resolution
import com.vintagecam.app.settings.SaveLocation
import com.vintagecam.app.settings.SettingsStore
import com.vintagecam.app.settings.ViewfinderMode
import com.vintagecam.app.update.AppUpdater
import com.vintagecam.filter.Preset
import com.vintagecam.filter.StampColor
import com.vintagecam.filter.StampFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = Color(0xF20E0E11),
        contentColor = Silver,
        scrimColor = Color.Black.copy(alpha = 0.5f),
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 40.dp, height = 5.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.25f)),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Cài đặt",
                style = UiLabel.copy(fontSize = 26.sp, fontWeight = FontWeight.Black, color = Color.White),
                modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp),
            )

            Header("Ảnh chụp")
            GlassCard {
                Label("Lưu ảnh vào")
                SegmentedControl(SaveLocation.entries, s.saveTo, { it.label }) { v -> store.update { it.copy(saveTo = v) } }
                Hint(
                    if (s.saveTo == SaveLocation.CAMERA) "Ảnh nằm cùng ảnh chụp bằng camera gốc (DCIM/Camera), hiện ngay trong Thư viện."
                    else "Ảnh nằm trong album VintageCam riêng (DCIM/VintageCam)."
                )
                Gap()
                Label("Độ phân giải")
                SegmentedControl(Resolution.entries, s.resolution, { it.label }) { r -> store.update { it.copy(resolution = r) } }
                Gap()
                Label("Tỉ lệ khung")
                SegmentedControl(AspectRatio.entries, s.ratio, { it.label }) { r -> store.update { it.copy(ratio = r) } }
                Gap()
                Label("Chất lượng JPEG")
                SegmentedControl(JpegQuality.entries, s.jpeg, { it.label }) { q -> store.update { it.copy(jpeg = q) } }
                Hint("Đời cũ: nén mạnh, có vết khối như ảnh thẻ nhớ năm 2004.")
                Gap()
                Label("Độ nét", sharpnessLabel(s.softness))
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
            }

            Header("Hiệu ứng")
            GlassCard {
                SwitchRow("Hạt noise", s.grain, "Nhiễu hạt và đốm màu vùng tối của cảm biến CCD") { v -> store.update { it.copy(grain = v) } }
                SwitchRow("Vignette", s.vignette, "Tối nhẹ bốn góc ảnh") { v -> store.update { it.copy(vignette = v) } }
                SwitchRow("Glow", s.glow, "Vùng sáng loang nhẹ") { v -> store.update { it.copy(glow = v) } }
            }

            Header("Khung ngắm")
            GlassCard {
                SegmentedControl(ViewfinderMode.entries, s.viewfinder, { it.label }) { m -> store.update { it.copy(viewfinder = m) } }
                Hint("Mượt: nét, 30–60 fps. LCD cổ: thô và hơi giật như màn hình máy ảnh 2005.")
                Gap()
                SwitchRow("Lưới bố cục", s.grid) { v -> store.update { it.copy(grid = v) } }
            }

            Header("Date stamp")
            GlassCard {
                SwitchRow("In ngày lên ảnh", s.dateOn) { v -> store.update { it.copy(dateOn = v) } }
                androidx.compose.animation.AnimatedVisibility(s.dateOn) {
                    Column {
                        Gap()
                        val sample = s.customDate ?: LocalDate.now()
                        Label("Định dạng")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StampFormat.entries.forEach { f ->
                                GlassChip(f.format(sample), active = s.stampFormat == f) { store.update { it.copy(stampFormat = f) } }
                            }
                        }
                        Gap()
                        Label("Màu chữ")
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            StampColor.entries.forEach { c -> ColorDot(c, s.stampColor == c) { store.update { it.copy(stampColor = c) } } }
                        }
                        Gap()
                        Label("Ngày in trên ảnh")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        Hint("Ảnh nhập từ thư viện dùng ngày chụp gốc khi chọn Hôm nay.")
                    }
                }
            }

            Header("LUT .cube")
            GlassCard {
                Hint("LUT 3D từ Lightroom, Photoshop, Resolve… Nhấn giữ tông LUT ở màn hình chính để xóa.")
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip("Nhập file .cube", icon = Icons.Rounded.Add, onClick = onImportLut)
                    luts.forEach { p -> GlassChip(p.name, icon = Icons.Rounded.Close) { onDeleteLut(p) } }
                }
            }

            Header("Ứng dụng")
            UpdateCard()

            Text(
                "Ảnh lưu ở ${s.saveTo.relativePath}",
                style = hint(),
                modifier = Modifier.padding(start = 4.dp, top = 4.dp),
            )
        }
    }
}

@Composable
private fun UpdateCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    LaunchedEffect(state) {
        if (state is AppUpdater.State.UpToDate) { delay(4000); AppUpdater.clearMessage() }
    }
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).glass(RoundedCornerShape(14.dp), GlassTone.ACCENT), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.SystemUpdate, null, tint = Amber, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Vintage Cam ${AppUpdater.currentVersion}", style = UiLabel.copy(fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Bold))
                val status = when (val s = state) {
                    AppUpdater.State.Checking -> "Đang kiểm tra…"
                    AppUpdater.State.UpToDate -> "Bạn đang dùng bản mới nhất"
                    is AppUpdater.State.Available -> "Có bản mới ${s.release.versionName}"
                    is AppUpdater.State.NeedsPermission -> "Cần cho phép cài ứng dụng từ Vintage Cam"
                    is AppUpdater.State.Downloading -> "Đang tải… ${(s.progress * 100).roundToInt()}%"
                    is AppUpdater.State.Installing -> "Đang cài, xác nhận trong hộp thoại hệ thống"
                    is AppUpdater.State.Failed -> s.message
                    AppUpdater.State.Idle -> "Tự kiểm tra bản mới mỗi lần mở app"
                }
                Text(status, style = hint())
            }
        }
        Spacer(Modifier.height(12.dp))
        when (val s = state) {
            is AppUpdater.State.Available -> GlassButton("Cập nhật lên ${s.release.versionName}", Modifier.fillMaxWidth()) {
                scope.launch { AppUpdater.install(context, s.release) }
            }
            is AppUpdater.State.Failed -> if (s.release != null) {
                GlassButton("Thử lại", Modifier.fillMaxWidth()) { scope.launch { AppUpdater.install(context, s.release) } }
            } else {
                GlassButton("Kiểm tra cập nhật", Modifier.fillMaxWidth(), accent = false) { scope.launch { AppUpdater.check(context, manual = true) } }
            }
            is AppUpdater.State.NeedsPermission -> GlassButton("Mở cài đặt quyền", Modifier.fillMaxWidth()) {
                runCatching { context.startActivity(AppUpdater.permissionIntent(context)) }
            }
            is AppUpdater.State.Downloading, is AppUpdater.State.Installing, AppUpdater.State.Checking -> Unit
            else -> GlassButton("Kiểm tra cập nhật", Modifier.fillMaxWidth(), accent = false) {
                scope.launch { AppUpdater.check(context, manual = true) }
            }
        }
        Hint("Lần đầu cập nhật, Android sẽ hỏi cho phép Vintage Cam cài ứng dụng. Ảnh và cài đặt được giữ nguyên.")
    }
}

@Composable
private fun ColorDot(c: StampColor, selected: Boolean, onClick: () -> Unit) {
    val color = Color(0xFF000000.toInt() or c.rgb)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .border(2.dp, if (selected) Color.White else Color.Transparent, CircleShape)
                .padding(4.dp)
                .clip(CircleShape)
                .background(color)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Rounded.Check, null, tint = OnLight, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(colorName(c), style = UiCaption.copy(color = if (selected) Color.White else SilverDark))
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text.uppercase(),
        style = UiCaption.copy(fontSize = 11.sp, letterSpacing = 1.2.sp, color = SilverDark, fontWeight = FontWeight.Bold),
        modifier = Modifier.padding(start = 6.dp, top = 10.dp),
    )
}

@Composable
private fun Label(text: String, value: String? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = UiLabel.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White), modifier = Modifier.weight(1f))
        if (value != null) Text(value, style = UiLabel.copy(fontSize = 13.sp, color = Amber))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = hint(), modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Gap() {
    Spacer(Modifier.height(14.dp))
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
