package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.net.SchoolAccount
import com.beamjason.xiaorichang.net.SchoolLoginBlock

@Composable
fun SchoolLoginScreen(
    s: CampusUiState,
    padding: PaddingValues,
    onLogin: (account: String, password: String, savePassword: Boolean) -> Unit,
    onClearSavedPassword: () -> Unit,
    onOpenSchoolSite: () -> Unit,
    onUseWebLogin: () -> Unit,
    onDismissError: () -> Unit,
    fromTimetable: Boolean = false
) {
    val saved = s.schoolAccount
    var account by rememberSaveable(saved?.account) { mutableStateOf(saved?.account.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var savePassword by rememberSaveable(saved?.account, saved?.password != null) {
        mutableStateOf(SchoolAccount.savesPasswordByDefault(saved, account))
    }
    val busy = "login" in s.busy
    val focusManager = LocalFocusManager.current
    val autoStatus = saved?.autoLogin(System.currentTimeMillis())

    // Clear password field when server explicitly refused the password (wrong credentials / block).
    LaunchedEffect(s.loginClearPasswordTick) {
        if (s.loginClearPasswordTick > 0) {
            password = ""
        }
    }

    fun submit() {
        val trimmed = account.trim()
        if (busy || trimmed.isEmpty() || password.isEmpty()) return
        focusManager.clearFocus()
        onLogin(trimmed, password, savePassword)
    }

    Page(padding, spacing = 18.dp) {
        if (saved != null && s.campus.configured) {
            Group {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        NativeText("当前账号 ${saved.masked}", style = MaterialTheme.typography.titleMedium)
                        val label = autoStatus?.statusLabel ?: "未开启"
                        Hint("自动续期：$label", error = autoStatus?.isPaused == true)
                    }
                    if (!saved.password.isNullOrEmpty()) {
                        TextButton(onClick = onClearSavedPassword, enabled = !busy) {
                            NativeText("清除已存密码")
                        }
                    }
                }
            }
        }

        Group {
            NativeText(
                if (fromTimetable) "登录学校账号" else "连接校园卡",
                style = MaterialTheme.typography.titleLarge
            )
            Hint(
                if (fromTimetable) "登录一次即可同时打通课表、考试和校园卡，账号密码与学校官网相同，仅本机加密保存。"
                else "登录一次即可同时用于校园卡与课表同步，账号密码与学校官网相同，仅本机加密保存。"
            )

            OutlinedTextField(
                value = account,
                onValueChange = { next ->
                    savePassword = SchoolAccount.savePasswordAfterEdit(savePassword, account, next, saved)
                    account = next
                    if (s.loginError != null) onDismissError()
                },
                label = { NativeText("学号") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Next
                ),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = password,
                onValueChange = { next ->
                    password = next
                    if (s.loginError != null) onDismissError()
                },
                label = { NativeText("密码") },
                singleLine = true,
                enabled = !busy,
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }, enabled = !busy) {
                        Icon(
                            imageVector = if (passwordVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth()
            )

            val showSaveCheckbox = s.loginBlock?.needsSchoolSite != true
            if (showSaveCheckbox) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { savePassword = !savePassword }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = savePassword,
                        onCheckedChange = { savePassword = it },
                        enabled = !busy
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        NativeText("保存密码，登录过期时自动续期", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Hint("密码仅加密保存在本机安全存储中，不会上传。不保存时会话过期需手动重新登录。")
                    }
                }
            }

            s.loginError?.let { err ->
                Hint(err, error = true)
            }

            if (s.loginBlock?.needsSchoolSite == true) {
                OutlinedButton(
                    onClick = onOpenSchoolSite,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    NativeText("前往学校官网")
                }
            }

            ActionButton(
                text = if (busy) "正在登录…" else "登录",
                enabled = !busy && account.isNotBlank() && password.isNotEmpty(),
                busy = busy,
                onClick = ::submit
            )
        }

        Group {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    NativeText("遇到验证码或官网异常？", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Hint("也可使用学校官方网页登录（不会保存密码）。")
                }
                TextButton(onClick = onUseWebLogin, enabled = !busy) {
                    NativeText("网页登录")
                }
            }
        }
    }
}
