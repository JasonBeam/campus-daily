package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamjason.xiaorichang.data.FeedbackRecord
import com.beamjason.xiaorichang.data.TimetableFeedback
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimetableFeedbackSheet(
    openHistoryFirst: Boolean,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var tab by remember { mutableIntStateOf(if (openHistoryFirst) 1 else 0) }
    var category by remember { mutableStateOf("Bug 反馈") }
    var content by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var loadingHistory by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf<List<FeedbackRecord>>(emptyList()) }

    suspend fun loadHistory(markSeen: Boolean, force: Boolean = false) {
        val cached = TimetableFeedback.loadHistoryAsync(context)
        history = cached
        if (cached.isEmpty()) return
        loadingHistory = true
        try {
            var latest = TimetableFeedback.refreshReplies(context, force = force)
            if (markSeen && tab == 1) latest = TimetableFeedback.markAllRepliesSeen(context)
            history = latest
        } finally {
            loadingHistory = false
        }
    }

    LaunchedEffect(Unit) {
        if (tab == 1) history = TimetableFeedback.markAllRepliesSeen(context)
        loadHistory(markSeen = tab == 1, force = false)
    }

    val unread = TimetableFeedback.countUnread(history)
    val historyLabel = when {
        unread > 0 -> "我的记录 ($unread 新回复)"
        history.isNotEmpty() -> "我的记录 (${history.size})"
        else -> "我的记录"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text("意见反馈与 Bug 上报", fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, color = colors.onSurface)
            Spacer(Modifier.height(4.dp))
            Text(
                "反馈仅按随机单号保存在本机，作者回复后可直接在此查看；绝不上传学号、密码、余额、课表或日志。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            RubberSegment(
                items = listOf(
                    RubberSegmentItem(0, "提交反馈"),
                    RubberSegmentItem(1, historyLabel)
                ),
                value = tab,
                onChanged = { next ->
                    tab = next
                    if (next == 1) {
                        scope.launch {
                            history = TimetableFeedback.markAllRepliesSeen(context)
                            loadHistory(markSeen = true, force = false)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                height = 38.dp,
                fontSize = 13.sp,
                radius = 11.dp,
                inset = 3.dp
            )
            Spacer(Modifier.height(14.dp))
            if (tab == 0) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RubberSegment(
                        items = listOf(
                            RubberSegmentItem("Bug 反馈", "Bug 反馈"),
                            RubberSegmentItem("功能建议", "功能建议"),
                            RubberSegmentItem("教务适配", "教务适配")
                        ),
                        value = category,
                        onChanged = { category = it },
                        modifier = Modifier.fillMaxWidth(),
                        height = 36.dp,
                        fontSize = 12.5.sp,
                        radius = 10.dp,
                        inset = 3.dp
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = content,
                        onValueChange = { if (it.length <= 1000) content = it },
                        placeholder = { Text("详细说说你遇到的问题、闪退现象或想要的新功能...") },
                        minLines = 4,
                        maxLines = 6,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.surfaceContainerHighest.copy(alpha = 0.45f),
                            unfocusedContainerColor = colors.surfaceContainerHighest.copy(alpha = 0.35f),
                            focusedBorderColor = colors.primary.copy(alpha = 0.55f),
                            unfocusedBorderColor = Color.Transparent
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("${content.length}/1000", fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.align(Alignment.End))
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = contact,
                        onValueChange = { if (it.length <= 80) contact = it },
                        placeholder = { Text("联系方式（选填；不填也能在「我的记录」查看回复）") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.surfaceContainerHighest.copy(alpha = 0.45f),
                            unfocusedContainerColor = colors.surfaceContainerHighest.copy(alpha = 0.35f),
                            focusedBorderColor = colors.primary.copy(alpha = 0.55f),
                            unfocusedBorderColor = Color.Transparent
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    error?.let {
                        Spacer(Modifier.height(10.dp))
                        Text(it, fontSize = 12.5.sp, color = colors.error)
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            if (submitting) return@Button
                            submitting = true
                            error = null
                            scope.launch {
                                val res = TimetableFeedback.submit(context, category, content, contact)
                                submitting = false
                                if (res.ok) {
                                    content = ""
                                    history = TimetableFeedback.loadHistoryAsync(context)
                                    tab = 1
                                    onMessage(res.message)
                                } else {
                                    error = res.message
                                }
                            }
                        },
                        enabled = !submitting,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        if (submitting) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                        } else {
                            Icon(Icons.AutoMirrored.Rounded.Send, null, Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (submitting) "正在发送..." else "提交反馈", fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                FeedbackHistoryList(history, loadingHistory) {
                    scope.launch { loadHistory(markSeen = true, force = true) }
                }
            }
        }
    }
}

@Composable
private fun FeedbackHistoryList(
    history: List<FeedbackRecord>,
    loading: Boolean,
    onRefresh: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val dark = timetableDark
    val replyHeaderColor = if (dark) Color(0xFF34D399) else Color(0xFF047857)
    val repliedStatusColor = if (dark) Color(0xFF22C55E) else Color(0xFF15803D)
    if (history.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Outlined.MarkChatUnread, null, Modifier.size(36.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.6f))
            Text("暂无本机提交记录", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
            Text("提交反馈后，作者回复会直接同步到这里", fontSize = 12.sp, color = colors.onSurfaceVariant.copy(alpha = 0.78f))
        }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("仅保存在本机 · 共 ${history.size} 条", fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = onRefresh, enabled = !loading) {
                if (loading) CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (loading) "检查中..." else "刷新回复", fontSize = 12.5.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            history.forEach { rec ->
                val shape = RoundedCornerShape(14.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceContainerHighest.copy(alpha = 0.36f), shape)
                        .border(BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)), shape)
                        .padding(14.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            rec.category,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.primary,
                            modifier = Modifier
                                .background(colors.primary.copy(alpha = 0.16f), RoundedCornerShape(50))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(formatIsoShort(rec.createdAt), fontSize = 11.5.sp, color = colors.onSurfaceVariant)
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (rec.hasReply) "已回复" else "等待作者查看",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (rec.hasReply) repliedStatusColor else colors.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(rec.message, fontSize = 13.5.sp, lineHeight = 20.sp, color = colors.onSurface)
                    if (rec.hasReply) {
                        Spacer(Modifier.height(10.dp))
                        val replyShape = RoundedCornerShape(11.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF10B981).copy(alpha = 0.12f), replyShape)
                                .border(BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.32f)), replyShape)
                                .padding(11.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Verified, null, Modifier.size(14.dp), tint = replyHeaderColor)
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    "作者回复" + (rec.repliedAt?.takeIf(String::isNotBlank)?.let { " · ${formatIsoShort(it)}" }.orEmpty()),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = replyHeaderColor
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(rec.reply.orEmpty(), fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurface)
                        }
                    }
                }
            }
        }
    }
}

private fun formatIsoShort(iso: String): String = runCatching {
    val parsed = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.parse(iso.take(19)) ?: return@runCatching ""
    SimpleDateFormat("M/d HH:mm", Locale.getDefault()).format(parsed)
}.getOrDefault("")
