package com.anibox.mobile.ui.profile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.FnSession
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FeedbackClient
import com.anibox.core.network.FeedbackThread
import com.anibox.core.network.FeedbackTicketSummary
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.tvlink.MobileQrScanBus
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 本地工单索引与匿名反馈 ID 存储。
 */
class FeedbackLocalStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getOrCreateAid(): String {
        val exist = prefs.getString("aid", "").orEmpty()
        if (exist.length == 32) return exist
        val next = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("aid", next).apply()
        return next
    }

    fun loadTickets(): List<FeedbackTicketSummary> {
        val raw = prefs.getString("tickets_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    if (id.isNotEmpty()) {
                        add(
                            FeedbackTicketSummary(
                                id = id,
                                title = o.optString("title", "问题反馈"),
                                status = o.optString("status", "open"),
                                updatedAt = o.optLong("ts", 0L),
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun prependTicket(id: String, title: String) {
        val list = loadTickets().filterNot { it.id == id }.toMutableList()
        list.add(
            0,
            FeedbackTicketSummary(
                id = id,
                title = title.take(40),
                status = "open",
                updatedAt = System.currentTimeMillis(),
            ),
        )
        val arr = JSONArray()
        list.take(30).forEach { t ->
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("status", t.status)
                    put("ts", t.updatedAt)
                }
            )
        }
        prefs.edit().putString("tickets_json", arr.toString()).apply()
    }

    fun loadLastContact(): String = prefs.getString("last_contact", "").orEmpty()

    fun saveLastContact(contact: String) {
        val clean = contact.trim().take(80)
        if (clean.isNotEmpty()) {
            prefs.edit().putString("last_contact", clean).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "anibox_feedback_v1"
    }
}

/**
 * 问题反馈弹窗：
 * - 新建反馈：填写问题描述与可选联系方式，自动携带 Android 版本与 App 版本提交至官方工单服务
 * - 我的工单：展示已提交工单列表、服务端最新状态、查看对话记录并追加回复
 */
@Composable
fun FeedbackDialog(
    session: FnSession? = null,
    defaultShader: ShaderPreset = ShaderPreset.OFF,
    hwdecEnabled: Boolean = true,
    onTicketsChanged: (Int) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { FeedbackLocalStore(context) }
    val client = remember { FeedbackClient(bgmSecret = BuildConfig.FNTV_BGM_SECRET) }

    var tabIndex by remember { mutableIntStateOf(0) } // 0: 新建反馈, 1: 我的工单
    var message by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf(store.loadLastContact()) }
    var includeLog by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var tip by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }

    var tickets by remember { mutableStateOf(store.loadTickets()) }
    var activeThread by remember { mutableStateOf<FeedbackThread?>(null) }
    var replyText by remember { mutableStateOf("") }
    var errorRecords by remember { mutableStateOf(CrashHistoryStore.loadRecords(context)) }
    var errorCopiedHint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        errorRecords = CrashHistoryStore.loadRecords(context)
        CrashHistoryStore.markAllRead(context)
    }

    LaunchedEffect(tabIndex, tickets.size) {
        if (tabIndex == 1 && tickets.isNotEmpty()) {
            client.fetchMine(tickets.map { it.id }).onSuccess { statusMap ->
                tickets = tickets.map { t ->
                    val pair = statusMap[t.id]
                    if (pair != null) t.copy(status = pair.first, replyCount = pair.second) else t
                }
            }
        }
    }

    ProfileSubPageScaffold(
        title = if (activeThread != null) "工单对话" else "问题反馈",
        onBack = {
            if (activeThread != null) activeThread = null else onDismiss()
        },
        scrollable = false,
    ) {

            if (activeThread == null) {
                // 分段胶囊
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg2.copy(alpha = 0.65f))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("新建反馈", "我的工单 (${tickets.size})").forEachIndexed { idx, label ->
                        val active = tabIndex == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) palette.bg1 else Color.Transparent)
                                .clickable {
                                    tabIndex = idx
                                    err = null
                                    tip = null
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) palette.text0 else palette.text2,
                            )
                        }
                    }
                }

                if (tabIndex == 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0A84FF).copy(alpha = 0.12f))
                            .clickable {
                                MobileQrScanBus.open(
                                    title = "扫电视报错码",
                                    hint = "请扫描 AniBox TV 报错页或问题诊断页的二维码",
                                    onTicketSubmitted = { tid ->
                                        tickets = store.loadTickets()
                                        onTicketsChanged(tickets.size)
                                        tip = "已代发电视日志工单（工单号 $tid），可在「我的工单」查看回复"
                                    },
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.QrCodeScanner,
                                contentDescription = null,
                                tint = Color(0xFF0A84FF),
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "扫一扫代发电视报错日志",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF0A84FF),
                            )
                        }
                        Text(
                            text = "TV 联动",
                            fontSize = 12.sp,
                            color = Color(0xFF0A84FF),
                        )
                    }

                    OutlinedTextField(
                        value = message,
                        onValueChange = { if (it.length <= 1000) message = it },
                        label = { Text("问题描述或功能建议") },
                        placeholder = { Text("请简要说明遇到的问题、复现步骤或改进建议") },
                        minLines = 4,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    )
                    OutlinedTextField(
                        value = contact,
                        onValueChange = { if (it.length <= 80) contact = it },
                        singleLine = true,
                        label = { Text("联系方式（选填，邮箱或 QQ）") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg2.copy(alpha = 0.50f))
                            .clickable { includeLog = !includeLog }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = includeLog,
                            onCheckedChange = { includeLog = it },
                            colors = CheckboxDefaults.colors(checkedColor = palette.primary),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "附带本机诊断日志（自动脱敏）",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.text0,
                            )
                            Text(
                                text = "包含设备环境、${errorRecords.size} 条报错记录与进程日志",
                                fontSize = 11.sp,
                                color = palette.text2,
                            )
                        }
                    }

                    // 已捕获的软件报错与异常记录预览（点单条可复制详情）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.bg2.copy(alpha = 0.42f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "已捕获报错 (${errorRecords.size})",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                            if (errorRecords.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = "复制全部",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.primary,
                                        modifier = Modifier.clickable {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(
                                                ClipData.newPlainText(
                                                    "AniBox 报错记录",
                                                    CrashHistoryStore.formatAllForExport(context),
                                                )
                                            )
                                            errorCopiedHint = "已复制全部报错记录"
                                        },
                                    )
                                    Text(
                                        text = "清空",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.danger,
                                        modifier = Modifier.clickable {
                                            CrashHistoryStore.clearRecords(context)
                                            errorRecords = emptyList()
                                            errorCopiedHint = "已清空报错记录"
                                        },
                                    )
                                }
                            }
                        }
                        if (!errorCopiedHint.isNullOrBlank()) {
                            Text(errorCopiedHint!!, fontSize = 12.sp, color = palette.success)
                        }
                        if (errorRecords.isEmpty()) {
                            Text(
                                text = "暂无软件报错或异常退出记录",
                                fontSize = 12.sp,
                                color = palette.text2,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 180.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(errorRecords, key = { it.id }) { rec ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(palette.bg1.copy(alpha = 0.78f))
                                            .clickable {
                                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                cm?.setPrimaryClip(
                                                    ClipData.newPlainText(
                                                        "AniBox 报错详情",
                                                        CrashHistoryStore.formatRecordForCopy(rec),
                                                    )
                                                )
                                                errorCopiedHint = "已复制「${rec.kind.label}」详情"
                                            }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = rec.kind.label,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.danger,
                                            )
                                            Text(
                                                text = rec.formattedTime(),
                                                fontSize = 12.sp,
                                                color = palette.text2,
                                            )
                                        }
                                        Text(
                                            text = rec.reason.ifBlank { "未返回附加描述" },
                                            fontSize = 12.sp,
                                            color = palette.text1,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!tip.isNullOrBlank()) Text(tip!!, fontSize = 12.sp, color = palette.success)
                    if (!err.isNullOrBlank()) Text(err!!, fontSize = 12.sp, color = palette.danger)

                    val canSend = !busy && message.trim().length >= 4
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (canSend) palette.primary else palette.primary.copy(alpha = 0.38f))
                            .clickable(enabled = canSend) {
                                busy = true
                                err = null
                                tip = null
                                val content = message.trim()
                                scope.launch {
                                    val logPayload = if (includeLog) {
                                        MobileDiagnosticsCollector.collect(
                                            context = context,
                                            session = session,
                                            shader = defaultShader,
                                            hwdecEnabled = hwdecEnabled,
                                            maxLines = 500,
                                        ).combinedForUpload
                                    } else {
                                        ""
                                    }
                                    client.submit(
                                        message = content,
                                        contact = contact,
                                        aid = store.getOrCreateAid(),
                                        appVersion = BuildConfig.VERSION_NAME,
                                        osDesc = "Android ${Build.VERSION.RELEASE}",
                                        arch = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64",
                                        logText = logPayload,
                                    ).onSuccess { ticketId ->
                                        store.saveLastContact(contact)
                                        store.prependTicket(ticketId, content)
                                        tickets = store.loadTickets()
                                        onTicketsChanged(tickets.size)
                                        message = ""
                                        tip = if (includeLog) {
                                            "反馈与脱敏日志已提交（工单号 $ticketId）"
                                        } else {
                                            "反馈已提交（工单号 $ticketId）"
                                        }
                                    }.onFailure {
                                        val msg = it.message ?: "提交失败"
                                        AppErrorReporter.reportThrowable("反馈", msg, it)
                                        errorRecords = CrashHistoryStore.loadRecords(context)
                                        err = msg
                                    }
                                    busy = false
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(color = palette.primaryOn, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = palette.primaryOn, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("提交反馈", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                        }
                    }
                } else {
                    if (tickets.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("暂无已提交工单", fontSize = 13.sp, color = palette.text2)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(tickets, key = { it.id }) { t ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(palette.bg2.copy(alpha = 0.55f))
                                        .clickable {
                                            busy = true
                                            err = null
                                            scope.launch {
                                                client.fetchThread(t.id)
                                                    .onSuccess { activeThread = it }
                                                    .onFailure { err = it.message ?: "加载对话失败" }
                                                busy = false
                                            }
                                        }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            text = t.title,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.text0,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "工单 ${t.id}",
                                            fontSize = 11.sp,
                                            color = palette.text2,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(
                                                if (t.status == "closed") palette.bg1 else palette.primarySoft
                                            )
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            text = when (t.status) {
                                                "replied" -> "已回复"
                                                "closed" -> "已关闭"
                                                else -> "处理中"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (t.status == "closed") palette.text2 else palette.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!err.isNullOrBlank()) Text(err!!, fontSize = 12.sp, color = palette.danger)
                }
            } else {
                val thread = activeThread!!
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(thread.messages) { m ->
                        val isAdmin = m.role != "user"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isAdmin) palette.primarySoft else palette.bg2.copy(alpha = 0.55f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = if (isAdmin) "开发者回复" else "我",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isAdmin) palette.primary else palette.text2,
                            )
                            Text(
                                text = m.text,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = palette.text0,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = replyText,
                        onValueChange = { replyText = it },
                        singleLine = true,
                        placeholder = { Text("追加补充说明...") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (replyText.isNotBlank() && !busy) palette.primary else palette.primary.copy(alpha = 0.35f))
                            .clickable(enabled = replyText.isNotBlank() && !busy) {
                                busy = true
                                val text = replyText.trim()
                                scope.launch {
                                    client.reply(thread.id, text)
                                        .onSuccess {
                                            replyText = ""
                                            client.fetchThread(thread.id).onSuccess { activeThread = it }
                                        }
                                        .onFailure { err = it.message ?: "回复失败" }
                                    busy = false
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                    ) {
                        Text("发送", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                    }
                }
            }
    }
}
