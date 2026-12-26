# GPS Speed (Android)

Ứng dụng Android hiển thị tốc độ GPS theo đơn vị **km/h**, trạng thái kết nối GPS (**Connected** / **Not connected**), hỗ trợ xoay **dọc (portrait)** và **ngang (landscape)**, có sẵn **cập nhật trực tiếp trong app** qua GitHub Releases, tương thích tốt với **Sony Xperia XZ Premium (Android 8.0 Oreo / API 26)** cũng như Android 7.0–15 (API 24–34).

## Tính năng
- Hiển thị tốc độ GPS lớn, dễ nhìn theo đơn vị **km/h** (đọc trực tiếp từ `LocationManager.GPS_PROVIDER`, không cần Google Play Services).
- Hiển thị trạng thái GPS rõ ràng: **Connected** (xanh lá) khi có tín hiệu GPS mới hoặc **Not connected** (đỏ) khi chưa có quyền, tắt GPS, hoặc mất tín hiệu quá 5 giây.
- Hỗ trợ xoay dọc và ngang mượt mà (`layout/` + `layout-land/`), giữ nguyên trạng thái qua `ViewModel`, kèm nút xoay nhanh trên màn hình.
- **Tự động kiểm tra & nút Cập nhật trong app**: Tự kiểm tra bản mới trên GitHub Releases khi mở app, báo **Có bản mới** ngay trên nút **Cập nhật**, tải và cài đè trực tiếp trong app (ký bằng keystore cố định trên GitHub Actions).
- Giữ màn hình luôn sáng (`FLAG_KEEP_SCREEN_ON`) khi mở app.
- Hiển thị thêm tốc độ tối đa (**MAX** — chạm để reset), độ chính xác (**ACCURACY**), và số vệ tinh (**SATELLITES**).

## Build & Release
- Mỗi khi push lên `main`, GitHub Actions sẽ tự chạy unit test, tăng phiên bản (`v1.0.<run_number>`), ký APK bằng keystore cố định và tạo bản **GitHub Release** mới để app trên điện thoại tự phát hiện và cập nhật.
- Build cục bộ:
  ```bash
  ./gradlew testDebugUnitTest assembleDebug
  ```
