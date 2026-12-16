# THIẾT KẾ KIẾN TRÚC & KẾ HOẠCH TRIỂN KHAI: ASIS TRỢ LÝ

> Tài liệu thiết kế kỹ thuật cho ứng dụng trợ lý AI đa phương thức chạy cục bộ trên máy tính bảng **TCL NXTPAPER 11 Plus**.
> Tài liệu này cần được duyệt trước khi khởi tạo dự án Android và viết mã nguồn Giai đoạn 1.

---

## 1. Tổng quan & thiết bị mục tiêu

- **Tên ứng dụng:** `ASIS Trợ Lý`
- **Application ID:** `vn.asis.assistant`
- **Thiết bị mục tiêu (đã kiểm tra qua ADB):**
  - Model: `9469X` — TCL NXTPAPER 11 Plus (`Bellona_WF_GL`)
  - Hệ điều hành: Android 15 (API Level `35`), Build `AP3A.240905.015.A2`
  - Kiến trúc CPU: `arm64-v8a`
  - Màn hình: `1440 x 2200` pixels @ `320 dpi`
  - Thành phần giọng nói hệ thống đã cài sẵn:
    - `com.google.android.tts` (`versionName=googletts.google-speech-apk_20250303.01_p1.734589102`)
    - `com.google.android.googlequicksearchbox` (`versionName=17.5.42.ve.arm64`)
    - `com.google.android.as.oss`
    - `voice_recognition_service`: `com.google.android.tts/com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService`

### Tóm tắt môi trường build trên Windows

| Thành phần | Đường dẫn cấu hình | Ghi chú / Phiên bản |
|---|---|---|
| Java JDK | `C:\Android\jdk17` | Eclipse Temurin OpenJDK `17.0.21.1+2` (`JAVA_HOME`) |
| Android SDK | `C:\Android\Sdk` | `cmdline-tools\latest`, `platforms;android-35` (rev 2), `build-tools;35.0.0`, `platform-tools` (`37.0.3`) (`ANDROID_HOME`, `ANDROID_SDK_ROOT`) |
| Gradle | `C:\Android\gradle-8.10.2` | Gradle `8.10.2` (dùng tạo Gradle Wrapper ở GĐ1) |
| ADB chính | `C:\platform-tools\adb.exe` | Android Debug Bridge `37.0.1-15733141` (giữ làm `adb` duy nhất trong `PATH`; SDK có bản `37.0.3-16887417` nhưng không thêm vào `PATH` để tránh xung đột daemon) |

---

## 2. Ngăn xếp công nghệ (Tech Stack Baseline)

| Hạng mục | Lựa chọn | Chi tiết kỹ thuật |
|---|---|---|
| Ngôn ngữ & Build | Kotlin `2.0.21`, AGP `8.7.3`, Gradle Wrapper `8.10.2`, JDK `17` | Quản lý phụ thuộc tập trung qua `gradle/libs.versions.toml` |
| SDK Android | `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26` | Tối ưu cho Android 15 (API 35) trên TCL NXTPAPER 11 Plus |
| UI màn hình cấu hình | Jetpack Compose + Material 3 | Dùng cho màn hình cài đặt, cấp quyền, PIN phụ huynh, quản lý hồ sơ thành viên |
| UI Bong bóng trợ lý | **Android `View` + `Canvas` tùy biến** | Nhẹ, phản hồi tức thì, chạy trực tiếp trong `WindowManager` không cần giả lập lifecycle Compose |
| Bất đồng bộ | Kotlin Coroutines & Flow | Luồng sự kiện STT, TTS, trạng thái cảm xúc, camera và UsageStats |
| Dependency Injection | **DI thủ công (`AppContainer`)** | Nhẹ, tốc độ biên dịch nhanh, dễ theo dõi khởi tạo đa module |
| Mạng & JSON | OkHttp + `kotlinx.serialization` | Gọi Gemini REST API và các nhà cung cấp Cloud TTS (FPT.AI / Viettel AI) |
| Lưu trữ cục bộ | Room (SQLite) + Preferences DataStore + Android Keystore | Lưu hồ sơ, face embedding, sổ nhớ, lịch sử chat; mã hóa API key |
| Thị giác & ML (GĐ3) | CameraX + ML Kit Face Detection (bundled) + LiteRT / TensorFlow Lite | `com.google.mlkit:face-detection` + mô hình `MobileFaceNet` (`.tflite`, input `112x112`, embedding `128` hoặc `192` chiều). *Lưu ý: kiểm tra rõ license nguồn tệp `.tflite` trước khi đóng gói vào `assets`.* |

---

## 3. Kiến trúc module Gradle

Dự án được tách module rõ ràng để cô lập từng năng lực, tránh đụng chạm code lõi khi bổ sung nhà cung cấp giọng nói hoặc tính năng nhận diện khuôn mặt:

- **`:app`**: Điểm vào ứng dụng, `MainActivity`, `ActivateActivity`, `AssistantService` (Foreground Service), trình quản lý Overlay (`BubbleOverlayController`, `FaceView`, `SpeechBubbleView`), `AppContainer` và điều phối hội thoại (`AssistantCoordinator`).
- **`:core:common`**: Các model dùng chung (`Member`, `MemberRole`, `AppMode`, `Expression`, `AppResult`), logger chuẩn hóa tag `ASIS`, tiện ích coroutine.
- **`:core:voice`**: Định nghĩa interface lõi `SttProvider`, `TtsProvider`, `TtsProviderRegistry` (hỗ trợ fallback) và cài đặt mặc định trên máy (`AndroidSttProvider`, `AndroidTtsProvider`).
- **`:core:voice-cloud`** *(GĐ2)*: Triển khai các bộ đọc giọng Việt tự nhiên qua Cloud (`FptAiTtsProvider`, `ViettelAiTtsProvider`) kèm cache tệp âm thanh.
- **`:core:brain`**: Interface `LlmProvider`, triển khai `GeminiBrain` (REST API) và `PromptBuilder` (ghép persona, ngữ cảnh thành viên, sổ nhớ).
- **`:core:data`**: Cơ sở dữ liệu Room (DAO, Entity), DataStore cài đặt, `SecretStore` (AES-GCM + Keystore).
- **`:feature:face`** *(GĐ3–GĐ4)*: Chụp 1 khung hình bằng CameraX, phát hiện và căn chỉnh mắt bằng ML Kit, trích xuất embedding bằng MobileFaceNet (TFLite), đối chiếu cosine & cơ chế tự học theo ánh sáng.
- **`:feature:parental`** *(GĐ2–GĐ4)*: Xác thực PIN 4 số (PBKDF2), theo dõi thời gian dùng app (`UsageStatsManager`), nhắc chớp mắt/nghỉ ngơi, `LockOverlay` khóa tạm thời và `AccessibilityService` *(GĐ4)*.

