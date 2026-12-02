# Vintage Cam

App chụp ảnh Android cho màu kiểu máy ảnh digital CCD đầu những năm 2000 (Canon IXUS / IXY, Sony Cyber-shot).

## Tính năng

**Màu**
- 8 tông màu:
  - **IXUS**: vàng ấm ban ngày
  - **FLASH**: flash đêm, tương phản mạnh, góc tối
  - **MEMORY**: hổ phách, phai màu
  - **CYBER**: lạnh, ngả xanh
  - **FINEPIX**: xanh lá đặc trưng của Fuji
  - **COOLPIX**: trung tính, nét
  - **EASYSHARE**: ấm, rực rỡ
  - **B&W**: đen trắng
- Thanh cường độ riêng cho từng tông. Bật/tắt riêng hạt noise, vignette và glow.
- Nhập LUT 3D `.cube` (từ Lightroom, Photoshop, Resolve…) làm tông màu riêng.

**Khung ngắm**
- **Mượt (GPU)**: shader OpenGL ES 3, độ phân giải cao, 30–60 fps.
- **LCD cổ**: 640×480, thô và hơi giật như màn hình máy ảnh cũ.
- Cả hai chế độ dùng chung công thức màu với ảnh lưu.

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

**Giao diện**
- Phong cách liquid glass: các nút kính trong suốt nổi trên khung ngắm bo góc.

Ảnh được lưu vào `DCIM/VintageCam`.

## Tải APK

Mỗi lần push lên `main`, GitHub Actions sẽ build và tạo một bản **Release** mới kèm file `VintageCam-1.0.N.apk`.

1. Mở tab **Releases** của repo.
2. Tải file `.apk` mới nhất về điện thoại.
3. Mở file để cài. Nếu được hỏi, cho phép trình duyệt hoặc trình quản lý file "Cài đặt ứng dụng không rõ nguồn gốc".

Các bản build đều ký bằng cùng một khóa, nên bản mới cài đè lên bản cũ mà không mất dữ liệu.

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
