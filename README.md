# Vintage Cam

App chụp ảnh Android cho màu kiểu máy ảnh digital CCD đầu những năm 2000 (Canon IXUS / IXY, Sony Cyber-shot).

## Tính năng

- Khung ngắm hiển thị màu vintage realtime. Khung ngắm và ảnh lưu dùng chung một bộ xử lý màu, nên ảnh ra đúng như ảnh thấy.
- 5 tông màu:
  - **IXUS**: vàng ấm ban ngày
  - **FLASH**: flash đêm, tương phản mạnh, góc tối
  - **MEMORY**: hổ phách, phai màu
  - **CYBER**: lạnh, ngả xanh
  - **B&W**: đen trắng
- Ảnh lưu ở 5 MP (2592 px), có hạt noise CCD, highlight hơi "nở" và vignette.
- Date stamp 7 đoạn màu cam ở góc ảnh (bật/tắt bằng nút DATE).
- Flash OFF/AUTO/ON, đổi camera trước/sau, chạm để lấy nét, bấm nút âm lượng để chụp.
- Ảnh được lưu vào `DCIM/VintageCam`.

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
