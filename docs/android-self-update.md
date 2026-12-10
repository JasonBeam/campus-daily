# 应用内自更新（Android）

本应用为 Android 端提供“双通道检查 → 国内直链下载 → 完整性与包身份校验 → 用户确认后拉起系统安装器”的自更新链路，并始终保留 GitHub 官方更新通道作为兜底。

---

## 1. 托管信息与职责交接

| 项目 | 说明 |
|---|---|
| 当前国内更新源域名 | `https://arousx.fun/campus-daily/update.json` |
| 维护人 | `@ArousX`（Android 端维护与国内静态托管运维） |
| 兜底更新通道 | GitHub Releases API + `https://jasonbeam.github.io/campus-daily/updates.json` |
| 安装交互原则 | 必须由用户明确点击下载/安装，通过 Android 系统安装器完成；不静默安装，不改变热水/洗衣等业务功能 |

> 说明：本仓库 GitHub Pages 从 `docs/` 发布，现网兜底清单为 `docs/updates.json`。因此**不在 `docs/` 下存放占位 `update.json`**，避免被 Pages 暴露成可误用的正式更新入口；自托管清单结构直接见下文示例。

---

## 2. 双通道版本仲裁与数据流

```text
检查更新（resolveAndroidUpdate）
  ├─ 1. GET https://arousx.fun/campus-daily/update.json（失败/畸形/跨域名返回 null，不中断）
  ├─ 2. GET GitHub Releases API -> 回退 jasonbeam.github.io/campus-daily/updates.json
  └─ 3. 版本仲裁（selectPreferredUpdate）：
        ├─ 两边都可用：
        │    ├─ github.code > selfHosted.versionCode  → 采用 GitHub（防止自托管清单落后时屏蔽新版）
        │    └─ selfHosted.versionCode >= github.code → 采用自托管（同版本优先国内直链下载）
        ├─ 仅自托管可用（如国内无代理访问 GitHub 超时）→ 采用自托管
        ├─ 仅 GitHub 可用（如自托管 404/超时/故障）   → 自动降级回退 GitHub 提示通道
        └─ 两边均不可用                               → 报错并保留上次缓存结果，不误报“已是最新”

下载与安装（ApkInstaller）
  └─ GET apk_url（强制 HTTPS、与清单同域名、禁止重定向）
        ├─ 流式写入私有缓存 cacheDir/updates/update.staging.apk
        ├─ 校验 Content-Length / manifest.size 与上限（200 MB）
        ├─ 强制流式校验 64 位 SHA-256（与 manifest.sha256 一致）
        ├─ 解析 staging APK 校验包身份（包名一致、versionCode == 清单且 > 当前版本、签名证书摘要与当前安装一致）
        ├─ 全部通过后原子重命名为 update.apk；任意步骤失败/取消立即清理临时与目标文件
        ├─ 通过 FileProvider(${applicationId}.fileprovider) 暴露给系统安装器
        └─ ACTION_VIEW + application/vnd.android.package-archive 交由系统安装器确认安装
```

### 安全与信任边界

- **应用侧前置校验**：
  - 清单与 APK 均强制 HTTPS、禁止 HTTP 重定向，且 `apk_url` 必须与 `SELF_HOSTED_MANIFEST` 同域名、以 `.apk` 结尾。
  - `sha256` 为必填字段（64 位十六进制），用于验证传输完整性。
  - 鉴于 `update.json` 与 APK 托管在同一服务器，SHA-256 无法单独证明包来源；因此在交给系统安装器前，客户端会调用 `PackageManager.getPackageArchiveInfo` 强校验 **包名一致（绝不引导安装其他应用）+ `versionCode` 匹配清单且严格递增 + 签名证书 SHA-256 摘要集合与当前已安装应用一致**，点击“安装新版本”前亦会复核文件存在性与身份。
- **依赖 Android 系统校验的范围**：
  - APK 签名块完整密码学验证、安装权限授权（Android 8.0+ `REQUEST_INSTALL_PACKAGES` / `ACTION_MANAGE_UNKNOWN_APP_SOURCES`）、用户交互确认与最终覆盖安装签名兼容性裁决，由 Android 系统安装器最终强制执行。
- **状态一致性保证**：
  - `UpdateState.readyToInstall` 与 `(latestCode, packageSha256, downloadedCode, downloadedSha256)` 强绑定。
  - 重新检查发现更高版本、切换回 GitHub 通道、当前已是最新、下载失败/取消或冷启动重启时，自动失效旧下载状态并清理 `cacheDir/updates/`，防止“安装新版本”指向过期旧包。

---

## 3. 服务器目录布局与清单示例

服务器静态目录 `/campus-daily/` 仅对外开放清单与 `.apk` 文件（其余路径返回 `404`）：

```text
/campus-daily/
├── update.json
└── CampusDaily-<versionName>-code<N>-<debug|release>.apk
```

`update.json` 清单示例（仅作模板参考，请勿把占位文件放入仓库 `docs/`）：

```json
{
  "versionCode": 32,
  "versionName": "0.3.0-alpha30",
  "tag_name": "v0.3.0-alpha30",
  "apk_url": "https://arousx.fun/campus-daily/CampusDaily-0.3.0-alpha30-code32-release.apk",
  "sha256": "0000000000000000000000000000000000000000000000000000000000000000",
  "size": 12345678
}
```

