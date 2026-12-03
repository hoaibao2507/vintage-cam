# Vintage Cam

App chụp ảnh Android cho màu kiểu máy ảnh digital CCD đầu những năm 2000 (Canon IXUS / IXY, Sony Cyber-shot).

## Tính năng

**Màu**
- 9 tông màu:
  - **IXUS**: vàng ấm ban ngày
  - **FLASH**: flash đêm, tương phản mạnh, góc tối
  - **MEMORY**: hổ phách, phai màu
  - **CYBER**: lạnh, ngả xanh
  - **FINEPIX**: xanh lá đặc trưng của Fuji
  - **COOLPIX**: trung tính, nét
  - **EASYSHARE**: ấm, rực rỡ
  - **FRESH**: sáng, tươi, hợp chụp người (da sáng, môi hồng, trời không cháy)
  - **B&W**: đen trắng
- Thanh cường độ riêng cho từng tông. Bật/tắt riêng hạt noise, vignette và glow.
- Nhập LUT 3D `.cube` (từ Lightroom, Photoshop, Resolve…) làm tông màu riêng.

**Khung ngắm**
- **Mượt (GPU)**: shader OpenGL ES 3, độ phân giải cao, 30–60 fps.
- **LCD cổ**: 640×480, thô và hơi giật như màn hình máy ảnh cũ.
- Cả hai chế độ dùng chung công thức màu với ảnh lưu.
- Tiết kiệm pin và mát máy:
  - Hiệu ứng glow được tính ở độ phân giải nhỏ rồi làm mờ, giống cách làm với ảnh lưu. GPU làm việc ít hơn khoảng 5 lần so với trước.
  - Khi máy ấm lên hoặc bật Tiết kiệm pin, khung ngắm tự giảm tải: bỏ bước làm nét, render ở độ phân giải thấp hơn. Khi máy rất nóng thì tắt thêm glow trên khung ngắm (ảnh lưu vẫn đủ hiệu ứng). Chế độ LCD cổ giảm từ 20 xuống 12 rồi 8 hình/giây.
  - Mở trình xem ảnh quá 1,5 giây thì camera tạm nghỉ, đóng lại là chạy tiếp và giữ nguyên mức zoom.
- Ảnh lưu khớp màu với khung ngắm: lúc chụp, app lấy một khung hình nhỏ từ luồng xem trước làm mốc rồi chỉnh tông ảnh chụp theo mốc đó trước khi áp màu. Mục đích là bù việc điện thoại xử lý ảnh tĩnh khác ảnh xem trước. Khi bật flash sau thì bỏ qua bước này, vì flash làm ảnh khác hẳn khung xem trước.

**Chụp ảnh**
- Độ phân giải 2 / 5 / 8 / 12 MP.
- Độ nét từ "nét căng" đến "mềm CCD".
- Chất lượng JPEG Cao / Thường / Đời cũ.
- Tỉ lệ 4:3, 3:2, 1:1, 16:9.
- Bù sáng EV ±2.
- Cân bằng trắng: Auto, Nắng, Mây, Đèn vàng, Huỳnh quang. Mẹo: chọn **Nắng** khi chụp trong nhà dưới đèn vàng để có màu hổ phách kiểu máy cũ.
- Zoom 1× / 2× / 4× hoặc chụm hai ngón; chạm để lấy nét.
- Hẹn giờ 3 s / 10 s, chụp liên tiếp ×3 / ×5, lưới bố cục.
- Flash thật cho camera sau. Camera trước dùng flash màn hình (màn hình chớp trắng, độ sáng tối đa).
- Bấm nút âm lượng để chụp.

**Date stamp**
- 4 định dạng: `'26 12 02`, `2026/12/02`, `02.12.2026`, `12 02 '26`.
- 3 màu: cam, vàng, đỏ.
- Chọn ngày hôm nay hoặc tự chọn ngày (ví dụ giả năm 2004).

**Áp màu cho ảnh có sẵn**
- Chọn tối đa 20 ảnh từ Thư viện.
- Ảnh được xử lý với tông màu hiện tại. Date stamp lấy ngày chụp gốc trong EXIF.

**Xem ảnh ngay trong app**
- Chụp xong, ảnh hiện ở ô thumbnail gần như ngay lập tức (bản xem trước nhỏ được áp màu trước), ảnh full lưu ở nền. Vòng xoay hổ phách quanh thumbnail nghĩa là ảnh vẫn đang được lưu.
- Bấm thumbnail để mở trình xem ảnh: vuốt ngang giữa các ảnh đã chụp bằng app, chụm hai ngón hoặc nhấp đúp để phóng to, chạm một lần để ẩn/hiện nút.
- Từ trình xem ảnh: **Chia sẻ**, **Mở trong Thư viện ảnh**, **Xóa** (có hỏi lại trước khi xóa).