```mermaid
flowchart TD
    APP[":app (Service, Overlay, UI, Coordinator)"] --> COMMON[":core:common"]
    APP --> VOICE[":core:voice"]
    APP --> VOICE_CLOUD[":core:voice-cloud (GĐ2)"]
    APP --> BRAIN[":core:brain"]
    APP --> DATA[":core:data"]
    APP --> FACE[":feature:face (GĐ3)"]
    APP --> PARENTAL[":feature:parental (GĐ2)"]

    VOICE --> COMMON
    VOICE_CLOUD --> VOICE
    VOICE_CLOUD --> DATA
    VOICE_CLOUD --> COMMON
    BRAIN --> DATA
    BRAIN --> COMMON
    DATA --> COMMON
    FACE --> DATA
    FACE --> COMMON
    PARENTAL --> DATA
    PARENTAL --> COMMON
```

---

## 4. Thiết kế tầng giọng nói (Pluggable Voice Architecture)

Tầng giọng nói được tách biệt hoàn toàn khỏi logic hội thoại thông qua các interface trong `:core:voice`. Mọi thay đổi về bộ đọc hoặc bộ nghe đều thực hiện bằng cách cấu hình trong `TtsProviderRegistry`, không sửa code điều phối tại `:app`.

### Chữ ký Interface cốt lõi

```kotlin
sealed interface SttEvent {
    data object Ready : SttEvent
    data class Partial(val text: String) : SttEvent
    data class Final(val text: String) : SttEvent
    data class RmsChanged(val rmsDb: Float) : SttEvent
    data class Error(val code: Int, val message: String) : SttEvent
}

interface SttProvider {
    val id: String
    fun listen(locale: Locale = Locale("vi", "VN")): Flow<SttEvent>
    fun stop()
}

data class VoiceOption(
    val id: String,
    val displayName: String,
    val locale: String = "vi-VN",
    val gender: String? = null
)

sealed interface TtsResult {
    data object Success : TtsResult
    data object Cancelled : TtsResult
    data class Failure(val reason: String, val cause: Throwable? = null) : TtsResult
}

interface TtsProvider {
    val id: String
    val displayName: String
    suspend fun isAvailable(): Boolean
    suspend fun speak(text: String, voice: VoiceOption? = null): TtsResult
    fun stop()
    fun voices(): List<VoiceOption>
}
```

### Cơ chế điều phối & Fallback (`TtsProviderRegistry`)

1. Đọc cấu hình từ DataStore: `tts.provider` (ví dụ `"android"` hoặc `"fpt_ai"`) và `tts.voice` (ví dụ `"lannhi"`).
2. Kiểm tra `selectedProvider.isAvailable()` (có mạng và có API key hợp lệ nếu là cloud provider).
3. Gọi `selectedProvider.speak(...)`. Nếu trả về `TtsResult.Failure` (mất mạng, lỗi HTTP, hết hạn mức API, timeout), `TtsProviderRegistry` **tự động fallback ngay sang `AndroidTtsProvider`** để câu trả lời không bị im lặng.

### Chi tiết triển khai theo giai đoạn

- **Giai đoạn 1 (Mặc định trên máy):**
  - `AndroidSttProvider`: Bọc `android.speech.SpeechRecognizer` với ngôn ngữ `vi-VN`, bật `EXTRA_PARTIAL_RESULTS = true`. Toàn bộ thao tác tạo/gọi `SpeechRecognizer` được điều phối trên **Main Thread** theo đúng yêu cầu của Android SDK; phát `RmsChanged` để hoạt ảnh bong bóng nhảy theo âm lượng giọng nói.
  - `AndroidTtsProvider`: Bọc `android.speech.tts.TextToSpeech` với `Locale("vi", "VN")`, gắn `UtteranceProgressListener` để báo chính xác thời điểm bắt đầu/kết thúc phát âm cho trạng thái `SPEAKING`.
- **Giai đoạn 2 (Giọng miền Nam tự nhiên):**
  - `FptAiTtsProvider`: Gửi `POST https://api.fpt.ai/hmi/tts/v5` với header `api_key`, `voice`, `speed`, body là văn bản cần đọc.
    - Nhóm giọng miền Nam dự kiến: `lannhi` (nữ), `linhsan` (nữ), `minhquang` (nam).
    - Do FPT.AI trả về đường dẫn tệp `.mp3` bất đồng bộ (tệp có thể chưa sẵn sàng ngay mili-giây đầu), provider sẽ **poll URL `.mp3`** theo chu kỳ ngắn (kèm backoff & timeout) đến khi HTTP `200`, tải tệp về bộ nhớ đệm cục bộ đặt tên theo `SHA-256(provider + voice + speed + text)`, sau đó phát bằng `MediaPlayer` (giúp các câu nhắc quen thuộc như *"Đến giờ nghỉ mắt rồi!"* phát tức thì không tốn quota lần 2).
  - `ViettelAiTtsProvider`: Phương án thứ hai hỗ trợ các giọng vùng TP.HCM/miền Nam tương tự.
  - *Lưu ý triển khai:* Cần kiểm tra và xác nhận lại chính xác endpoint, tên header và mã giọng mới nhất theo tài liệu chính thức của FPT.AI / Viettel AI tại thời điểm code Giai đoạn 2.
- **Khả năng mở rộng:** Thêm nhà cung cấp mới chỉ cần viết 1 lớp cài đặt `TtsProvider`, đăng ký vào danh sách của `TtsProviderRegistry` và danh sách lựa chọn tự động hiển thị trong màn hình Cài đặt.

---

## 5. Bộ não Gemini

### Giao tiếp API

```kotlin
interface LlmProvider {
    suspend fun reply(context: ConversationContext, userText: String): LlmReply
}
```

- `GeminiBrain` gọi trực tiếp REST API bằng OkHttp:
  - Endpoint: `POST https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent`
  - Header: `x-goog-api-key: <apiKey>`
  - Tên model có thể thay đổi linh hoạt trong Cài đặt Phụ huynh, mặc định **`gemini-3.8-flash`** (tốc độ phản hồi nhanh, chi phí tối ưu cho hội thoại giọng nói).
  - Kiến trúc `LlmProvider` sẵn sàng nâng cấp sang endpoint `streamGenerateContent?alt=sse` ở các bản tối ưu sau để cắt từng câu đọc TTS sớm hơn.

