# May Launcher (`vn.maylauncher.car`) — Phase 1 MVP

Car Launcher tối ưu cho màn hình Android ô tô **1920×1200 (16:10)**, chip **Qualcomm SDM450 / Android 9 (API 28)** trở lên, kiến trúc mở sẵn cho **OTA (Cloudflare R2/Workers)** và **Phân quyền Bản quyền (Phase 2)**.

## 1. Cách lấy file APK nhanh nhất (Không cần cài Android Studio)
1. Tạo 1 repository mới trên GitHub (chọn **Private** hoặc Public đều được).
2. Giải nén file zip này và đẩy toàn bộ thư mục lên repo đó.
3. Mở tab **Actions** trên GitHub → đợi khoảng 2–3 phút để workflow `Build May Launcher APKs` chạy xong.
4. Vào mục **Artifacts** tải file **`MayLauncher-APKs`** gồm:
   - `MayLauncher-system-platform.apk`: Đã ký sẵn khóa AOSP `platform` công khai + `android.uid.system` (cài trực tiếp lên đầu xe dùng `test-keys` để nhúng app thật vào khung PiP & bật Silent OTA).
   - `MayLauncher-standard.apk`: Bản app thường (dùng cho mọi máy Android hoặc khi đầu xe dùng khóa hãng riêng).

## 2. Cách build trực tiếp trên máy tính (Android Studio)
1. Mở Android Studio → **Open** thư mục `MayLauncher`.
2. Đợi Gradle đồng bộ (dùng JDK 17).
3. Chạy lệnh:
   - Bản thường: `./gradlew assembleStandardDebug`
   - Bản System: `./gradlew assembleSystemDebug` (sau đó ký lại bằng `apksigner` với `platform.pk8` & `platform.x509.pem`).

## 3. Tính năng đã tích hợp sẵn trong bản v1.0.0
- **Bố cục 3 vùng 1920×1200:** Dock trái (giờ, huy hiệu `SYS`/`STD`, Home, Bản đồ, Nhạc, Xe/Mazda Connect, Kho App, Cài đặt) + Khung PiP giữa + Cột Widget phải (Đồng hồ, Lịch Dương + Lịch Âm Việt Nam offline, Tốc độ GPS không cần Google Play Services, Widget điều khiển nhạc `MediaSession`).
- **Khung PiP `EmbeddedAppHost`:** Chạy ứng dụng thật trên `VirtualDisplay` + chuyển tiếp cảm ứng + đổi DPI nhanh (`160 → 320`) + nút Back/Fullscreen riêng.
- **Kho Ứng Dụng:** Chạm để mở, **giữ lâu** để ghim ứng dụng vào khung PiP hoặc gán cho nút Bản đồ / Nhạc / Xe (Mazda Connect) trên Dock.
- **Kiến trúc OTA (`OtaManager`):** Tải APK theo nhánh `system`/`standard`, xác thực `SHA-256`, chặn cài khi xe đang chạy (`speed > 0`), tự động dùng cài ngầm (`PackageInstaller`) nếu có quyền System.
- **Kiến trúc Bản quyền (`LicenseManager`):** Giai đoạn 1 mở 100% tính năng cá nhân (`PERSONAL_UNLOCK_MODE = true`); sẵn `DeviceIdProvider` (SHA-256 chống trùng serial đầu Tàu), `FeatureFlag`, và bộ chống lùi đồng hồ (`detectClockRollback`) cho Giai đoạn 2.

## 4. Thay đổi trong v1.3.0
- **YouTube trong khung:** bỏ phần xoay hình hai lần, giữ đúng tỉ lệ khi kéo, chỉ đổi cỡ một lần sau khi thả tay, không mở lại app khi đổi bố cục.
- **Android 9:** chuyển cảm ứng qua `createInputForwarder` (Android 9 chưa có `InputEvent.setDisplayId`).
- **Nút phóng to:** phóng khung ngay trong launcher, app không rời khung. Giữ lâu để mở app ra màn hình chính.
- **Cài đặt launcher:** `ui/SettingsPanel.kt` (Giao diện, Khung PiP, Hiệu năng, Nút trên Dock, Hệ thống).
- **Kính lỏng:** `ui/glass/LiquidGlass.kt`, không dùng blur thời gian thực.
- **Hiệu năng:** `core/PerfProfile.kt` tự chọn mức theo RAM/số nhân; GitHub Actions build bản `release` thay cho `debug`.

## 5. Thay đổi trong v1.4.0
- Khung app dùng `SurfaceView` thay `TextureView`: video trong khung không còn bắt launcher vẽ lại.
- `ui/ControlCenter.kt`: Wi-Fi, Bluetooth, dữ liệu di động, điểm phát, âm lượng, độ sáng, thông báo.
- `ui/glass/Wallpapers.kt`: 6 hình nền có sẵn và chọn ảnh từ máy; kính mờ lấy từ bản nhoè tính sẵn.
- Tông Sáng/Tối, bộ icon mới, bỏ chữ thừa.

## 6. Thay đổi trong v1.5.0
- Icon dock có màu, khung mỏng hơn, bo góc hình trong khung (`CornerMaskView`).
- `ui/CalendarPopup.kt`: lịch dương kèm âm lịch.
- Giữ nút trong Control Center: chọn Wi-Fi, ghép Bluetooth, dữ liệu, điểm phát, âm lượng từng loại (`ui/ControlPages.kt`).

## 7. Thay đổi trong v1.6.0
- Mở app thẳng vào khung; kho ứng dụng gọn, bỏ ô nền.
- Màn phụ (`ui/Dashboard.kt`): đồng hồ, thời tiết, lịch, nhạc, thông báo, áp suất lốp và widget Android bất kỳ.
- TPMS qua USB CH340 (`telemetry/TpmsHub.kt`). Thời tiết Open-Meteo: bản miễn phí chỉ dùng phi thương mại.

## 8. Thay đổi trong v1.7.0
- Dock tuỳ chỉnh (`ui/DockBar.kt`): nút cộng, kéo đổi chỗ, cuộn; dock đặt bên trái hoặc phía dưới.
- Màn phụ dạng lưới 12x8: kéo thả, đổi cỡ, thêm/gỡ thẻ và widget.
- Khung hẹp tự giảm DPI; tuỳ chọn ép mọi app co giãn.

## 9. Thay đổi trong v1.8.0
- Màn phụ đặt thẻ tự do, bỏ khung, chỉnh màu chữ và cỡ từng thẻ.
- Bảng chọn widget có hình xem trước và ô tìm kiếm (`ui/WidgetPicker.kt`).
- Thêm xe vẽ sẵn, ảnh từ máy, dòng chữ, lối tắt ứng dụng.

## 10. Thay đổi trong v1.9.0
- Cột tiện ích dùng chung bộ thẻ với màn phụ (`Dashboard.Zone.COLUMN`): đổi, thêm, kéo tự do.
- Giờ, ngày, Wi-Fi nằm trên dock hoặc thanh trên cùng (`ui/StatusStrip.kt`).
- Nút trong hộp thoại bố cục dùng kiểu phẳng `Widget.May.Button`.

## 11. Thay đổi trong v1.9.1
- Android 9: nhận ra ứng dụng không hỗ trợ co giãn, báo trong khung và đề nghị bật chế độ ép co giãn thay vì để ứng dụng nhảy ra màn chính.
