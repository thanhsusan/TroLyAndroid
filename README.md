# ASIS Trợ Lý AI Gia Đình (`thanhsusan/TroLyAndroid`)

Trợ lý AI tiếng Việt chạy nền trên Android (bong bóng nổi, giọng nói STT/TTS + Gemini API, nhận diện khuôn mặt cục bộ MobileFaceNet + sổ nhớ SQLite theo từng thành viên, kiểm soát thời gian chơi cho trẻ em, báo cáo & điều khiển hai chiều qua Telegram Bot, cấu hình từ xa & tự cập nhật APK 1 chạm qua GitHub).

---

## 1. Quản lý toàn bộ dự án trên tài khoản GitHub `thanhsusan`

Thư mục `D:\Workspaces\AI_ASIS` là nơi làm việc chính gồm 3 dự án tách biệt hoàn toàn trên GitHub (không trùng lặp lịch sử Git):

| Dự án | Thư mục cục bộ | Kho GitHub | Chức năng cập nhật |
|---|---|---|---|
| **ASIS Trợ Lý (Android)** | `D:\Workspaces\AI_ASIS\` | `thanhsusan/TroLyAndroid` | `remote/config.json` + `remote/version.json` + APK 1 chạm |
| **Lịch Gia Đình Widget (Android)** | `D:\Workspaces\AI_ASIS\LichGiaDinhWidget\` | `thanhsusan/LichGiaDinhWidget` | `remote/config.json` + `remote/version.json` + APK 1 chạm |
| **Lịch Gia Đình (iOS)** | `D:\Workspaces\AI_ASIS\LichGiaDinh-iOS\` | `thanhsusan/LichGiaDinh-iOS` | GitHub Actions đóng gói `.ipa` + Release `ios-v*` |

Kiểm tra nhanh trạng thái cả 3 dự án bất kỳ lúc nào bằng lệnh:
```powershell
.\scripts\manage_projects.ps1
```

---

## 2. Sửa cấu hình từ xa (*KHÔNG cần build lại APK*)

Chỉ cần sửa trực tiếp file [`remote/config.json`](remote/config.json) trên GitHub (hoặc chỉnh cục bộ rồi `git push`), sau đó trong app bấm **☁ Đồng bộ cấu hình** hoặc nhắn `/sync` trên Telegram Bot (app cũng tự đồng bộ mỗi 6 giờ):

- `announcement`: thông báo ghim nổi bật ở đầu màn hình app trên máy bảng.
- `recommendedGeminiModel` & `forceRecommendedModel`: nếu Google nâng cấp/khai tử model cũ, bật `forceRecommendedModel: true` để chuyển toàn bộ thiết bị sang model mới tức thì mà không cần cài lại APK.
- `fallbackGeminiModels`: danh sách model dự phòng khi model chính quá tải.
- `extraChildPromptRules` / `extraAdultPromptRules`: bổ sung kiến thức, quy tắc xưng hô hoặc lời dặn vào system prompt của Gemini từ xa.
- `remoteBlockedPackages`: danh sách package app/game cần chặn thêm từ xa ở chế độ Trẻ em (ví dụ `["com.roblox.client"]`).
- `remoteDailyLimitMinOverride`: nếu `> 0`, tạm ghi đè giới hạn số phút chơi mỗi ngày từ xa.

---

## 3. Phát hành bản cập nhật APK mới (*Tự cập nhật 1 chạm trong App*)

Mỗi khi sửa code và muốn đẩy bản mới cho thiết bị tự cập nhật chỉ với 1 chạm:

```powershell
.\scripts\publish_release.ps1 -VersionCode 2 -VersionName "1.0.1" -ReleaseNotes "Mô tả điểm mới của bản cập nhật"
```

Script tự động thực hiện toàn bộ quy trình:
1. Tăng `versionCode` và `versionName` trong `app/build.gradle.kts`.
2. Biên dịch bản Release (`assembleRelease`) và ký bằng `keystore/release.jks`.
3. Xác minh chữ ký bằng `apksigner` và chép file vào `releases/TroLyAndroid-vX.Y.Z.apk`.
4. Cập nhật `remote/version.json`.
5. Commit + push lên nhánh `main` của `thanhsusan/TroLyAndroid`.
6. Tạo GitHub Release mới đính kèm file `.apk`.

---

## 4. Lệnh Telegram Bot hỗ trợ cập nhật & đồng bộ

- `/status` — Xem người đang dùng, app đang mở, số phút đã chơi và phiên bản cấu hình từ xa.
- `/sync` — Tải và áp dụng ngay `remote/config.json` mới nhất trên máy bảng.
- `/version` — Kiểm tra phiên bản app hiện tại và xem có bản APK mới trên GitHub không.
- `/lock`, `/unlock`, `/add15`, `/say <nội dung>` — Điều khiển khóa màn hình và nhắn giọng nói.

---

> [!IMPORTANT]
> **Lưu ý chữ ký phát hành:** Thư mục `keystore/` và file `keystore.properties` nằm trong `.gitignore`, tuyệt đối chỉ lưu cục bộ trên máy tính cá nhân để giữ nguyên chữ ký khi cài đè OTA (1 chạm) và cài qua `scripts/dev.ps1`.
>
> **Khi cài lần đầu chuyển sang chữ ký phát hành mới:** Nếu máy TCL đang cài bản debug ký bằng `debug.keystore` mặc định trước đây, Android sẽ yêu cầu gỡ bản debug cũ 1 lần duy nhất trước khi cài bản `v1.0.0` đã ký `release.jks`. Từ bản `v1.0.0` trở đi, mọi bản cập nhật qua GitHub hay `dev.ps1` đều chung một chữ ký và cài đè giữ nguyên dữ liệu bình thường.