字段说明（亦兼容包裹在 `"release": {...}` 或 `"android": {...}` 内）：

| 字段 | 必填 | 说明 |
|---|---|---|
| `versionCode` | 是 | 整数，必须严格大于当前已装 `BuildConfig.VERSION_CODE` 才会提示更新，且须与 APK 内版本号一致 |
| `versionName` | 否 | 展示用版本号，缺省 `v<versionCode>` |
| `tag_name` | 否 | 兼容 GitHub 风格，缺省 `v<versionName>` |
| `apk_url` | 是 | 标准 HTTPS 直链，与清单同域名、禁止重定向、指向 `.apk` |
| `sha256` | 是 | 64 位十六进制 SHA-256，缺失或非法直接拒绝清单；下载时流式强校验 |
| `size` | 否 | 字节数；与 `Content-Length` 同时校验 |

---

## 4. 跟随 Release 的发布同步流程

每次发布新版 Android APK 时，按以下顺序执行（**务必先核对签名，先传 APK 再更新清单**）：

1. **确认签名与版本号**：
   - 使用项目统一发行签名构建 APK，确认 `versionCode` 严格递增。
   - **重要提示**：如果测试设备之前装过不同签名（如本地 debug 临时测试包），切换正式发行包前需先核对版本号与签名，必要时先卸载旧测试包再装正式包，避免系统覆盖安装失败。
2. **发布 GitHub Release 与更新 `docs/updates.json`**：
   - 确保官方 GitHub 通道可用（兜底基线）。
3. **计算校验值并上传 APK 到国内服务器**：
   ```bash
   sha256sum CampusDaily-<version>-code<N>-<variant>.apk
   stat -c%s  CampusDaily-<version>-code<N>-<variant>.apk
   ```
   - 先将 `.apk` 上传到国内服务器 `/campus-daily/`，验证 `curl -I https://arousx.fun/campus-daily/<apk>` 返回 `200 OK` 且 `Content-Length` 匹配。
4. **原子更新 `update.json`**：
   - 写入临时文件并 `mv` 覆盖 `/campus-daily/update.json`（Nginx 对 `update.json` 返回 `Cache-Control: no-cache, no-store, must-revalidate`）。
5. **发布后自检**：
   - 请求 `https://arousx.fun/campus-daily/update.json` 核对 `versionCode`、`apk_url`、`sha256`、`size` 与实际 APK 一致。

---

## 5. 故障恢复与后续域名迁移

### 故障恢复
- **单次清单写错或上传中断**：客户端会拒绝畸形/校验失败的清单并**自动回退到 GitHub 更新通道**，不会阻塞用户；维护人修复或临时下线 `update.json` 后即可恢复。
- **服务器宕机 / 证书过期 / 域名不可达**：自托管请求在 5 秒超时后静默降级至 GitHub Releases API 与 `docs/updates.json` 兜底，App 照常运行且仍能提示 GitHub 更新。
- **APK 同步滞后于 GitHub Release**：只要 GitHub 通道版本号更高，客户端会自动展示 GitHub 更新，不会被落后的自托管清单屏蔽。

### 后续域名迁移（例如迁至项目自有域名）
1. 在新域名部署相同 `/campus-daily/` 静态目录、HTTPS 证书、限速与 `no-cache` 响应头，并同步最新 APK 与 `update.json`。
2. 修改 `platforms/android/app/src/main/java/com/beamjason/xiaorichang/data/AppUpdates.kt` 中的单一常量：
   ```kotlin
   companion object {
       const val SELF_HOSTED_MANIFEST = "https://<new-domain>/campus-daily/update.json"
   }
   ```
3. 发布迁移版本：同时在**旧域名**保留该迁移版本的 APK 与 `update.json` 过渡一段时间，使老版本用户可以通过应用内自更新平滑升级到指向新域名的新版本；过渡期结束后下线旧域名，尚未升级的极少数旧版将自动回退至 GitHub 通道。

---

## 6. 验证清单与当前验证范围

### 已通过验证
- **单元测试与 Lint**：`SelfHostedUpdateTest` + `AppUpdateFallbackTest` 等全部 JVM 单元测试与 `:app:lintDebug` 通过，覆盖清单解析、跨域名/非 HTTPS/缺 SHA-256 拒绝、双通道版本仲裁（清单落后不屏蔽 GitHub、故障回退、取消透传）、APK 身份与签名不匹配拒装、下载状态与文件一致性（新版覆盖、切换 GitHub、缓存丢失、失败/取消、并发过期回调）。
- **真机实测（Android 16）**：已在 OnePlus Ace 2（PHK110，Android 16）端到端实测从 `code 31` 经 `https://arousx.fun/campus-daily/update.json` 下载、校验并调起系统安装器完成覆盖升级。

### 仍待真机验证范围
- **Android 8–15 真机回归**：尚待在 Android 8–15 机型上实测首次“允许安装未知应用”设置页跳转返回后的自动拉起安装链路。
- **正式发行签名链路**：尚待合入主干后，使用正式发布签名打包并走一轮完整国内服务器 → 真机覆盖升级验证。