**Giao diện**
- Phong cách "Frost": kính mờ glassmorphism, phẳng và mảnh thay cho khối kính dày cũ:
  - Mỗi panel là một lớp kính trong mờ với viền hairline 1px sáng ở cạnh trên, không bóng đổ, không viền nổi.
  - Nền gần đen, một màu nhấn **hổ phách** (màu chữ ngày in trên ảnh CCD) cho trạng thái đang bật hoặc đang chọn.
  - Với khung ngắm GPU, kính **làm mờ thật** phần ảnh phía sau nó (blur nhiều lớp ở độ phân giải nhỏ), không chỉ phủ một lớp tối. Tự tắt khi máy nóng (chế độ tiết kiệm).
- Bố cục gọn, điều khiển nổi trên ảnh:
  - Trên ảnh: một viên kính duy nhất gồm Flash, Hẹn giờ, Chỉnh ảnh, Cài đặt; dưới ảnh là các mốc zoom.
  - **Chỉnh ảnh** mở một panel kính gồm 8 ô: Bù sáng, Độ đậm màu, Tỉ lệ, Cân bằng trắng, In ngày, Chụp liên tiếp, Lưới, Nhập ảnh. Bù sáng và Độ đậm màu mở thêm thanh trượt. Mặc định panel đóng nên khung ngắm thoáng.
  - Dock dưới: vòng chọn tông dạng chữ (tên tông kèm ba chấm màu da/trời/lá), rồi hàng nút chụp.
- Vòng chọn tông màu cuộn vô tận: tông đang chọn nằm giữa, hai bên mờ dần. Vuốt qua là đổi tông ngay (có rung nhẹ mỗi nấc). Chạm tông bên cạnh để xoay tới nó, chạm tông ở giữa để mở thanh độ đậm màu.
- Nút chụp là vòng trắng mảnh quanh lõi trắng, như máy compact; lúc đang chụp lõi co thành ô vuông hổ phách. Khung lấy nét là hình vuông bo góc mảnh.
- Rung nhẹ khi bật/tắt, khung ngắm tối thoáng qua khi chụp.
- Trang Cài đặt chia nhóm, dùng nút chọn dạng segmented và công tắc. Có thêm màu chữ ngày **Trắng ngà**.

**Tự cập nhật**
- Mỗi lần mở app, Vintage Cam kiểm tra bản mới trên GitHub Releases. Có bản mới thì hiện thông báo: bấm **Cập nhật** để tải và cài đè ngay trong app.
- Có thể kiểm tra thủ công ở **Cài đặt → Ứng dụng → Kiểm tra cập nhật**.
- Lần đầu, Android sẽ hỏi cho phép Vintage Cam "cài ứng dụng không rõ nguồn gốc", sau đó xác nhận cài trong hộp thoại hệ thống. Từ Android 12, các lần cập nhật sau thường không cần xác nhận lại.
- Repo phải để **public** thì app mới đọc được Releases.

Ảnh được lưu vào thư mục Camera chính (`DCIM/Camera`) nên hiện ngay trong Thư viện ảnh, cạnh ảnh chụp bằng camera gốc. Muốn tách riêng thì chọn **Cài đặt → Lưu ảnh vào → Album riêng** (`DCIM/VintageCam`).

## Tải APK

Mỗi lần push lên `main`, GitHub Actions sẽ build và tạo một bản **Release** mới kèm file `VintageCam-1.0.N.apk`.

1. Mở tab **Releases** của repo.
2. Tải file `.apk` mới nhất về điện thoại.
3. Mở file để cài. Nếu được hỏi, cho phép trình duyệt hoặc trình quản lý file "Cài đặt ứng dụng không rõ nguồn gốc".

Các bản build đều ký bằng cùng một khóa, nên bản mới cài đè lên bản cũ mà không mất dữ liệu.

Chỉ cần cài tay một lần. Từ bản có tính năng tự cập nhật trở đi, app tự báo khi có bản mới.

## Cấu trúc

| Thư mục | Nội dung |
| --- | --- |
| `filter/` | Bộ xử lý màu viết bằng Kotlin thuần (preset, grain, bloom, vignette, date stamp). Không phụ thuộc Android nên test được trên PC. |
| `app/` | App Android: CameraX (ImageAnalysis cho khung ngắm, ImageCapture để chụp) và giao diện Jetpack Compose. |
| `keystore/vintagecam-dev.jks` | Khóa ký "dev" công khai, chỉ dùng để tự cài lên máy mình. |

## Build trên máy

Cần JDK 17 và Android SDK (platform 35).

```bash
./gradlew :filter:test :app:assembleRelease
```

Để xem trước màu trên ảnh thật: bỏ ảnh `.jpg` vào thư mục `samples/` (thư mục này không được commit), rồi chạy `./gradlew :filter:test`. Kết quả nằm ở `samples/out/contact_sheet.jpg`.

## Ký bằng khóa riêng (tùy chọn)

Thêm 4 repository secret sau, workflow sẽ tự dùng khóa riêng thay cho khóa dev:

- `SIGNING_KEYSTORE_BASE64`
- `SIGNING_STORE_PASSWORD`
- `SIGNING_KEY_ALIAS`
- `SIGNING_KEY_PASSWORD`

Lưu ý: sau khi đổi khóa, phải gỡ bản cũ trước khi cài bản mới.
