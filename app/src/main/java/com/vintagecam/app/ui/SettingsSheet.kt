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
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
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

/**
 * Settings, as a sheet that stops below the status bar. The title and close button stay put while
 * the groups scroll. Short on-off options are chips, not full rows with a switch each.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    s: AppSettings,
    store: SettingsStore,
    luts: List<Preset>,
    lowLightSupported: Boolean,
    bokehSupported: Boolean,
    onImportLut: () -> Unit,
    onDeleteLut: (Preset) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Opens straight to full height: the settings are short enough that a half-open step only gets in the way.
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val close: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        containerColor = Color(0xF20F1115),
        contentColor = Silver,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.28f)),
            )
        },
    ) {
        Column(Modifier.fillMaxWidth().height(screenHeight * 0.86f)) {
            // title and close stay in view while the groups scroll
            Row(
                Modifier.fillMaxWidth().padding(start = 22.dp, end = 16.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Cài đặt",
                    style = UiLabel.copy(fontSize = 22.sp, fontWeight = FontWeight.Light, letterSpacing = 0.5.sp),
                    modifier = Modifier.weight(1f),
                )
                GlassIconButton(Icons.Rounded.Close, "Đóng", size = 36.dp, tone = GlassTone.DARK, onClick = close)
            }

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Header("Ảnh chụp")
                GlassCard {
                    Label("Lưu ảnh vào")
                    SegmentedControl(SaveLocation.entries, s.saveTo, { it.label }) { v -> store.update { it.copy(saveTo = v) } }
                    Hint(
                        if (s.saveTo == SaveLocation.CAMERA) "Cùng chỗ với ảnh camera gốc (DCIM/Camera), hiện ngay trong Thư viện."
                        else "Album VintageCam riêng (DCIM/VintageCam)."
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
                    AnimatedVisibility(s.jpeg == JpegQuality.OLD) {
                        Hint("Nén mạnh, có vết khối như ảnh thẻ nhớ năm 2004.")
                    }
                    Gap()
                    Label("Độ nét", sharpnessLabel(s.softness))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Nét", style = hint())
                        GlassSlider(
                            value = s.softness,
                            onValueChange = { v -> store.update { it.copy(softness = (v * 20).roundToInt() / 20f) } },
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text("Mềm", style = hint())
                    }
                    Hint("Cộng thêm vào độ nét riêng của từng tông: CYBER vốn sắc hơn, MEMORY vốn mềm hơn.", top = 2)
                    Gap()
                    SwitchRow("Look thông minh", s.smart) { v -> store.update { it.copy(smart = v) } }
                    Hint("Tự nhận ra người trong ảnh: giữ da mặt không bị cháy sáng và không làm nét quá tay trên da.")
                }

                Header("Hiệu ứng và khung ngắm")
                GlassCard {
                    Label("Hiệu ứng trên ảnh")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassChip("Hạt noise", active = s.grain) { store.update { it.copy(grain = !it.grain) } }
                        GlassChip("Vignette", active = s.vignette) { store.update { it.copy(vignette = !it.vignette) } }
                        GlassChip("Glow", active = s.glow) { store.update { it.copy(glow = !it.glow) } }
                    }
                    Hint("Hạt: nhiễu cảm biến CCD · Vignette: tối bốn góc · Glow: vùng sáng loang nhẹ.")
                    Gap()
                    Label("Phụ kiện ống kính")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassChip("Mắt cá", active = s.fisheye) { store.update { it.copy(fisheye = !it.fisheye) } }
                        GlassChip("Mờ viền", active = s.edgeBlur) { store.update { it.copy(edgeBlur = !it.edgeBlur) } }
                    }
                    Hint("Mắt cá: ảnh phồng ra từ giữa, đường thẳng cong về phía mép. Mờ viền: giữa nét, mép và góc nhòe như ống kính nhựa.")
                    Gap()
                    Label("Khung ngắm")
                    SegmentedControl(ViewfinderMode.entries, s.viewfinder, { it.label }) { m -> store.update { it.copy(viewfinder = m) } }
                    Hint("Mượt: nét, 30–60 fps. LCD cổ: thô và hơi giật như màn hình máy ảnh 2005.")
                    Gap()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassChip("Lưới bố cục", active = s.grid) { store.update { it.copy(grid = !it.grid) } }
                        if (lowLightSupported) {
                            GlassChip("Chế độ thiếu sáng", active = s.lowLight) { store.update { it.copy(lowLight = !it.lowLight) } }
                        }
                        if (bokehSupported) {
                            GlassChip("Xóa phông", active = s.bokeh) { store.update { it.copy(bokeh = !it.bokeh) } }
                        }
                    }
                    if (lowLightSupported) Hint("Thiếu sáng: máy tự làm sáng khung ngắm khi chụp chỗ tối (Android 15 trở lên).")
                    if (bokehSupported) Hint("Xóa phông: dùng chế độ chân dung của hãng điện thoại để làm mờ hậu cảnh. Chụp chậm hơn; cân bằng trắng tự chọn có thể không áp dụng.")
                }

                Header("Date stamp")
                GlassCard {
                    SwitchRow("In ngày lên ảnh", s.dateOn) { v -> store.update { it.copy(dateOn = v) } }
                    AnimatedVisibility(s.dateOn) {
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
                    Hint("LUT 3D từ Lightroom, Photoshop, Resolve… Chạm vào tên LUT bên dưới để xóa.", top = 0)
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassChip("Nhập file .cube", icon = Icons.Rounded.Add, onClick = onImportLut)
                        luts.forEach { p -> GlassChip(p.name, icon = Icons.Rounded.Close) { onDeleteLut(p) } }
                    }
                }

                Header("Ứng dụng")
                UpdateCard()
            }
        }
    }
}

/** Version and update in one row: the action sits at the right, the status under the version. */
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
                Text("Vintage Cam ${AppUpdater.currentVersion}", style = UiLabel.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"))
                val status = when (val s = state) {
                    AppUpdater.State.Checking -> "Đang kiểm tra…"
                    AppUpdater.State.UpToDate -> "Bạn đang dùng bản mới nhất"
                    is AppUpdater.State.Available -> "Có bản mới ${s.release.versionName}"
                    is AppUpdater.State.NeedsPermission -> "Cần cho phép cài ứng dụng từ Vintage Cam"
                    is AppUpdater.State.Downloading -> "Đang tải… ${(s.progress * 100).roundToInt()}%"
                    is AppUpdater.State.Installing -> "Đang cài, xác nhận trong hộp thoại hệ thống"
                    is AppUpdater.State.Failed -> s.message
                    AppUpdater.State.Idle -> "Tự kiểm tra mỗi lần mở app"
                }
                Text(status, style = hint())
            }
            Spacer(Modifier.width(8.dp))
            when (val s = state) {
                is AppUpdater.State.Available -> GlassButton("Cập nhật") {
                    scope.launch { AppUpdater.install(context, s.release) }
                }
                is AppUpdater.State.Failed -> if (s.release != null) {
                    GlassButton("Thử lại") { scope.launch { AppUpdater.install(context, s.release) } }
                } else {
                    GlassButton("Kiểm tra", accent = false) { scope.launch { AppUpdater.check(context, manual = true) } }
                }
                is AppUpdater.State.NeedsPermission -> GlassButton("Mở") {
                    runCatching { context.startActivity(AppUpdater.permissionIntent(context)) }
                }
                is AppUpdater.State.Downloading, is AppUpdater.State.Installing, AppUpdater.State.Checking -> Unit
                else -> GlassButton("Kiểm tra", accent = false) {
                    scope.launch { AppUpdater.check(context, manual = true) }
                }
            }
        }
        if (state is AppUpdater.State.Available || state is AppUpdater.State.NeedsPermission) {
            Hint("Lần đầu cập nhật, Android sẽ hỏi cho phép Vintage Cam cài ứng dụng. Ảnh và cài đặt được giữ nguyên.")
        }
    }
}