### Xây dựng ngữ cảnh (`PromptBuilder`)

Mỗi yêu cầu gửi Gemini được `PromptBuilder` ghép theo cấu trúc chặt chẽ:
1. **System Instruction theo chế độ:**
   - **Trẻ em (`CHILD`):** Người bạn đồng hành thân thiện, dùng ngôn từ trong sáng, giải thích đơn giản, khích lệ thói quen tốt (bảo vệ mắt, học tập).
   - **Người lớn (`ADULT`):** Trợ lý cá nhân súc tích, hỗ trợ tra cứu, lên kế hoạch, ghi chú công việc và quản lý.
   - **Khách (`GUEST`):** Lịch sự, áp dụng bộ lọc an toàn tương đương Trẻ em nhưng không gán thông tin cá nhân của thành viên gia đình.
2. **Hồ sơ thành viên hiện tại:** Tên gọi thân mật (`honorific`, ví dụ *"Bin"*, *"bố"*) và đại từ tự xưng của trợ lý (`assistantSelfPronoun`, ví dụ *"tớ"*, *"em"*).
3. **Sổ nhớ dài hạn từ SQLite:** Tóm tắt cuộc trò chuyện trước (`conversation_summaries`) và các ghi chú sở thích/thói quen (`memory_notes`).
4. **Lịch sử gần nhất:** Khoảng 10 lượt hội thoại gần đây (`chat_messages`) của thành viên đó.
5. **Quy tắc định dạng đầu ra (bắt buộc cho TTS):** Trả lời ngắn gọn (thường 1–3 câu), văn phong nói tiếng Việt tự nhiên, **tuyệt đối không dùng ký tự Markdown (`*`, `#`, `-`) hoặc emoji**, viết đọc được các số/đơn vị thông dụng.

### An toàn nội dung & Xử lý lỗi

- **Safety Settings:** Khi ở chế độ `CHILD` hoặc `GUEST`, gửi kèm `safetySettings` mức nghiêm ngặt hơn (`BLOCK_LOW_AND_ABOVE` cho các nhóm nội dung quấy rối, thù ghét, nhạy cảm, nguy hiểm).
- **Xử lý lỗi mượt mà:** Mất Internet, sai API key (`401`/`403`), hoặc vượt giới hạn (`429`) → không làm sập luồng hội thoại; bong bóng chuyển sang biểu cảm `SAD` và đọc câu thoại dự phòng đã chuẩn bị sẵn (ví dụ: *"Mạng nhà mình đang chập chờn rồi, bạn kiểm tra giúp tớ nhé"* hoặc *"Chìa khóa kết nối hình như chưa đúng rồi"*).

---

## 6. Foreground Service & Bong bóng Overlay

### Service & Quyền hệ thống (`AndroidManifest.xml`)

- **`AssistantService` (kế thừa `LifecycleService`)**: Duy trì thông báo cố định trên thanh trạng thái với nút tắt nhanh (Nghe / Tạm ẩn / Mở Cài đặt).
- **Khai báo `foregroundServiceType`:**
  - GĐ1–2: `specialUse|microphone`
  - GĐ3+: `specialUse|microphone|camera`
  - Kèm thẻ `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Floating voice assistant overlay and parental screen-time monitor" />`.
- **Danh sách quyền cần thiết:**
  - GĐ1: `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `FOREGROUND_SERVICE_MICROPHONE`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `INTERNET`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
  - GĐ2+: `PACKAGE_USAGE_STATS` (quyền đặc biệt cấp trong Cài đặt hệ thống).
  - GĐ3+: `FOREGROUND_SERVICE_CAMERA`, `CAMERA`.

### Ràng buộc đặc thù trên Android 14 / Android 15 (Quan trọng)

1. **Quyền truy cập Microphone & Camera từ Foreground Service:** Trên Android 14/15, một FGS chỉ được phép giữ type `microphone` hoặc `camera` (và truy cập được phần cứng) khi FGS đó được khởi động lúc ứng dụng đang ở trạng thái foreground (ví dụ từ `Activity` đang mở). Do đó, luồng khởi chạy bình thường luôn đi qua `MainActivity`.
2. **Xử lý khi khởi động lại máy (`BOOT_COMPLETED`):** Android 15 **không cho phép** `BroadcastReceiver` khởi động FGS loại `microphone` hoặc `camera` từ nền.
   - **Giải pháp:** `BootReceiver` chỉ khởi động `AssistantService` với type `specialUse` để hiện bong bóng trên màn hình với trạng thái *"Chạm để kích hoạt"*. Khi người dùng chạm vào bong bóng lần đầu, service mở `ActivateActivity` (giao diện trong suốt chớp nhoáng 1 khung hình ở foreground) để gọi `startForeground` nâng cấp service lên `specialUse|microphone(|camera)` rồi tự đóng `ActivateActivity` ngay.
3. **Tối ưu pin trên máy TCL:** Màn hình thiết lập ban đầu có bước hướng dẫn người dùng cấp ngoại lệ tối ưu pin (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) và kiểm tra mục Quản lý chạy nền / Tự khởi chạy trên ROM TCL.

### Thiết kế Overlay & Biểu cảm `FaceView`

- **Cửa sổ Bong bóng chính:** `WindowManager.LayoutParams` sử dụng `TYPE_APPLICATION_OVERLAY`, cờ `FLAG_NOT_FOCUSABLE` (để không cướp bàn phím hoặc ngăn thao tác của các app khác đang mở).
- **Tương tác:**
  - **Kéo thả tự do:** Di chuyển mượt theo ngón tay; khi thả tay tự động trượt dính (snap) về cạnh trái hoặc cạnh phải gần nhất và lưu tọa độ `(x, y)` vào DataStore.
  - **Chạm đơn (Tap):** Chuyển từ `IDLE` sang `LISTENING` (hoặc ngắt `SPEAKING` để chuyển ngay sang `LISTENING`).
  - **Nhấn giữ (Long press):** Mở menu nhanh nổi (Cài đặt phụ huynh, Ẩn bong bóng 30 phút, Tạm dừng trợ lý).
  - **Bóng thoại văn bản (Speech Bubble):** Cửa sổ phụ nhỏ tự động neo bên cạnh bong bóng chính, hiển thị dòng chữ đang nhận dạng (partial STT) và câu trả lời của Gemini trong vài giây rồi tự ẩn.
- **Nhân vật vector `FaceView` (`View` + `Canvas` + `ValueAnimator`):**
  - `enum class Expression { NORMAL, BLINK, HAPPY, LISTENING, SPEAKING, SLEEPY, SAD, REMINDING }`
  - `NORMAL`: Cặp mắt tròn mềm mại, tự động chớp mắt (`BLINK`) ngẫu nhiên mỗi 3–6 giây.
  - `LISTENING`: Mắt mở to hơn, hiệu ứng vòng sóng âm / tai vểnh rung theo `rmsDb` thực tế từ micro.
  - `SPEAKING`: Hoạt ảnh miệng đóng mở nhịp nhàng đồng bộ với trạng thái `UtteranceProgressListener` hoặc biên độ phát `MediaPlayer`.
  - `REMINDING` / `SLEEPY`: Ánh mắt dịu, biểu tượng giọt nước/nhắc chớp mắt.
- **Chiến lược kích hoạt giọng nói:** GĐ1 sử dụng **Chạm-để-nói (Tap-to-talk)** để không chiếm micro nền 24/7 (tránh hao pin và tránh xung đột với cuộc gọi/app học trực tuyến của trẻ). Wake word offline sẽ là tùy chọn mở rộng sau GĐ4.

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Listening: "Chạm bong bóng"
    Listening --> Thinking: "Có kết quả STT Final"
    Listening --> Idle: "Hủy / im lặng"
    Listening --> Sad: "Lỗi mic / STT"
    Thinking --> Speaking: "Gemini trả lời"
    Thinking --> Sad: "Lỗi mạng / Key / 429"
    Speaking --> Idle: "Đọc TTS xong"
    Speaking --> Listening: "Chạm ngắt lời"
    Sad --> Idle: "Sau 3 giây"
    Idle --> Reminding: "Đến chu kỳ nhắc mắt"
    Reminding --> Idle: "Nhắc xong"
```

