# 应用内自更新（Android）

本应用内置“检查 → 下载 → 校验 → 调用系统安装器”的自更新链路，更新包由你自己的服务器托管。

## 1. 数据流

```
检查更新
  └─ GET  <SELF_HOSTED_MANIFEST>   (默认 https://arousx.fun/campus-daily/update.json)
        ├─ 解析 versionCode / apk_url / sha256 / size
        ├─ versionCode > 本地 BuildConfig.VERSION_CODE  →  提示“发现新版本”
        └─ 失败  →  回退到 GitHub 提示通道（只跳网页，不自动安装）

下载并安装
  └─ GET  apk_url  →  cacheDir/updates/update.apk
        ├─ 校验 size（服务端 Content-Length / manifest.size）
        ├─ 校验 SHA-256（manifest.sha256）
        ├─ FileProvider(${applicationId}.fileprovider) 暴露到 cache-path/updates/
        └─ ACTION_VIEW + application/vnd.android.package-archive 拉起系统安装器
```

- 需要 `REQUEST_INSTALL_PACKAGES` 权限（已在 `AndroidManifest.xml` 声明）。
- Android 8.0+ 首次安装未知来源会跳转 `ACTION_MANAGE_UNKNOWN_APP_SOURCES`，用户授权后自动继续安装。
- APK 只落私有缓存，不进外部存储；每次下载前清空旧包。

## 2. 切换服务器地址

改这一处常量即可（`data/AppUpdates.kt` 底部）：

```kotlin
companion object {
    const val SELF_HOSTED_MANIFEST = "https://arousx.fun/campus-daily/update.json"
}
```

域名必须 HTTPS；`apk_url` 也必须是 HTTPS、与清单同域名、禁止重定向且指向 `.apk`。

## 3. 服务器目录布局

```
/campus-daily/
├── update.json          # 清单，见 docs/update.json 模板
└── CampusDaily-<version>-code<N>-release.apk
```

`update.json` 字段：

| 字段 | 必填 | 说明 |
|---|---|---|
| `versionCode` | 是 | 整数，必须大于当前安装包的 versionCode 才会提示更新 |
| `versionName` | 否 | 展示用，缺省 `v<versionCode>` |
| `tag_name` | 否 | 兼容 GitHub 风格，缺省同 versionName |
| `apk_url` | 是 | APK 的 HTTPS 直链，需 `200` 可 GET、带 `Content-Length` |
| `sha256` | 是 | 64 位十六进制 SHA-256，缺失则拒绝清单；下载时流式强校验，不符即拒绝安装 |
| `size` | 否 | 字节数；无 `Content-Length` 时用于进度/大小校验 |

也支持把上述字段包进 `"release": {...}` 或 `"android": {...}`。

## 4. 发布新版本步骤

1. 构建 APK（`versionCode` 必须递增）：
   ```bash
   cd platforms/android && ./gradlew :app:assembleRelease   # 或 assembleDebug
   ```
2. 计算校验值：
   ```bash
   sha256sum app/build/outputs/apk/release/app-release.apk
   stat -c%s  app/build/outputs/apk/release/app-release.apk   # size
   ```
3. 上传 APK 到服务器 `/campus-daily/`。
4. 按 `docs/update.json` 模板改写 `update.json`（versionCode / versionName / apk_url / sha256 / size），上传覆盖。
5. 客户端下次“检查更新”即能看到并应用内安装。

## 5. 验证要点

| 检查项 | 期望 |
|---|---|
| versionCode 未递增 | 不提示更新 |
| apk_url 是 http 或非 .apk | 清单解析失败，回退 GitHub 通道 |
| sha256 不符 | 下载后拒绝安装，提示“可能被篡改或损坏” |
| 未授权未知来源 | 跳设置页，返回后自动继续安装 |
| 服务器 404 / 超时 | 回退 GitHub 提示通道，不阻塞应用 |