@Composable
private fun ColorDot(c: StampColor, selected: Boolean, onClick: () -> Unit) {
    val color = Color(0xFF000000.toInt() or c.rgb)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .border(2.dp, if (selected) Accent else BorderSubtle, CircleShape)
                .padding(4.dp)
                .clip(CircleShape)
                .background(color)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Rounded.Check, null, tint = OnLight, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(colorName(c), style = UiCaption.copy(color = if (selected) TextPrimary else TextSecondary))
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text.uppercase(),
        style = UiCaption.copy(fontSize = 11.sp, letterSpacing = 1.6.sp, color = SilverDark, fontWeight = FontWeight.Medium),
        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 2.dp),
    )
}

@Composable
private fun Label(text: String, value: String? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = UiLabel.copy(fontSize = 14.sp), modifier = Modifier.weight(1f))
        if (value != null) Text(value, style = Spec.copy(fontSize = 13.sp, color = Accent))
    }
}

@Composable
private fun Hint(text: String, top: Int = 8) {
    Text(text, style = hint(), modifier = Modifier.padding(top = top.dp))
}

@Composable
private fun Gap() {
    Spacer(Modifier.height(16.dp))
}

private fun hint() = UiLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.Normal, color = SilverDark)

private fun colorName(c: StampColor) = when (c) {
    StampColor.ORANGE -> "Cam"
    StampColor.YELLOW -> "Vàng"
    StampColor.RED -> "Đỏ"
    StampColor.IVORY -> "Trắng ngà"
}

private fun sharpnessLabel(s: Float) = when {
    s < 0.3f -> "nét căng"
    s < 0.5f -> "tự nhiên"
    s < 0.75f -> "mềm CCD"
    else -> "rất mềm"
}
