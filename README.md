# GPS Speed (Android)

Ứng dụng Android hiển thị tốc độ GPS theo đơn vị **km/h**, trạng thái kết nối GPS (**Connected** / **Not connected**), hỗ trợ xoay **dọc (portrait)** và **ngang (landscape)**, tương thích tốt với **Sony Xperia XZ Premium (Android 8.0 Oreo / API 26)** cũng như các thiết bị Android 7.0+ (API 24–35).

## Tính năng
- Hiển thị tốc độ GPS lớn, dễ nhìn theo đơn vị **km/h** (chuyển đổi trực tiếp từ `LocationManager.GPS_PROVIDER`, không cần Google Play Services).
- Hiển thị trạng thái GPS rõ ràng: **Connected** (xanh lá) khi có tín hiệu GPS mới hoặc **Not connected** (đỏ) khi chưa có quyền, tắt GPS, hoặc mất tín hiệu quá 5 giây.
- Hỗ trợ xoay dọc và ngang mượt mà (`layout/` + `layout-land/`), giữ nguyên trạng thái qua `ViewModel`, kèm nút xoay nhanh trên màn hình.
- Giữ màn hình luôn sáng (`FLAG_KEEP_SCREEN_ON`) khi mở app.
- Hiển thị thêm tốc độ tối đa (**MAX** — chạm để reset), độ chính xác (**ACCURACY**), và số vệ tinh (**SATELLITES**).

## Build & Test

```bash
./gradlew testDebugUnitTest assembleDebug
```

File APK debug được tạo tại:
`app/build/outputs/apk/debug/app-debug.apk`
