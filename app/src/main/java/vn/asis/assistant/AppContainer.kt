package vn.asis.assistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.first
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import vn.asis.assistant.memory.MemoryManager
import vn.asis.assistant.update.AppUpdateManager
import vn.asis.assistant.update.RemoteConfigManager
import vn.asis.core.brain.GeminiBrain
import vn.asis.core.brain.PromptBuilder
import vn.asis.core.data.AppRuleDao
import vn.asis.core.data.AsisDatabase
import vn.asis.core.data.ChatDao
import vn.asis.core.data.ChatRepository
import vn.asis.core.data.FaceEmbeddingDao
import vn.asis.core.data.MemberDao
import vn.asis.core.data.MemberRepository
import vn.asis.core.data.MemoryDao
import vn.asis.core.data.PendingFaceDao
import vn.asis.core.data.SecretStore
import vn.asis.core.data.SettingsRepository
import vn.asis.core.data.UsageSessionDao
import vn.asis.core.voice.AndroidSttProvider
import vn.asis.core.voice.AndroidTtsProvider
import vn.asis.core.voice.TtsProviderRegistry
import vn.asis.core.voice.cloud.FptAiTtsProvider
import vn.asis.feature.face.FaceDetectorWrapper
import vn.asis.feature.face.FaceEmbedder
import vn.asis.feature.face.FaceMatcher
import vn.asis.feature.face.FacePipeline
import vn.asis.feature.face.PresenceTracker
import vn.asis.feature.parental.RemoteReportSender
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val settings: SettingsRepository by lazy { SettingsRepository(appContext) }
    val secretStore: SecretStore by lazy { SecretStore(appContext) }
    private val database: AsisDatabase by lazy { AsisDatabase.create(appContext) }
    val chatDao: ChatDao by lazy { database.chatDao() }
    val chatRepository: ChatRepository by lazy { ChatRepository(chatDao) }
    val appRuleDao: AppRuleDao by lazy { database.appRuleDao() }
    val memberDao: MemberDao by lazy { database.memberDao() }
    val faceEmbeddingDao: FaceEmbeddingDao by lazy { database.faceEmbeddingDao() }
    val memoryDao: MemoryDao by lazy { database.memoryDao() }
    val pendingFaceDao: PendingFaceDao by lazy { database.pendingFaceDao() }
    val usageSessionDao: UsageSessionDao by lazy { database.usageSessionDao() }
    val memberRepository: MemberRepository by lazy { MemberRepository(database) }

    val presenceTracker: PresenceTracker by lazy { PresenceTracker() }

    val faceEmbedder: FaceEmbedder by lazy { FaceEmbedder(appContext) }
    val faceDetector: FaceDetectorWrapper by lazy { FaceDetectorWrapper() }
    val facePipeline: FacePipeline by lazy { FacePipeline(faceEmbedder, faceDetector) }
    val faceMatcher: FaceMatcher by lazy { FaceMatcher(faceEmbeddingDao) }

    val profileResolver: ProfileResolver by lazy {
        ProfileResolver(
            settings = settings,
            memberDao = memberDao,
            embeddingDao = faceEmbeddingDao,
            presenceTracker = presenceTracker
        )
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val geminiHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(28, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
            .build()
    }

    val ttsHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(2, 20, TimeUnit.SECONDS))
            .build()
    }

    val backgroundHttpClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 8
            maxRequestsPerHost = 4
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
            .build()
    }

    fun isNetworkAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun onNetworkChanged() {
        geminiHttpClient.connectionPool.evictAll()
        ttsHttpClient.connectionPool.evictAll()
        backgroundHttpClient.connectionPool.evictAll()
    }

    val remoteConfigManager: RemoteConfigManager by lazy {
        RemoteConfigManager(
            client = backgroundHttpClient,
            settings = settings
        )
    }

    val appUpdateManager: AppUpdateManager by lazy {
        AppUpdateManager(
            context = appContext,
            client = okHttpClient,
            settings = settings
        )
    }

    val remoteReportSender: RemoteReportSender by lazy {
        RemoteReportSender(
            client = backgroundHttpClient,
            settings = settings,
            secretStore = secretStore
        )
    }

    val promptBuilder: PromptBuilder by lazy { PromptBuilder() }

    val geminiBrain: GeminiBrain by lazy {
        GeminiBrain(
            client = geminiHttpClient,
            apiKeyProvider = { secretStore.get(SecretStore.GEMINI_API_KEY) },
            modelProvider = {
                val rc = remoteConfigManager.config.value
                if (rc.forceRecommendedModel && rc.recommendedGeminiModel.isNotBlank()) {
                    rc.recommendedGeminiModel
                } else {
                    settings.geminiModel.first()
                }
            },
            promptBuilder = promptBuilder,
            fallbackModelsProvider = { remoteConfigManager.config.value.fallbackGeminiModels }
        )
    }

    suspend fun effectiveDailyLimitMinutes(): Int {
        val override = remoteConfigManager.config.value.remoteDailyLimitMinOverride
        return if (override > 0) override else settings.dailyLimitMinutes.first()
    }

    val memoryManager: MemoryManager by lazy {
        MemoryManager(
            geminiBrain = geminiBrain,
            memoryDao = memoryDao,
            chatDao = chatDao
        )
    }

    val sttProvider: AndroidSttProvider by lazy { AndroidSttProvider(appContext) }
    val androidTts: AndroidTtsProvider by lazy { AndroidTtsProvider(appContext) }

    val fptTts: FptAiTtsProvider by lazy {
        FptAiTtsProvider(
            context = appContext,
            client = ttsHttpClient,
            apiKeyProvider = { secretStore.get(SecretStore.FPT_API_KEY) },
            defaultVoiceProvider = { settings.ttsVoice.first() },
            speechRateProvider = { settings.speechRate.first() }
        )
    }

    val ttsRegistry: TtsProviderRegistry by lazy {
        TtsProviderRegistry(
            providers = listOf(androidTts, fptTts),
            selectedId = { settings.ttsProvider.first() },
            selectedVoiceId = { settings.ttsVoice.first() }
        )
    }
}

val Context.appContainer: AppContainer
    get() = (applicationContext as AsisApplication).container