---

## 7. Dữ liệu & Bảo mật

### Lược đồ cơ sở dữ liệu Room (SQLite)

| Bảng | Các cột chính | Mục đích |
|---|---|---|
| `members` | `id`, `name`, `honorific` (cách gọi user: *"Bin"*, *"bố"*), `assistantSelfPronoun` (*"mình"*, *"tớ"*, *"em"*), `role` (`CHILD \| ADULT`), `birthYear`, `createdAt` | Hồ sơ thành viên gia đình & quy tắc xưng hô |
| `face_embeddings` | `id`, `memberId`, `vector` (`BLOB`), `dim`, `lightingBucket` (`DARK \| NORMAL \| BRIGHT`), `meanLuma`, `source` (`ENROLL \| AUTO`), `quality`, `createdAt` | Vector khuôn mặt trích xuất từ MobileFaceNet |
| `pending_faces` | `id`, `thumbnailJpeg` (`BLOB`), `vector` (`BLOB`), `dim`, `lightingBucket`, `meanLuma`, `quality`, `closestMemberName`, `closestScore`, `createdAt` | Thu thập tạm khuôn mặt lạ chưa nhận diện được để phụ huynh duyệt gán hồ sơ sau |
| `memory_notes` | `id`, `memberId`, `category`, `content`, `updatedAt` | Ghi chú dài hạn (sở thích, môn học, thói quen) |
| `conversation_summaries` | `memberId`, `summary`, `updatedAt` | Bản tóm tắt ngữ cảnh trò chuyện gần nhất của từng người |
| `chat_messages` | `id`, `memberId`, `role`, `text`, `ts` | Lưu cuộn `N` tin nhắn gần nhất để gửi ngữ cảnh Gemini |
| `usage_sessions` | `id`, `memberId`, `packageName`, `start`, `end` | Nhật ký thời gian sử dụng ứng dụng |
| `app_rules` | `packageName`, `controlled`, `dailyLimitMin` | Danh sách app kiểm soát & hạn mức theo ngày |

```mermaid
erDiagram
    MEMBERS ||--o{ FACE_EMBEDDINGS : "có nhiều"
    MEMBERS ||--o{ MEMORY_NOTES : "lưu ghi nhớ"
    MEMBERS ||--o| CONVERSATION_SUMMARIES : "tóm tắt"
    MEMBERS ||--o{ CHAT_MESSAGES : "hội thoại"
    MEMBERS ||--o{ USAGE_SESSIONS : "sử dụng"
    APP_RULES ||--o{ USAGE_SESSIONS : "áp dụng"
```

### DataStore & Bảo mật

- **DataStore (Preferences):** Lưu cài đặt chung (thời lượng chơi tối đa, chu kỳ nhắc chớp mắt, thời gian nghỉ, `face_scan_interval_min` mặc định `5`, `tts.provider`, `tts.voice`, model Gemini, vị trí bong bóng).
- **`SecretStore` (Android Keystore + AES-GCM):** Tất cả API key (Gemini API Key, FPT.AI / Viettel API Key) được mã hóa đối xứng `AES/GCM/NoPadding` bằng khóa lưu trong `AndroidKeyStore`, chỉ ghi bản mã hóa + IV vào DataStore.
- **Mã PIN Phụ huynh (4 số):** Không lưu dạng văn bản thô; băm bằng **PBKDF2WithHmacSHA256** kèm salt ngẫu nhiên 16 byte. Nhập sai 5 lần liên tiếp sẽ kích hoạt thời gian khóa chờ (cooldown, ví dụ 60 giây).
- **Quyền riêng tư tuyệt đối:**
  - **Không lưu ảnh chụp toàn cảnh:** Ảnh gốc chỉ tồn tại trên RAM để trích xuất embedding; riêng chế độ tùy chọn *Thu thập khuôn mặt lạ khi chơi* chỉ lưu tối đa 20 ảnh cắt mặt nhỏ `112x112` trong Room cục bộ để phụ huynh duyệt gán hồ sơ (có thể tắt/xóa bất kỳ lúc nào).
  - **Không gửi ảnh ra ngoài:** Toàn bộ nhận diện khuôn mặt chạy cục bộ 100% trên chip máy TCL; chỉ nội dung văn bản đã lọc ngữ cảnh gửi lên Gemini API hoặc bản tin văn bản sử dụng gửi về phụ huynh qua `ntfy.sh` / Telegram Bot.
  - Hỗ trợ nút **"Xóa toàn bộ dữ liệu thành viên"** (xóa hồ sơ, toàn bộ embedding, `pending_faces`, sổ nhớ và lịch sử trò chuyện liên quan).

