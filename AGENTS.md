# AI_ASIS — Workspace Rules

## Bản đồ dự án (Multi-Repo — Không commit lẫn repo)
- `D:\Workspaces\AI_ASIS\` → `thanhsusan/TroLyAndroid` (ASIS Trợ Lý AI Android: Kotlin/Gradle, Gemini API, Telegram Bot, OTA 1 chạm qua `remote/config.json` & `remote/version.json`).
- `D:\Workspaces\AI_ASIS\LichGiaDinhWidget\` → `thanhsusan/LichGiaDinhWidget` (đã loại khỏi `.gitignore` gốc, có `.git` riêng).
- `D:\Workspaces\AI_ASIS\LichGiaDinh-iOS\` → `thanhsusan/LichGiaDinh-iOS` (có `.git` riêng, GitHub Actions đóng gói `.ipa`).
- `D:\Workspaces\AI_ASIS\ZaloLite\` và `D:\Workspaces\AI_ASIS\ZaloLite-Android\` → dự án nhánh độc lập.
- Trước khi thao tác Git, luôn kiểm tra đúng thư mục dự án (`git -C <dir> status`).

## Lệnh cốt lõi
- Kiểm tra trạng thái tổng thể 3 repo chính: `.\scripts\manage_projects.ps1`
- Chạy unit test Android:
  `$env:JAVA_HOME='C:\Android\jdk17'; $env:ANDROID_HOME='C:\Android\Sdk'; .\gradlew.bat testDebugUnitTest --console=plain`
- Cập nhật cấu hình từ xa không cần build lại APK: sửa `remote/config.json`.
- Phát hành bản APK OTA mới: dùng skill `release-apk` (chạy qua `.\scripts\publish_release.ps1`).

## Bảo mật khóa ký APK (Bắt buộc)
- TUYỆT ĐỐI KHÔNG đọc, in nội dung, sửa, sao chép hoặc `git add` các file trong `keystore/`, `keystore.properties`, `*.jks`, `*.keystore` (được khóa cưỡng chế bởi `.agents/hooks.json`).

## Vệ sinh ngữ cảnh
- `APP_DESIGN.md` nặng ~43 KB: không đọc toàn bộ; dùng `Select-String` tìm mục cần thiết rồi đọc theo khoảng dòng.
- Không đọc nội dung thư mục `releases/`, `.gradle/`, `.kotlin/`, `build/`.
