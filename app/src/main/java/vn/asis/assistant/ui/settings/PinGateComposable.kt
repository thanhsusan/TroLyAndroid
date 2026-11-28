package vn.asis.assistant.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import vn.asis.core.data.SecretStore

suspend fun verifyParentPin(secretStore: SecretStore, candidate: String): Boolean {
    return if (secretStore.hasPin()) {
        secretStore.verifyPin(candidate)
    } else {
        candidate == "0000"
    }
}

@Composable
fun PinGateScreen(
    hasCustomPin: Boolean,
    onVerify: suspend (String) -> Boolean,
    onUnlocked: () -> Unit,
    onCancel: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var entered by remember { mutableStateOf("") }
    var failedCount by remember { mutableIntStateOf(0) }
    var lockoutUntil by remember { mutableLongStateOf(0L) }
    var lockoutRemaining by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(lockoutUntil) {
        while (lockoutUntil > System.currentTimeMillis()) {
            lockoutRemaining = (((lockoutUntil - System.currentTimeMillis()) / 1000L) + 1).toInt()
            delay(500L)
        }
        lockoutRemaining = 0
    }

    fun pressDigit(digit: String) {
        if (lockoutRemaining > 0) return
        if (entered.length >= 4) return
        val next = entered + digit
        entered = next
        errorMsg = null
        if (next.length == 4) {
            scope.launch {
                if (onVerify(next)) {
                    onUnlocked()
                } else {
                    failedCount++
                    entered = ""
                    if (failedCount >= 5) {
                        lockoutUntil = System.currentTimeMillis() + 60_000L
                        failedCount = 0
                        errorMsg = "Nhập sai 5 lần, tạm khóa 60 giây"
                    } else {
                        errorMsg = "Mã PIN không đúng ($failedCount/5)"
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Nhập mã PIN Phụ huynh",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = (0 until 4).joinToString("   ") { if (it < entered.length) "●" else "○" },
            fontSize = 28.sp,
            color = Color(0xFFEF6C00),
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (lockoutRemaining > 0) {
            Text("Vui lòng chờ ${lockoutRemaining}s để thử lại", color = Color(0xFFC62828))
        } else if (errorMsg != null) {
            Text(errorMsg!!, color = Color(0xFFC62828))
        } else if (!hasCustomPin) {
            Text(
                text = "PIN mặc định là 0000 (hãy đổi PIN riêng ngay sau khi vào Cài đặt)",
                color = Color(0xFF607D8B),
                textAlign = TextAlign.Center
            )
        } else {
            Text("Nhập 4 chữ số để mở Cài đặt", color = Color(0xFF607D8B))
        }
        Spacer(modifier = Modifier.height(24.dp))

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("Thoát", "0", "Xóa")
        )
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { key ->
                    OutlinedButton(
                        onClick = {
                            when (key) {
                                "Thoát" -> onCancel()
                                "Xóa" -> if (entered.isNotEmpty()) entered = entered.dropLast(1)
                                else -> pressDigit(key)
                            }
                        },
                        modifier = Modifier
                            .width(90.dp)
                            .height(58.dp)
                    ) {
                        Text(key, fontSize = if (key.length == 1) 20.sp else 14.sp)
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
fun PinVerifyDialog(
    title: String = "Xác thực mã PIN Phụ huynh",
    hasCustomPin: Boolean,
    onVerify: suspend (String) -> Boolean,
    onVerified: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var entered by remember { mutableStateOf("") }
    var failedCount by remember { mutableIntStateOf(0) }
    var lockoutUntil by remember { mutableLongStateOf(0L) }
    var lockoutRemaining by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(lockoutUntil) {
        while (lockoutUntil > System.currentTimeMillis()) {
            lockoutRemaining = (((lockoutUntil - System.currentTimeMillis()) / 1000L) + 1).toInt()
            delay(500L)
        }
        lockoutRemaining = 0
    }

    fun pressDigit(digit: String) {
        if (lockoutRemaining > 0 || entered.length >= 4) return
        val next = entered + digit
        entered = next
        errorMsg = null
        if (next.length == 4) {
            scope.launch {
                if (onVerify(next)) {
                    onVerified()
                } else {
                    failedCount++
                    entered = ""
                    if (failedCount >= 5) {
                        lockoutUntil = System.currentTimeMillis() + 60_000L
                        failedCount = 0
                        errorMsg = "Sai 5 lần, tạm khóa 60s"
                    } else {
                        errorMsg = "PIN chưa đúng ($failedCount/5)"
                    }
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = (0 until 4).joinToString("  ") { if (it < entered.length) "●" else "○" },
                    fontSize = 24.sp,
                    color = Color(0xFFEF6C00),
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(6.dp))
                when {
                    lockoutRemaining > 0 -> Text("Vui lòng chờ ${lockoutRemaining}s", color = Color(0xFFC62828))
                    errorMsg != null -> Text(errorMsg!!, color = Color(0xFFC62828))
                    !hasCustomPin -> Text("Mặc định: 0000", color = Color(0xFF607D8B))
                    else -> Text("Nhập 4 chữ số để tiếp tục", color = Color(0xFF607D8B))
                }
                Spacer(modifier = Modifier.height(12.dp))
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("Hủy", "0", "Xóa")
                )
                rows.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { key ->
                            OutlinedButton(
                                onClick = {
                                    when (key) {
                                        "Hủy" -> onDismiss()
                                        "Xóa" -> if (entered.isNotEmpty()) entered = entered.dropLast(1)
                                        else -> pressDigit(key)
                                    }
                                },
                                modifier = Modifier
                                    .width(74.dp)
                                    .height(48.dp)
                            ) {
                                Text(key, fontSize = if (key.length == 1) 18.sp else 12.sp)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Đóng") }
        }
    )
}
