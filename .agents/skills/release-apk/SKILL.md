---
name: release-apk
description: >-
  Use when preparing, building, verifying, or publishing a new Android APK release
  or OTA remote configuration update for TroLyAndroid in D:\Workspaces\AI_ASIS.
---

# Release APK & OTA Update (`TroLyAndroid`)

## Các bước thực hiện
1. **Kiểm tra trạng thái repo:** Chạy `.\scripts\manage_projects.ps1` để xem nhánh hiện tại, thay đổi chưa commit và tag release mới nhất.
2. **Chọn đúng hình thức cập nhật:**
   - Nếu chỉ đổi `recommendedGeminiModel`, `fallbackGeminiModels`, `announcement`, `extraChildPromptRules` / `extraAdultPromptRules`, `remoteBlockedPackages`: chỉ cần sửa `remote/config.json` (không cần build APK).
   - Nếu có thay đổi mã nguồn Android cần ra APK mới: tiếp tục bước 3.
3. **Chốt thông số phát hành với người dùng trước khi chạy:**
   - Đọc `versionCode` và `versionName` hiện tại trong `app/build.gradle.kts` (`Select-String -Path app/build.gradle.kts -Pattern 'versionCode|versionName'`).
   - Xác nhận rõ với người dùng `VersionCode` mới (lớn hơn bản cũ), `VersionName`, và `ReleaseNotes` trước khi đẩy lên GitHub.
4. **Chạy script phát hành chuẩn:**
   ```powershell
   .\scripts\publish_release.ps1 -VersionCode <N> -VersionName "<X.Y.Z>" -ReleaseNotes "<Mô tả ngắn>"
   ```
   *(Script tự chạy `testDebugUnitTest :app:assembleRelease`, xác minh chữ ký bằng `apksigner`, cập nhật `remote/version.json`, commit, push `main` và tạo GitHub Release — KHÔNG tự động chạm vào `keystore/` hoặc `keystore.properties`.)*
5. **Kiểm chứng sau phát hành:**
   - Đọc `remote/version.json` xác nhận đúng `versionCode`, `versionName`, `apkUrl`.
   - Kiểm tra release trên GitHub: `gh release view v<X.Y.Z> --repo thanhsusan/TroLyAndroid`.