---

## 8. Nhận diện khuôn mặt (GĐ3) & Cơ chế tự học (GĐ4)

### Chiến lược kích hoạt tiết kiệm pin

- **Điểm kích hoạt:**
  1. Sự kiện hệ thống `Intent.ACTION_USER_PRESENT` (đăng ký `BroadcastReceiver` động trong `AssistantService` để bắt đúng thời điểm người dùng vừa mở khóa màn hình).
  2. Hẹn giờ định kỳ **5 phút/lần** (mặc định, tùy chỉnh trong Cài đặt Phụ huynh), nhưng **chỉ chạy khi màn hình đang bật** (`PowerManager.isInteractive == true`).
- **Xử lý Camera an toàn:**
  - Trước khi mở camera, kiểm tra trạng thái qua `CameraManager.AvailabilityCallback`. Nếu camera trước đang bị ứng dụng khác (Zoom, Google Meet, Camera mặc định...) chiếm dụng, **bỏ qua lượt nhận diện này** để tránh gây lỗi hoặc văng ứng dụng đang chạy.
  - Dùng CameraX bind camera trước → thu đúng 1 khung hình (`ImageAnalysis` / `ImageCapture`) → **unbind ngay lập tức** để không làm nóng máy hay hao pin.
  - *Lưu ý Android 12+:* Hệ điều hành sẽ tự động hiển thị chấm xanh chỉ báo quyền riêng tư trên thanh trạng thái trong tích tắc khi camera bật chụp 1 khung hình.

### Pipeline xử lý & Ngưỡng quyết định

```mermaid
flowchart LR
    CAM["CameraX 1 khung hình"] --> MLKIT["ML Kit Face Detection + Landmark mắt"]
    MLKIT --> ALIGN["Xoay căn mắt, Crop, Resize 112x112"]
    ALIGN --> TFLITE["MobileFaceNet (TFLite) -> L2-Normalize"]
    TFLITE --> MATCH["Cosine Similarity với DB"]
    MATCH -->|">= T_accept & top1-top2 >= margin"| KNOWN["Nhận diện Thành viên -> Đổi chế độ & chào"]
    MATCH -->|"< T_accept hoặc mơ hồ"| FALLBACK["Giữ người trước tối đa 10 phút -> Khách"]
```

1. **Phát hiện & Căn chỉnh:** ML Kit tìm khuôn mặt lớn nhất và tọa độ 2 mắt → tính góc xoay làm thẳng đường nối 2 mắt → cắt vùng mặt theo tỷ lệ chuẩn → resize về `112 x 112` và chuẩn hóa pixel.
2. **Trích xuất & Đối chiếu:** Đưa qua MobileFaceNet để lấy vector embedding đã chuẩn hóa L2 → tính Cosine Similarity với toàn bộ bản ghi trong `face_embeddings` theo từng thành viên (lấy giá trị lớn nhất hoặc trung bình top-k của mỗi người).
3. **Phán đoán:**
   - Nhận dạng thành công khi `top1_score >= T_accept` (giá trị khởi điểm `~0.70`, sẽ hiệu chỉnh thực tế trên camera máy TCL) **và** khoảng cách phân biệt `top1_score - top2_score >= margin` (tránh nhận nhầm giữa anh chị em).
   - Nếu không đạt ngưỡng (không thấy mặt hoặc mặt lạ): giữ nguyên ngữ cảnh người dùng vừa nhận diện tối đa **10 phút** (tránh đổi chế độ đột ngột khi trẻ quay mặt đi chỗ khác); quá 10 phút tự động chuyển sang chế độ **Khách** (`GUEST` — an toàn nội dung kiểu Trẻ em nhưng không trừ giờ chơi của bé).
4. **Chào hỏi thông minh:** Khi phát hiện đổi sang thành viên khác (hoặc mới mở khóa sau một khoảng thời gian), trợ lý cập nhật chế độ tương ứng, gọi đúng tên/cách xưng hô và áp dụng bộ đếm thời gian nghỉ (cooldown) để tránh chào lặp lại liên tục mỗi lần quét.

### Đăng ký khuôn mặt & Tự học thích ứng ánh sáng

- **Đăng ký hồ sơ (GĐ3):** Trong Cài đặt Phụ huynh > Thành viên > Chọn ảnh mẫu trực tiếp với hướng dẫn chụp **3–5 góc** (nhìn thẳng, nghiêng trái, nghiêng phải, hơi ngẩng, hơi cúi). Ứng dụng kiểm tra chất lượng trước khi lưu: kích thước mặt đủ lớn, độ nét (chống mờ nhòe) và góc nghiêng đầu (Euler angles) nằm trong dải hợp lệ.
- **Tự học theo ánh sáng (GĐ4):**
  - **Độ tin cậy cao (`score >= T_high > T_accept` và `margin` rõ):** Tự động tính độ sáng trung bình vùng mặt (`meanLuma`) để xếp vào nhóm `DARK` / `NORMAL` / `BRIGHT`. Mỗi thành viên lưu tối đa `K` vector cho mỗi nhóm ánh sáng (ví dụ `K = 5`). Bỏ qua nếu vector mới quá trùng lặp với vector đã có trong cùng nhóm (`cosine > 0.95`); nếu nhóm đã đầy, thay thế vector cũ nhất hoặc chất lượng kém nhất.
  - **Độ tin cậy trung bình (`T_accept <= score < T_high`):** Khi đang tương tác, trợ lý hỏi xác nhận bằng giọng nói *"Có phải là Bin không?"*; chỉ lưu bổ sung vector vào DB khi người dùng xác nhận đúng.
  - Phụ huynh có thể xem thống kê số mẫu theo từng điều kiện ánh sáng và xóa các mẫu tự học trong phần quản lý hồ sơ.

### Sổ nhớ SQLite theo từng thành viên

Khi một phiên trò chuyện kết thúc (sau khoảng 2 phút không có tương tác mới), ứng dụng chạy tác vụ nền gửi đoạn hội thoại vừa rồi cho Gemini với prompt rút trích có cấu trúc (JSON) gồm: tóm tắt ngắn cuộc trò chuyện và các sở thích/dữ kiện mới. Kết quả được ghi vào `conversation_summaries` và `memory_notes` (có giới hạn số lượng/độ dài để giữ prompt tinh gọn).

