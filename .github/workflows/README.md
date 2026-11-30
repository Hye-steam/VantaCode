# CI 签名密钥配置

`.github/workflows/android-release.yml` 在打 `vantagate-v*` tag 时自动构建签名
Release APK。构建需要签名密钥，密钥不入库，通过 GitHub Secrets 提供。

## 需要配置的 4 个 Secret

仓库 `Settings → Secrets and variables → Actions → New repository secret`：

| Secret 名称 | 取值 |
|---|---|
| `VG_KEYSTORE_BASE64` | `vanta.keystore` 的 base64 编码（见下） |
| `VG_KEYSTORE_PASSWORD` | keystore 的 `storePassword` |
| `VG_KEY_ALIAS` | 签名 key 的 `keyAlias` |
| `VG_KEY_PASSWORD` | key 的 `keyPassword`（通常与 keystore 口令相同） |

`GITHUB_TOKEN` 由 Actions 自动注入，无需配置。

## 生成 keystore 的 base64

Linux / macOS：

```sh
base64 -w0 vanta.keystore
```

Windows PowerShell：

```powershell
[System.Convert]::ToBase64String([System.IO.File]::ReadAllBytes("vanta.keystore")) | Set-Clipboard
```

输出是单行，整段粘贴进 `VG_KEYSTORE_BASE64`。

## 本地构建不受影响

`keystore.properties` 与 `keystore/` 都在 `.gitignore` 里。`app/build.gradle.kts`
优先读 `keystore.properties`，文件不存在时退回本机固定路径，两条路各自可用。
