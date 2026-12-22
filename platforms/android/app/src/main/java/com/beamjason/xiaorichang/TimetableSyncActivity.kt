package com.beamjason.xiaorichang

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.data.SecureCredentialStore
import com.beamjason.xiaorichang.data.ThemeStore
import com.beamjason.xiaorichang.net.TimetableSync
import com.beamjason.xiaorichang.net.TimetableRequest
import com.beamjason.xiaorichang.security.SecureStore
import com.beamjason.xiaorichang.ui.NativeTheme
import com.beamjason.xiaorichang.ui.TimetableSyncScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TimetableSyncActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 28 || savedInstanceState != null) {
            finish()
            return
        }
        WebView.setDataDirectorySuffix("timetable")
        val request = TimetableRequest.read(intent.getStringExtra(REQUEST_KIND))
        enableEdgeToEdge()
        setContent {
            val store = remember { ThemeStore(applicationContext) }
            val theme by store.theme.collectAsStateWithLifecycle()
            var status by remember { mutableStateOf("正在连接学校 WebVPN") }
            var completed by remember { mutableStateOf(false) }
            NativeTheme(appTheme = theme) {
                TimetableSyncScreen(status, ::finish, isExam = request == TimetableRequest.EXAMS, completed = completed)
            }
            LaunchedEffect(Unit) {
                try {
                    val account = withContext(Dispatchers.IO) {
                        SchoolSessionRenewer(SecureCredentialStore(SecureStore(applicationContext))).savedAccount()
                    }
                    if (account == null || account.password.isNullOrEmpty() || account.paused) {
                        finishWithError("请先登录学校账号并勾选在本机保存密码")
                        return@LaunchedEffect
                    }
                    TimetableSync.sync(this@TimetableSyncActivity, account, request, isolated = true) { status = it }
                        .fold(onSuccess = { snapshot ->
                            val encoded = snapshot.toString()
                            if (encoded.toByteArray().size > 180_000) {
                                finishWithError("课表数据过大，未覆盖本机课表")
                            } else {
                                completed = true
                                status = if (request == TimetableRequest.EXAMS) "考试安排同步完成" else "课表同步完成"
                                kotlinx.coroutines.delay(550)
                                setResult(RESULT_OK, Intent().putExtra(RESULT_DATA, encoded).putExtra(RESULT_ACCOUNT, account.account)
                                    .putExtra(REQUEST_KIND, request.name))
                                finish()
                            }
                        }, onFailure = { finishWithError(it.message ?: "课表同步失败，请重试") })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    finishWithError("课表同步暂不可用，请稍后重试")
                }
            }
        }
    }

    private fun finishWithError(message: String) {
        setResult(RESULT_CANCELED, Intent().putExtra(RESULT_ERROR, message).putExtra(REQUEST_KIND, intent.getStringExtra(REQUEST_KIND)))
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Every run opens the current vault from disk in a fresh WebView process.
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    companion object {
        const val REQUEST_KIND = "timetable.request"
        const val RESULT_ACCOUNT = "timetable.account"
        const val RESULT_DATA = "timetable.data"
        const val RESULT_ERROR = "timetable.error"
    }
}