---

## 9. Chế độ Trẻ em / Người lớn & Kiểm soát sử dụng

### Chế độ Trẻ em (`CHILD`)

1. **Giám sát ứng dụng (`UsageStatsManager`):**
   - Khi màn hình bật, dịch vụ dùng `UsageStatsManager.queryEvents()` kiểm tra mỗi 5–10 giây để xác định gói ứng dụng đang chạy ở foreground.
   - Chỉ tính thời gian sử dụng cho thành viên `CHILD` hiện tại đối với các ứng dụng nằm trong danh sách kiểm soát (`app_rules` với `controlled = true`), lưu theo ngày và tự động đặt lại lúc 00:00.
2. **Nhắc chớp mắt & nghỉ mắt:**
   - Theo chu kỳ phụ huynh cấu hình (mặc định 20 phút — gợi ý quy tắc 20-20-20), bong bóng chuyển biểu cảm `REMINDING` và phát giọng nói nhắc bé chớp mắt, nhìn xa hoặc uống nước.
3. **Khóa màn hình tạm thời khi hết giờ chơi:**
   - Hiển thị `LockOverlay` toàn màn hình (`TYPE_APPLICATION_OVERLAY`, nền đục che phủ ứng dụng, chặn toàn bộ thao tác chạm xuống dưới) kèm đồng hồ đếm ngược thời gian nghỉ ngơi bắt buộc.
   - Tích hợp **nút ẩn mở khóa khẩn cấp** (ví dụ: nhấn giữ 3 giây ở góc trên bên phải hoặc chạm nhanh 5 lần vào biểu tượng trên màn hình khóa) để bật bàn phím nhập **PIN 4 số phụ huynh** mở khóa ngay hoặc cấp thêm thời gian.
4. **Giới hạn kỹ thuật & Nâng cấp GĐ4:**
   - *Giới hạn của Overlay thuần (GĐ2):* Lớp phủ `WindowManager` không thể chặn tuyệt đối 100% thao tác kéo thanh thông báo hoặc bấm nút Home/Recent ở mức hệ thống trên mọi bản ROM Android.
   - *Bổ sung ở GĐ4:* Dùng `AccessibilityService` phát hiện sự kiện chuyển cửa sổ (`TYPE_WINDOW_STATE_CHANGED`) tức thời để đẩy về màn hình chính ngay khi bé mở app bị khóa hoặc ngoài khung giờ cho phép (ví dụ giờ ngủ), kèm màn hình báo cáo thời gian sử dụng theo ứng dụng và thành viên.

### Chế độ Người lớn (`ADULT`)

- Không áp dụng đếm ngược giới hạn thời gian hay khóa màn hình.
- Tự động chuyển persona trợ lý sang phong cách chuyên nghiệp, súc tích hỗ trợ công việc (lập kế hoạch, ghi chú nhanh, tra cứu thông tin).

---

## 10. Kế hoạch 4 giai đoạn triển khai

### Giai đoạn 1: Khung ứng dụng, Bong bóng hoạt hình & Giao tiếp giọng nói tiếng Việt cơ bản
- **Mục tiêu:** Có ngay ứng dụng chạy nền ổn định trên máy TCL NXTPAPER 11 Plus, chạm bong bóng để nói chuyện tiếng Việt với Gemini và kiểm thử quy trình build/cài đặt nhanh qua ADB.
- **Hạng mục triển khai:**
  1. Khởi tạo dự án Gradle Kotlin DSL đa module (`:app`, `:core:common`, `:core:voice`, `:core:brain`, `:core:data`) kèm `libs.versions.toml` và `AppContainer`.
  2. Triển khai `SecretStore` (Keystore AES-GCM), DataStore cài đặt cơ bản và Room database nền tảng (`chat_messages`).
  3. Màn hình hướng dẫn cấp quyền (`SYSTEM_ALERT_WINDOW`, `RECORD_AUDIO`, `POST_NOTIFICATIONS`, tắt tối ưu pin) + Màn hình Cài đặt nhập Gemini API Key & chọn tên model (tạm chưa khóa PIN ở GĐ1 để test nhanh).
  4. `AssistantService` (Foreground Service `specialUse|microphone` + `BootReceiver` + `ActivateActivity` xử lý giới hạn Android 15).
  5. Overlay bong bóng kéo thả, hít cạnh màn hình, `FaceView` với các biểu cảm `NORMAL`, `BLINK`, `HAPPY`, `LISTENING`, `SPEAKING`, `SAD` và bóng thoại văn bản.
  6. `AndroidSttProvider` + `AndroidTtsProvider` + `TtsProviderRegistry` + `GeminiBrain` + `PromptBuilder`.
  7. Tạo script `scripts/dev.ps1` tự động build, cài đặt, khởi chạy và đọc logcat.
- **Tiêu chí hoàn thành (trên TCL NXTPAPER 11 Plus):**
  - Chạm bong bóng, nói tiếng Việt (*"Xin chào, hôm nay trời thế nào?"*) → bong bóng chuyển `LISTENING` (rung theo giọng), sang `THINKING`, rồi `SPEAKING` đọc câu trả lời tiếng Việt từ Gemini qua loa máy tính bảng.
  - Thoát ra màn hình chính hoặc mở YouTube/Chrome, bong bóng vẫn nổi, kéo thả mượt mà và service không bị tắt đột ngột.

### Giai đoạn 2: Giọng miền Nam (FPT.AI), Cài đặt Phụ huynh (PIN) & Kiểm soát giờ chơi
- **Mục tiêu:** Nâng cấp giọng đọc miền Nam tự nhiên qua module cắm thêm và hoàn thiện các tính năng bảo vệ mắt, quản lý giờ chơi cho trẻ em.
- **Hạng mục triển khai:**
  1. Tạo module `:core:voice-cloud`, cài đặt `FptAiTtsProvider` (giọng `lannhi`, `linhsan`, `minhquang`, poll mp3 & cache file cục bộ) và `ViettelAiTtsProvider` (tùy chọn).
  2. Cập nhật màn hình Cài đặt cho phép chuyển đổi giữa Giọng mặc định Android và Giọng miền Nam (nhập API Key, chọn giọng đọc, nghe thử).
  3. Tạo module `:feature:parental`, xây dựng khóa PIN 4 số (PBKDF2 + chống đoán sai) bảo vệ toàn bộ khu vực Cài đặt Phụ huynh.
  4. Triển khai theo dõi ứng dụng foreground bằng `UsageStatsManager` + danh sách chọn các app cần kiểm soát (`app_rules`) + cài đặt hạn mức thời gian/ngày, chu kỳ nhắc chớp mắt, thời gian nghỉ.
  5. Triển khai bộ đếm nhắc chớp mắt (`REMINDING`) và `LockOverlay` toàn màn hình kèm đồng hồ đếm ngược + nút ẩn nhập PIN mở khóa khẩn cấp.
