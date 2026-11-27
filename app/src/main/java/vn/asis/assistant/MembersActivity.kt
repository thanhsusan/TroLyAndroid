package vn.asis.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import vn.asis.core.common.AppMode
import vn.asis.core.common.AsisLog
import vn.asis.core.data.FaceEmbeddingEntity
import vn.asis.core.data.MemberEntity
import vn.asis.core.data.PendingFaceEntity
import vn.asis.feature.face.FacePipeline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class MembersActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFFFFDF8)) {
                    MembersRootScreen(onFinish = { finish() })
                }
            }
        }
    }
}

@Composable
private fun MembersRootScreen(onFinish: () -> Unit) {
    val context = LocalContext.current
    val container = remember { context.appContainer }
    val scope = rememberCoroutineScope()

    val members by container.memberDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val allEmbeddings by container.faceEmbeddingDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val pendingFaces by container.pendingFaceDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val embeddingsByMember = remember(allEmbeddings) { allEmbeddings.groupBy { it.memberId } }

    var enrollMemberId by remember { mutableStateOf<Long?>(null) }
    var editingMember by remember { mutableStateOf<MemberEntity?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var deleteConfirmMember by remember { mutableStateOf<MemberEntity?>(null) }
    var creatingFromPending by remember { mutableStateOf<PendingFaceEntity?>(null) }
    var assigningPending by remember { mutableStateOf<PendingFaceEntity?>(null) }

    val enrollTarget = members.firstOrNull { it.id == enrollMemberId }

    if (enrollTarget != null) {
        FaceEnrollScreen(
            member = enrollTarget,
            memberEmbeddings = embeddingsByMember[enrollTarget.id].orEmpty(),
            allMembers = members,
            onBack = { enrollMemberId = null }
        )
        return
    }

    if (showAddDialog) {
        MemberEditDialog(
            initial = null,
            onDismiss = { showAddDialog = false },
            onSave = { name, honorific, pronoun, mode ->
                scope.launch {
                    val insertedId = container.memberDao.insert(
                        MemberEntity(
                            name = name,
                            honorific = honorific,
                            assistantPronoun = pronoun,
                            role = mode.name
                        )
                    )
                    showAddDialog = false
                    enrollMemberId = insertedId
                }
            }
        )
    }

    editingMember?.let { member ->
        MemberEditDialog(
            initial = member,
            onDismiss = { editingMember = null },
            onSave = { name, honorific, pronoun, mode ->
                scope.launch {
                    container.memberDao.update(
                        member.copy(
                            name = name,
                            honorific = honorific,
                            assistantPronoun = pronoun,
                            role = mode.name
                        )
                    )
                    editingMember = null
                }
            }
        )
    }

    deleteConfirmMember?.let { member ->
        AlertDialog(
            onDismissRequest = { deleteConfirmMember = null },
            title = { Text("Xóa thành viên ${member.name}?") },
            text = { Text("Toàn bộ mẫu khuôn mặt, sổ nhớ và lịch sử trò chuyện của ${member.name} sẽ bị xóa.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                    onClick = {
                        scope.launch {
                            container.memberRepository.deleteMemberCompletely(member.id)
                            container.faceMatcher.invalidate()
                            if (container.presenceTracker.activeMemberId() == member.id) {
                                container.presenceTracker.clear()
                            }
                            deleteConfirmMember = null
                            Toast.makeText(context, "Đã xóa ${member.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Xóa")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmMember = null }) {
                    Text("Hủy")
                }
            }
        )
    }

    creatingFromPending?.let { pending ->
        MemberEditDialog(
            initial = null,
            onDismiss = { creatingFromPending = null },
            onSave = { name, honorific, pronoun, mode ->
                scope.launch {
                    val newMemberId = container.memberDao.insert(
                        MemberEntity(
                            name = name,
                            honorific = honorific,
                            assistantPronoun = pronoun,
                            role = mode.name
                        )
                    )
                    container.faceEmbeddingDao.insert(
                        FaceEmbeddingEntity(
                            memberId = newMemberId,
                            vector = pending.vector,
                            dim = pending.dim,
                            lightingBucket = pending.lightingBucket,
                            meanLuma = pending.meanLuma,
                            source = "ENROLL",
                            quality = pending.quality
                        )
                    )
                    container.pendingFaceDao.deleteById(pending.id)
                    container.faceMatcher.invalidate()
                    creatingFromPending = null
                    Toast.makeText(context, "Đã tạo hồ sơ $name từ ảnh thu thập", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    assigningPending?.let { pending ->
        AlertDialog(
            onDismissRequest = { assigningPending = null },
            title = { Text("Gán khuôn mặt vào hồ sơ") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Chọn thành viên tương ứng với ảnh này:")
                    members.forEach { target ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        container.faceEmbeddingDao.insert(
                                            FaceEmbeddingEntity(
                                                memberId = target.id,
                                                vector = pending.vector,
                                                dim = pending.dim,
                                                lightingBucket = pending.lightingBucket,
                                                meanLuma = pending.meanLuma,
                                                source = "ENROLL",
                                                quality = pending.quality
                                            )
                                        )
                                        container.pendingFaceDao.deleteById(pending.id)
                                        container.faceMatcher.invalidate()
                                        assigningPending = null
                                        Toast.makeText(
                                            context,
                                            "Đã thêm mẫu mặt vào hồ sơ ${target.name}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                        ) {
                            val roleLabel = if (target.role == AppMode.CHILD.name) "Trẻ em" else "Người lớn"
                            Text(
                                text = "${target.name} ($roleLabel)",
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { assigningPending = null }) {
                    Text("Đóng")
                }
            }
        )
    }

    Scaffold(containerColor = Color(0xFFFFFDF8)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Thành viên gia đình",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { showAddDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00796B))
                    ) {
                        Text("+ Thêm")
                    }
                    OutlinedButton(onClick = onFinish) {
                        Text("Đóng")
                    }
                }
            }

            Text(
                text = "Ảnh chụp chỉ xử lý trên RAM để tạo vector đặc trưng, không lưu file ảnh ra bộ nhớ.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF546E7A)
            )

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (members.isEmpty()) {
                    item(key = "empty_members") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Chưa có thành viên nào", fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "Bấm \"+ Thêm\" để tạo hồ sơ cho bé hoặc người lớn và chụp 5 góc mặt mẫu.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(0xFF546E7A)
                                )
                            }
                        }
                    }
                } else {
                    items(members, key = { "m_${it.id}" }) { member ->
                        val memberEmbs = embeddingsByMember[member.id].orEmpty()
                        val cnt = memberEmbs.size
                        val enrollCnt = memberEmbs.count { it.source != "AUTO" }
                        val autoCnt = memberEmbs.count { it.source == "AUTO" }
                        val darkCnt = memberEmbs.count { it.lightingBucket == "DARK" }
                        val normalCnt = memberEmbs.count { it.lightingBucket == "NORMAL" }
                        val brightCnt = memberEmbs.count { it.lightingBucket == "BRIGHT" }
                        val roleLabel = if (member.role == AppMode.CHILD.name) "Trẻ em" else "Người lớn"
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${member.name} ($roleLabel)",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "Gọi là \"${member.honorific}\" • Trợ lý xưng \"${member.assistantPronoun}\"",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFF455A64)
                                        )
                                        Text(
                                            text = "Gốc: $enrollCnt • Tự học: $autoCnt | Tối: $darkCnt • Thường: $normalCnt • Sáng: $brightCnt",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFF607D8B)
                                        )
                                    }
                                    Text(
                                        text = "$cnt mẫu",
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (cnt >= 5) Color(0xFF2E7D32) else Color(0xFFE65100)
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = { enrollMemberId = member.id },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Chụp mẫu mặt")
                                    }
                                    if (autoCnt > 0) {
                                        OutlinedButton(
                                            onClick = {
                                                scope.launch {
                                                    container.faceEmbeddingDao.deleteAutoByMember(member.id)
                                                    container.faceMatcher.invalidate()
                                                    Toast.makeText(
                                                        context,
                                                        "Đã xóa $autoCnt mẫu tự học của ${member.name}",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        ) {
                                            Text("Xóa tự học ($autoCnt)")
                                        }
                                    }
                                    OutlinedButton(onClick = { editingMember = member }) {
                                        Text("Sửa")
                                    }
                                    OutlinedButton(
                                        onClick = { deleteConfirmMember = member },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFC62828))
                                    ) {
                                        Text("Xóa")
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "pending_header") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Khuôn mặt lạ thu thập khi chơi (${pendingFaces.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (pendingFaces.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    scope.launch { container.pendingFaceDao.deleteAll() }
                                }
                            ) {
                                Text("Xóa hết", color = Color(0xFFC62828))
                            }
                        }
                    }
                }

                if (pendingFaces.isEmpty()) {
                    item(key = "empty_pending") {
                        Text(
                            text = "Khi phát hiện người chưa có trong hồ sơ lúc đang dùng máy, ảnh mẫu sẽ hiện tại đây để bạn duyệt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF546E7A)
                        )
                    }
                } else {
                    items(pendingFaces, key = { "p_${it.id}" }) { pending ->
                        val thumb = remember(pending.id) {
                            BitmapFactory.decodeByteArray(
                                pending.thumbnailJpeg,
                                0,
                                pending.thumbnailJpeg.size
                            )?.asImageBitmap()
                        }
                        val timeStr = remember(pending.createdAt) {
                            SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).format(Date(pending.createdAt))
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (thumb != null) {
                                        Image(
                                            bitmap = thumb,
                                            contentDescription = "Ảnh người lạ thu thập",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(72.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Chụp lúc $timeStr",
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Ánh sáng: ${pending.lightingBucket} • Độ lớn: ${String.format(Locale.US, "%.2f", pending.quality)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFF455A64)
                                        )
                                        if (!pending.closestMemberName.isNullOrBlank()) {
                                            Text(
                                                text = "Gần nhất: ${pending.closestMemberName} (${String.format(Locale.US, "%.2f", pending.closestScore)})",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color(0xFFE65100)
                                            )
                                        }
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = { creatingFromPending = pending },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00796B)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("+ Tạo thành viên")
                                    }
                                    if (members.isNotEmpty()) {
                                        OutlinedButton(
                                            onClick = { assigningPending = pending },
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Gán vào hồ sơ")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch { container.pendingFaceDao.deleteById(pending.id) }
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFC62828))
                                    ) {
                                        Text("Xóa")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberEditDialog(
    initial: MemberEntity?,
    onDismiss: () -> Unit,
    onSave: (name: String, honorific: String, pronoun: String, mode: AppMode) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var honorific by remember { mutableStateOf(initial?.honorific ?: "") }
    var pronoun by remember { mutableStateOf(initial?.assistantPronoun ?: "mình") }
    var role by remember {
        mutableStateOf(
            if (initial?.role == AppMode.ADULT.name) AppMode.ADULT else AppMode.CHILD
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Thêm thành viên" else "Sửa thành viên") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Tên thành viên (vd: Bin, Bố)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = honorific,
                    onValueChange = { honorific = it },
                    label = { Text("Cách trợ lý gọi (vd: con, anh, Bin)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pronoun,
                    onValueChange = { pronoun = it },
                    label = { Text("Trợ lý tự xưng (vd: mình, tớ, em)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Vai trò / Chế độ:", fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = role == AppMode.CHILD,
                        onClick = { role = AppMode.CHILD }
                    )
                    Text("Trẻ em")
                    Spacer(modifier = Modifier.width(12.dp))
                    RadioButton(
                        selected = role == AppMode.ADULT,
                        onClick = { role = AppMode.ADULT }
                    )
                    Text("Người lớn")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.trim().isNotEmpty(),
                onClick = {
                    val cleanName = name.trim()
                    val cleanHonorific = honorific.trim().ifEmpty { cleanName }
                    val cleanPronoun = pronoun.trim().ifEmpty { "mình" }
                    onSave(cleanName, cleanHonorific, cleanPronoun, role)
                }
            ) {
                Text("Lưu")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Hủy")
            }
        }
    )
}

@Composable
private fun FaceEnrollScreen(
    member: MemberEntity,
    memberEmbeddings: List<FaceEmbeddingEntity>,
    allMembers: List<MemberEntity>,
    onBack: () -> Unit
) {
    val sampleCount = memberEmbeddings.size
    val enrollCount = memberEmbeddings.count { it.source != "AUTO" }
    val autoCount = memberEmbeddings.count { it.source == "AUTO" }
    val darkCount = memberEmbeddings.count { it.lightingBucket == "DARK" }
    val normalCount = memberEmbeddings.count { it.lightingBucket == "NORMAL" }
    val brightCount = memberEmbeddings.count { it.lightingBucket == "BRIGHT" }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val container = remember { context.appContainer }
    val scope = rememberCoroutineScope()

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPerm) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val anglePrompts = remember {
        listOf(
            "Góc 1/5: Nhìn thẳng vào camera",
            "Góc 2/5: Nghiêng nhẹ mặt sang trái",
            "Góc 3/5: Nghiêng nhẹ mặt sang phải",
            "Góc 4/5: Hơi ngẩng đầu lên",
            "Góc 5/5: Hơi cúi đầu xuống"
        )
    }

    val latestFrameRef = remember { AtomicReference<Bitmap?>(null) }
    var isProcessing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Đưa khuôn mặt vào khung hình và bấm Chụp mẫu.") }
    var testMatchText by remember { mutableStateOf<String?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    if (hasCameraPerm) {
        DisposableEffect(lifecycleOwner) {
            val executor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "asis-enroll-cam").apply { isDaemon = true }
            }
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                {
                    runCatching {
                        val provider = future.get()
                        cameraProvider = provider
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                            .build()
                        analysis.setAnalyzer(executor) { imageProxy ->
                            try {
                                val raw = imageProxy.toBitmap()
                                val deg = imageProxy.imageInfo.rotationDegrees
                                val upright = if (deg != 0) {
                                    val m = Matrix().apply { postRotate(deg.toFloat()) }
                                    val r = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                                    if (r !== raw) raw.recycle()
                                    r
                                } else {
                                    raw
                                }
                                latestFrameRef.set(upright)
                            } catch (t: Throwable) {
                                AsisLog.w("Enroll analyzer error", t)
                            } finally {
                                imageProxy.close()
                            }
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_FRONT_CAMERA,
                            preview,
                            analysis
                        )
                    }.onFailure {
                        AsisLog.w("Failed to bind enroll camera", it)
                        statusText = "Không mở được camera trước (${it.message})"
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
            onDispose {
                runCatching { cameraProvider?.unbindAll() }
                runCatching { executor.shutdownNow() }
            }
        }
    }

    val currentPrompt = if (enrollCount < anglePrompts.size) {
        anglePrompts[enrollCount]
    } else {
        "Đã đủ 5/5 góc ($enrollCount gốc, $autoCount tự học) — Có thể chụp thêm góc ánh sáng khác"
    }

    Scaffold(containerColor = Color(0xFFFFFDF8)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Chụp mẫu: ${member.name}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                OutlinedButton(onClick = onBack) {
                    Text("Quay lại")
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Tiến độ: ${enrollCount.coerceAtMost(5)}/5 góc (Tổng $sampleCount mẫu — Gốc: $enrollCount • Tự học: $autoCount)",
                    fontWeight = FontWeight.SemiBold,
                    color = if (sampleCount >= 5) Color(0xFF2E7D32) else Color(0xFFE65100)
                )
                Text(
                    text = "Phân bố ánh sáng: Tối $darkCount • Thường $normalCount • Sáng $brightCount",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF546E7A)
                )
                LinearProgressIndicator(
                    progress = { (sampleCount / 5f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = currentPrompt,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFF1565C0),
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (!hasCameraPerm) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Chưa có quyền Camera", fontWeight = FontWeight.Bold, color = Color(0xFFC62828))
                        Button(onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Cấp quyền Camera")
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        factory = { previewView },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFF263238)
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    enabled = hasCameraPerm && !isProcessing,
                    onClick = {
                        val frame = latestFrameRef.get()
                        if (frame == null) {
                            statusText = "Camera chưa sẵn sàng khung hình, thử lại sau 1 giây."
                            return@Button
                        }
                        scope.launch {
                            isProcessing = true
                            try {
                                val sample = container.facePipeline.process(frame)
                                when {
                                    sample == null -> {
                                        statusText = "Không thấy khuôn mặt"
                                    }
                                    sample.quality < 0.20f -> {
                                        statusText = "Đưa mặt lại gần hơn"
                                    }
                                    !FacePipeline.isStraightEnough(sample) -> {
                                        statusText = "Giữ đầu thẳng"
                                    }
                                    else -> {
                                        container.faceEmbeddingDao.insert(
                                            FaceEmbeddingEntity(
                                                memberId = member.id,
                                                vector = FacePipeline.floatArrayToBytes(sample.embedding),
                                                dim = sample.embedding.size,
                                                lightingBucket = sample.lightingBucket.name,
                                                meanLuma = sample.meanLuma,
                                                source = "ENROLL",
                                                quality = sample.quality
                                            )
                                        )
                                        container.faceMatcher.invalidate()
                                        statusText = "Đã lưu mẫu thành công! Ánh sáng: ${sample.lightingBucket.name} (luma=${sample.meanLuma.toInt()})"
                                    }
                                }
                            } catch (t: Throwable) {
                                AsisLog.w("Capture enroll sample failed", t)
                                statusText = "Lỗi xử lý khuôn mặt: ${t.message}"
                            } finally {
                                isProcessing = false
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00)),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isProcessing) "Đang xử lý…" else "Chụp mẫu")
                }

                OutlinedButton(
                    enabled = hasCameraPerm && !isProcessing,
                    onClick = {
                        val frame = latestFrameRef.get()
                        if (frame == null) {
                            testMatchText = "Camera chưa sẵn sàng khung hình."
                            return@OutlinedButton
                        }
                        scope.launch {
                            isProcessing = true
                            try {
                                val sample = container.facePipeline.process(frame)
                                if (sample == null) {
                                    testMatchText = "Thử nhận diện: Không thấy khuôn mặt"
                                } else {
                                    val res = container.faceMatcher.match(sample.embedding)
                                    val nameMap = allMembers.associate { it.id to it.name }
                                    val top1Name = res.top1MemberId?.let { nameMap[it] } ?: "Chưa có dữ liệu"
                                    val recognizedName = res.memberId?.let { nameMap[it] }
                                    val t1 = String.format(Locale.US, "%.2f", res.top1)
                                    val t2 = String.format(Locale.US, "%.2f", res.top2)
                                    testMatchText = if (recognizedName != null) {
                                        "Nhận diện ĐÚNG: $recognizedName (top1=$t1, top2=$t2)"
                                    } else {
                                        "Chưa đạt ngưỡng nhận diện (gần nhất: $top1Name top1=$t1, top2=$t2)"
                                    }
                                }
                            } catch (t: Throwable) {
                                AsisLog.w("Test match failed", t)
                                testMatchText = "Lỗi thử nhận diện: ${t.message}"
                            } finally {
                                isProcessing = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Test nhận diện ngay")
                }
            }

            if (sampleCount > 0 || autoCount > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (autoCount > 0) {
                        OutlinedButton(
                            enabled = !isProcessing,
                            onClick = {
                                scope.launch {
                                    container.faceEmbeddingDao.deleteAutoByMember(member.id)
                                    container.faceMatcher.invalidate()
                                    statusText = "Đã xóa $autoCount mẫu tự học của ${member.name}."
                                    testMatchText = null
                                }
                            }
                        ) {
                            Text("Xóa mẫu tự học ($autoCount)")
                        }
                    }
                    if (sampleCount > 0) {
                        OutlinedButton(
                            enabled = !isProcessing,
                            onClick = {
                                scope.launch {
                                    container.faceEmbeddingDao.deleteByMember(member.id)
                                    container.faceMatcher.invalidate()
                                    statusText = "Đã xóa các mẫu cũ của ${member.name}, bạn có thể chụp lại từ đầu."
                                    testMatchText = null
                                }
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFC62828))
                        ) {
                            Text("Xóa tất cả mẫu mặt")
                        }
                    }
                }
            }

            testMatchText?.let { msg ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        modifier = Modifier.padding(12.dp),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
