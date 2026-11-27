package vn.asis.assistant

import android.app.usage.UsageStatsManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import vn.asis.core.data.AppUsageTotal
import vn.asis.core.data.DailyUsageTotal
import vn.asis.feature.parental.UsagePermissionHelper
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class UsageStatsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFFFFDF8)) {
                    UsageStatsScreen(onBack = { finish() })
                }
            }
        }
    }
}

@Composable
private fun UsageStatsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = remember { context.appContainer }

    var todayControlledSec by remember { mutableIntStateOf(0) }
    var dailyTotals by remember { mutableStateOf<List<DailyUsageTotal>>(emptyList()) }
    var topAsisApps by remember { mutableStateOf<List<AppUsageTotal>>(emptyList()) }
    var topSystemApps24h by remember { mutableStateOf<List<AppUsageTotal>>(emptyList()) }
    var hasUsageAccess by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        hasUsageAccess = UsagePermissionHelper.hasUsageStatsPermission(context)
        todayControlledSec = container.settings.getUsedSecondsToday()

        val today = LocalDate.now().toEpochDay()
        val sinceDay = today - 6L
        dailyTotals = container.usageSessionDao.dailyTotalsSince(sinceDay)
        topAsisApps = container.usageSessionDao.topAppsSince(sinceDay, 10)

        if (hasUsageAccess) {
            topSystemApps24h = withContext(Dispatchers.IO) {
                val usm = context.getSystemService(UsageStatsManager::class.java) ?: return@withContext emptyList()
                val end = System.currentTimeMillis()
                val start = end - 7L * 24L * 3600_000L
                val rawStats = usm.queryUsageStats(UsageStatsManager.INTERVAL_WEEKLY, start, end) ?: emptyList()
                val pm = context.packageManager
                rawStats
                    .groupBy { it.packageName }
                    .map { (pkg, list) ->
                        val sec = (list.sumOf { it.totalTimeInForeground } / 1000L).toInt()
                        val label = runCatching {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        }.getOrDefault(pkg)
                        AppUsageTotal(packageName = pkg, appLabel = label, totalSeconds = sec)
                    }
                    .filter { it.totalSeconds >= 60 && it.packageName != context.packageName && it.packageName != "com.android.systemui" }
                    .sortedByDescending { it.totalSeconds }
                    .take(10)
            }
        }
    }

    val todayEpoch = remember { LocalDate.now().toEpochDay() }
    val dayFmt = remember { DateTimeFormatter.ofPattern("dd/MM (EEE)") }
    val todayTotalRecordedSec = remember(dailyTotals, todayEpoch) {
        dailyTotals.firstOrNull { it.dateEpochDay == todayEpoch }?.totalSeconds ?: 0
    }
    val sevenDayTotalSec = remember(dailyTotals) {
        dailyTotals.sumOf { it.totalSeconds }
    }
    val maxDaySec = remember(dailyTotals) {
        (dailyTotals.maxOfOrNull { it.totalSeconds } ?: 60).coerceAtLeast(60)
    }

    Scaffold(containerColor = Color(0xFFFFFDF8)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Thống kê sử dụng",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                OutlinedButton(onClick = onBack) {
                    Text("Quay lại")
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Tổng quan thời gian dùng máy", fontWeight = FontWeight.Bold, color = Color(0xFFE65100))
                    Text("Hôm nay (app kiểm soát Chế độ Trẻ em): ${formatDuration(todayControlledSec)}")
                    Text("Hôm nay (ASIS ghi nhận tổng): ${formatDuration(todayTotalRecordedSec)}")
                    Text("7 ngày gần nhất (ASIS ghi nhận): ${formatDuration(sevenDayTotalSec)}")
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Theo từng ngày (7 ngày gần nhất)", fontWeight = FontWeight.Bold)
                    val last7Days = remember(todayEpoch) { (0L..6L).map { todayEpoch - it } }
                    val byDay = remember(dailyTotals) { dailyTotals.associateBy { it.dateEpochDay } }

                    last7Days.forEach { dayEpoch ->
                        val sec = byDay[dayEpoch]?.totalSeconds ?: 0
                        val dateLabel = if (dayEpoch == todayEpoch) {
                            "Hôm nay (${LocalDate.ofEpochDay(dayEpoch).format(dayFmt)})"
                        } else {
                            LocalDate.ofEpochDay(dayEpoch).format(dayFmt)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(dateLabel, style = MaterialTheme.typography.bodyMedium)
                                Text(formatDuration(sec), fontWeight = FontWeight.SemiBold)
                            }
                            LinearProgressIndicator(
                                progress = { (sec.toFloat() / maxDaySec.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Top ứng dụng ASIS ghi nhận (7 ngày)", fontWeight = FontWeight.Bold)
                    if (topAsisApps.isEmpty()) {
                        Text(
                            text = "Chưa có dữ liệu ghi nhận mới từ bản cập nhật này. Dữ liệu sẽ tự cập nhật mỗi 5 giây khi mở màn hình.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF546E7A)
                        )
                    } else {
                        val maxAppSec = topAsisApps.maxOfOrNull { it.totalSeconds }?.coerceAtLeast(1) ?: 1
                        topAsisApps.forEachIndexed { idx, app ->
                            AppUsageRow(rank = idx + 1, item = app, maxSec = maxAppSec)
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Thống kê hệ thống Android (7 ngày gần nhất)", fontWeight = FontWeight.Bold)
                    if (!hasUsageAccess) {
                        Text(
                            text = "Chưa cấp quyền Usage Access nên chưa đọc được thống kê lịch sử của Android.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFC62828)
                        )
                    } else if (topSystemApps24h.isEmpty()) {
                        Text("Không có ứng dụng nào vượt quá 1 phút trong dữ liệu hệ thống.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        val maxSysSec = topSystemApps24h.maxOfOrNull { it.totalSeconds }?.coerceAtLeast(1) ?: 1
                        topSystemApps24h.forEachIndexed { idx, app ->
                            AppUsageRow(rank = idx + 1, item = app, maxSec = maxSysSec)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AppUsageRow(rank: Int, item: AppUsageTotal, maxSec: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "$rank. ${item.appLabel}",
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = formatDuration(item.totalSeconds),
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF1565C0)
            )
        }
        LinearProgressIndicator(
            progress = { (item.totalSeconds.toFloat() / maxSec.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun formatDuration(totalSeconds: Int): String {
    val hours = totalSeconds / 3600
    val mins = (totalSeconds % 3600) / 60
    val secs = totalSeconds % 60
    return when {
        hours > 0 -> "${hours}g ${mins}p"
        mins > 0 -> "${mins}p ${secs}s"
        else -> "${secs} giây"
    }
}