- **Tiêu chí hoàn thành:**
  - Chuyển sang FPT.AI TTS trong Cài đặt → trợ lý đọc bằng giọng miền Nam rõ ràng mà không đổi code lõi; khi tắt Wi-Fi tự động fallback mượt về giọng Android.
  - Vào Cài đặt yêu cầu đúng PIN 4 số; mở app thuộc danh sách kiểm soát vượt quá thời gian test (ví dụ đặt 1 phút) → hiện `LockOverlay` đếm ngược; nhấn nút ẩn nhập đúng PIN sẽ mở khóa được màn hình.

### Giai đoạn 3: Nhận diện khuôn mặt cục bộ, Hồ sơ thành viên & Sổ nhớ SQLite
- **Mục tiêu:** Tự động nhận biết ai đang cầm máy tính bảng để đổi chế độ Trẻ em / Người lớn, gọi đúng tên và ghi nhớ sở thích cá nhân.
- **Hạng mục triển khai:**
  1. Tạo module `:feature:face`, tích hợp CameraX + ML Kit Face Detection + MobileFaceNet (TFLite).
  2. Xây dựng màn hình Quản lý Thành viên trong Cài đặt Phụ huynh: tạo/sửa/xóa hồ sơ (tên, cách gọi `honorific`, tự xưng, vai trò Trẻ em/Người lớn) và luồng chụp 3–5 góc mặt mẫu có kiểm tra chất lượng.
  3. Kích hoạt chụp 1 khung hình khi `ACTION_USER_PRESENT` và định kỳ **5 phút/lần** (mặc định, tùy chỉnh trong Cài đặt Phụ huynh; chỉ khi màn hình bật & camera rảnh qua `CameraManager.AvailabilityCallback`).
  4. Luồng tự động chuyển chế độ `CHILD` / `ADULT` / `GUEST`, lời chào cá nhân hóa theo cooldown.
  5. Bổ sung bảng `memory_notes` & `conversation_summaries`, chạy tóm tắt và trích xuất sở thích cuối mỗi phiên trò chuyện gửi kèm vào `PromptBuilder`.
- **Tiêu chí hoàn thành:**
  - Đăng ký 2 hồ sơ (1 Người lớn, 1 Trẻ em). Khi trẻ mở khóa máy hoặc sau chu kỳ quét, app tự chuyển sang chế độ Trẻ em và xưng hô đúng tên bé; khi phụ huynh cầm máy tự chuyển về chế độ Người lớn (không khóa giờ chơi).
  - Nói *"Tớ thích khủng long T-Rex"* trong phiên 1; sang phiên 2 sau khi đã tóm tắt vào SQLite, hỏi lại *"Tớ thích con gì?"* → Gemini trả lời đúng nhờ dữ liệu trong sổ nhớ.
- **Ghi chú triển khai GĐ3:**
  - Nguồn tệp mô hình `mobilefacenet.tflite` (5,233,552 byte) lấy từ repo `MCarlomagno/FaceRecognitionAuth` (cần kiểm tra rõ giấy phép nguồn trước khi phát hành thương mại).
  - Ngưỡng đối chiếu cosine khởi điểm: `T_accept = 0.65`, `margin = 0.08` (dự phòng `T_high = 0.80` cho GĐ4).
  - Cơ sở dữ liệu Room nâng lên `version = 3` và hiện dùng `fallbackToDestructiveMigration()` (khi nâng cấp bản dev sẽ làm mới bảng cục bộ).

### Giai đoạn 4: Cơ chế tự học khuôn mặt & Kiểm soát ứng dụng nâng cao
- **Mục tiêu:** Nâng độ ổn định nhận diện khuôn mặt trong các điều kiện ánh sáng khác nhau (sáng/tối) và tăng cường khả năng ngăn trẻ mở app ngoài ý muốn.
- **Hạng mục triển khai:**
  1. Cơ chế tự học embedding: phân loại mức sáng (`DARK` / `NORMAL` / `BRIGHT`), tự động bổ sung vector khi tin cậy cao (`>= T_high`), hỏi xác nhận bằng giọng nói khi tin cậy trung bình, giới hạn số mẫu/nhóm ánh sáng và lọc trùng lặp (`> 0.95`).
  2. Màn hình quản lý mẫu khuôn mặt trong hồ sơ (xem số mẫu theo điều kiện sáng, xóa mẫu tự học nếu nhận nhầm).
  3. Bổ sung `AccessibilityService` chặn tức thì ứng dụng hết giờ hoặc bị cấm theo khung giờ (đưa về màn hình chính).
  4. Bảng thống kê lịch sử sử dụng ứng dụng theo từng thành viên (`usage_sessions`).
- **Tiêu chí hoàn thành:**
  - Thử nghiệm trong phòng đủ sáng và phòng thiếu sáng: tỷ lệ nhận diện đúng tăng lên nhờ bộ vector bổ sung, số lượng vector tự động dừng ở ngưỡng `K` mỗi nhóm ánh sáng.
  - Khi hết giờ hoặc trong khung giờ cấm, mở app bị kiểm soát sẽ lập tức bị đẩy về màn hình chính và báo nhắc nhở.
- **Ghi chú triển khai GĐ4:**
  - Room nâng cấp lên `version = 4` sử dụng `MIGRATION_2_3` và `MIGRATION_3_4` (bỏ `fallbackToDestructiveMigration()`), giữ nguyên toàn bộ dữ liệu hồ sơ, vector, sổ nhớ và app kiểm soát khi cập nhật.
  - Tự học ánh sáng (`DARK` / `NORMAL` / `BRIGHT`) kích hoạt khi `top1 >= 0.78` và `top1 - top2 >= 0.15`, lọc trùng `cosine > 0.95`, giới hạn tối đa `4` vector `AUTO`/nhóm ánh sáng.
  - Tích hợp `AsisAppBlockerService` (`AccessibilityService`) và màn hình `UsageStatsActivity` thống kê ngày / 7 ngày.

