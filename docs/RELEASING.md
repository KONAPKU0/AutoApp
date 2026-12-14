# 发布 AutoApp · Releasing AutoApp

[简体中文首页](../README.md) · [English home](../README.en.md) · [Workflow](../.github/workflows/android.yml)

## 发布前检查

1. 在 `app/build.gradle` 递增 `versionCode`，把 `versionName` 改成三段数字，如 `1.4.0`。提交之前检查暂存区，不要加入个人录制、备份、截图、账号、配置或私钥。请用合成数据编写测试。
2. 用 `git add` 暂存准备发布的修改，然后执行下面的命令。检查工具会核对追踪的文件、Gradle 启动器和 OCR 模型，并检查 APK 内的素材列表。它无法判断源代码里是否写入了隐私信息，请人工复核文本。
3. 推送到 `main`，检查 Actions 的 Android 工作流。工作流运行 JVM 单元测试，编译 Debug、设备测试包和 Release。设备测试需要另行在测试设备上运行。
4. 在通过检查的提交上创建与 APK 版本相符的标签并推送。工作流会校验版本，在独立任务里签名并核对证书，然后把 APK 和 `SHA256SUMS` 发布到 GitHub Releases。普通分支构建和拉取请求不会执行签名步骤。

```sh
git diff --cached --check
python3 tools/check_public.py
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
python3 tools/check_public.py app/build/outputs/apk/release/app-release-unsigned.apk
# Example only. Pick a new version for every release.
git tag -a v1.4.0 -m "AutoApp 1.4.0"
git push origin v1.4.0
```

## Signing and verification

Push the reviewed commit to `main` first. Check the Android workflow, then tag that exact commit with `v` followed by the APK version name. A manual workflow run only builds. Tag pushes run the signing job on a separate runner without checking out the source. It takes the unsigned APK from the build job. Only the release job can write to the repository.

For an independent fork, generate a dedicated PKCS#12 keystore with the alias `autoapp` and use the same strong password for the key and store. Keep an encrypted backup outside the working tree. Configure these **Actions repository secrets** under **Settings → Secrets and variables → Actions**.

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Single-line Base64 of the keystore file |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore and key password |

Use the fingerprint of your own certificate in the workflow and here when maintaining a fork. Keep this key for upgrades. Review all workflow edits before merging and restrict write and tag access to trusted maintainers.

签名文件和密码必须单独备份。仓库只保存公开证书指纹。独立分支发布时请同步更改工作流与本文的指纹。更换签名密钥会影响覆盖升级。

**AutoApp release certificate · 发布证书 SHA-256**

```text
E782294CC54C58D5F1D2674182FA2126A9E0CE587158E0450335180473630E32
```

Download both files from the same release. Compare the APK hash with the checksum file and the signer certificate with the fingerprint above. Use Android SDK Build Tools for `apksigner`.

```sh
sha256sum -c SHA256SUMS
apksigner verify --verbose --print-certs AutoApp-v1.4.0-arm64-v8a.apk
```