---

## 11. Quy trình Build & Test nhanh trên máy TCL

Ở Giai đoạn 1 sẽ tạo script **`scripts/dev.ps1`** tự động hóa toàn bộ chu trình sau mỗi lần chỉnh sửa code:

1. **Đảm bảo kết nối ADB:** `adb connect 10.214.57.253:40425` (kiểm tra trạng thái `device`).
2. **Build bản debug:** `.\gradlew.bat :app:assembleDebug`.
3. **Cài đè giữ dữ liệu:** `adb -s 10.214.57.253:40425 install -r app\build\outputs\apk\debug\app-debug.apk`.
4. **Xóa log cũ & mở app:**
   - `adb -s 10.214.57.253:40425 logcat -c`
   - `adb -s 10.214.57.253:40425 shell am start -n vn.asis.assistant/.MainActivity`
5. **Kiểm tra lỗi tức thì:** Đợi app khởi chạy, lấy PID và đọc log qua `adb -s 10.214.57.253:40425 logcat -d AndroidRuntime:E ASIS:V *:S` (hoặc `--pid <PID>`). Nếu phát hiện exception/crash, hệ thống tự đọc stack trace và sửa ngay.

*Lưu ý vận hành:* Mỗi lệnh thực thi chạy trong một phiên shell độc lập nên kết nối ADB Wi-Fi sẽ luôn được gọi `adb connect` lại trước khi thao tác. Nếu máy tính bảng khởi động lại Wi-Fi làm đổi cổng Wireless Debugging, chỉ cần cung cấp lại cặp `IP:port` mới cho script.

---

## 12. Rủi ro kỹ thuật & Biện pháp khắc phục

| Rủi ro | Ảnh hưởng | Giải pháp đề xuất |
|---|---|---|
| Gói dữ liệu giọng Tiếng Việt chưa tải sẵn trong Google TTS | `AndroidTtsProvider` không đọc được tiếng Việt ở GĐ1 | App kiểm tra `TextToSpeech.isLanguageAvailable(Locale("vi", "VN"))` ngay khi khởi động; nếu thiếu sẽ hiện nút mở thẳng màn hình cài đặt TTS của hệ thống (Cài đặt > Hệ thống > Ngôn ngữ > Đầu ra văn bản thành lời nói) để tải gói `vi-VN`. |
| `SpeechRecognizer` phụ thuộc ứng dụng Google / Google TTS | Lỗi `ERROR_RECOGNIZER_BUSY` hoặc không hỗ trợ offline | Máy TCL đã có sẵn `com.google.android.tts` (`GoogleTTSRecognitionService`) và Google App `17.5`. Bọc retry/reset `SpeechRecognizer` an toàn trên Main Thread và xử lý rõ các mã lỗi `ERROR_NO_MATCH`, `ERROR_NETWORK`. |
| Ràng buộc FGS `microphone`/`camera` trên Android 14/15 | Hệ thống chặn truy cập mic/cam nếu service khởi động từ `BOOT_COMPLETED` | `BootReceiver` chỉ khởi chạy FGS `specialUse`; chạm bong bóng mở `ActivateActivity` trong suốt để nâng cấp type từ foreground. |
| Hệ thống quản lý pin TCL diệt service chạy nền | Bong bóng tự biến mất sau vài giờ tắt màn hình | Màn hình onboarding yêu cầu quyền `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` và hướng dẫn người dùng tắt giới hạn chạy nền cho `ASIS Trợ Lý` trong cài đặt pin TCL. |
| Chấm xanh chỉ báo camera & xung đột camera đang dùng | Nháy chấm xanh mỗi 5 phút (mặc định, tùy chỉnh được); crash nếu app khác đang mở camera | Kiểm tra `CameraManager.AvailabilityCallback` trước khi chụp; unbind CameraX ngay sau khi lấy 1 khung hình; thông báo rõ hành vi chấm xanh là bảo mật chuẩn của Android 15. |
| MobileFaceNet nhận nhầm giữa các bé hoặc anh em ruột | Áp dụng nhầm chế độ hoặc gọi sai tên | Dùng ngưỡng `T_accept` kết hợp kiểm tra khoảng cách `top1 - top2 >= margin`, chụp đủ 3–5 góc lúc đăng ký, hỏi xác nhận bằng giọng nói khi độ tin cậy trung bình. |
| Độ trễ & chi phí gọi Gemini + Cloud TTS (FPT.AI) | Phản hồi chậm, tốn quota | Mặc định dùng `gemini-3.8-flash`, giới hạn độ dài prompt và số câu trả lời; cache file `.mp3` của Cloud TTS theo hash nội dung; tự động fallback sang Android TTS khi lỗi/hết quota. |
| Bảo mật API Key trên thiết bị | Lộ Gemini Key hoặc FPT Key | Mã hóa bằng `AES-GCM` với khóa trong `AndroidKeyStore`, không hardcode vào mã nguồn hay APK. |
| Trẻ tự tắt quyền Overlay hoặc UsageStats trong Cài đặt | Vô hiệu hóa tính năng khóa giờ chơi | GĐ4 bổ sung cảnh báo phụ huynh nếu quyền bị thu hồi và có thể cảnh báo qua `AccessibilityService` khi trẻ mở màn hình gỡ/tắt quyền ứng dụng. |

---

## 13. Cấu trúc thư mục dự án dự kiến

```text
D:\Workspaces\AI_ASIS\
├── APP_DESIGN.md
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradlew
├── gradlew.bat
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/
├── scripts/
│   └── dev.ps1
├── app/
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/vn/asis/assistant/
│       │   ├── AsisApplication.kt
│       │   ├── AppContainer.kt
│       │   ├── MainActivity.kt
│       │   ├── ActivateActivity.kt
│       │   ├── service/AssistantService.kt
│       │   ├── service/BootReceiver.kt
│       │   ├── overlay/BubbleOverlayController.kt
│       │   ├── overlay/FaceView.kt
│       │   ├── overlay/SpeechBubbleView.kt
│       │   ├── coordinator/AssistantCoordinator.kt
│       │   └── ui/
│       └── res/
├── core/
│   ├── common/
│   ├── voice/
│   ├── voice-cloud/          # Giai đoạn 2
│   ├── brain/
│   └── data/
└── feature/
    ├── parental/             # Giai đoạn 2 & 4
    └── face/                 # Giai đoạn 3 & 4
```
