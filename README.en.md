# AutoApp

[简体中文](README.md) · **English**　｜　[Download APK](https://github.com/KONAPKU0/AutoApp/releases/latest) · [Builds](https://github.com/KONAPKU0/AutoApp/actions) · [Release guide](docs/RELEASING.md)

AutoApp records and replays Android game routines on a virtual display. Record short scripts, arrange them into a flow, and choose which days each script runs. Recording, recognition and playback work on the device without an API key.

**Android 10+ · ARM64 · Requires [Shizuku](https://shizuku.rikka.app/) · Simplified Chinese interface**

## 2.1 · Optional steps and timeout actions

For an occasional announcement, record the close button as a step. Choose **⋮ → 超时处理 → 可选步骤** (Optional step), select **3 秒** and save. AutoApp clicks the button when present and moves on when the lookup times out. Check for the home screen in the following step. The same controls appear in step settings and in **子步骤超时处理** for actions inside branches and loops.

Each lookup can inherit the script policy (the default for existing 2.0 scripts), pause, skip the current step, skip it plus the next N positions, skip the remaining script and rounds, verify home before skipping the script, or stop the whole run. N includes disabled positions and stops at the current block boundary. Direct script skips leave the game on its current page, so check where the next script starts.

Automatic skips apply only to missing targets. Loading, login checks, and uncertain results after a tap still require attention. Single-step tests and debugging pause for inspection. A wait with its own policy runs independently of the preceding tap. Set an explicit result marker on that tap if necessary. A skipped script cannot satisfy a dependency.

## Upgrading from 1.4 to 2.x

**This version starts with a fresh library.** Game profiles, recordings, flows and history from 1.4 are not migrated. To retain older flows, export them before updating and keep the backup for use with the older version.

| Problem | What to do |
| --- | --- |
| OCR includes a changing counter | Pick text from the screenshot and deselect unwanted characters. A tap can match a substring such as “Menu” in “Menu 40”. Completion checks and branches stay strict. |
| The recorded page is still loading | Compare later frames in **集中检查** (Review), or capture the destination again. Pick a marker that appears only after the action. A static frame alone cannot prove readiness. |
| Text is unreadable or a timer changes | Draw a template, preview contrast, inversion, thresholding or stroke changes, then mask changing areas. Compare multiple frames for a suggested mask. Test on a saved, imported or live image. |
| Several scripts share a starting sequence | Copy steps and their assets with **多选与粘贴**. To share future changes, save the selection as a reusable group and reference that script from multiple flows. |
| Resume recording midway | Choose **运行到这里并续录** in a step menu. Recording starts after the endpoint is verified. If the result is uncertain, inspect the preview first. New steps go after the chosen step. |
| Inspect a single action | Select a start point and breakpoints in **断点调试**. Step through, inspect live matches or repair a target before dispatch. A dispatched tap can only be rechecked. |

**Review and image tests do not send touches. Debugging and prefix playback operate the actual game.** Configure local hints, enhancement and review in Settings.

## Record your first script

The library starts empty. Try opening a menu and returning to the home screen first. This gives you a quick way to check that the virtual display and recognition work on your device.

1. Download the APK from [Releases](https://github.com/KONAPKU0/AutoApp/releases/latest) and compare its SHA-256 checksum with the one published for the same release. Install it and start Shizuku. Grant access in the top right of AutoApp and check for **Shizuku 已连接** (connected). Allow notifications to pause, resume or stop a run from the notification shade.
2. Go to **游戏 → 添加游戏** (Games → Add game) and search installed apps by name or package. Tap **启动游戏** (Launch), sign in manually and wait for the home screen to load. The default virtual display is 1280 × 720 in landscape at 160 DPI. Choose a resolution before recording. Existing scripts keep their original display settings.
3. Tap the floating control on the right, then **开始录制** (Start recording). Open a menu, wait for its contents and return home. Tap **结束录制** (Finish). AutoApp records taps, long presses, swipes and multi-touch gestures.
4. In **脚本** (Scripts), review each target and its expected result. Return to the starting screen and try a run. **Test runs perform real actions.** Avoid purchases, resource spending and account changes.

## Put scripts in order

Give each script one task and return to the same home screen whenever possible. This makes it easier to reorder the steps in your routine or disable a seasonal task without recording everything again.

| Goal | Where to configure it |
| --- | --- |
| Reach the home screen after launch | Create a flow in **流程** (Flows) and select a separate startup script under **启动后先运行**. Leave it empty if the game opens at home. |
| Run different tasks on Monday and Tuesday | Add existing scripts under **执行顺序** (Run order). Set weekdays, repeat counts and the enabled switch for each entry. Check **一周预览** (Week preview) before saving. |
| Run a queue of flows | Select flows in **托管** (Queue) and open **队列预览** (Queue preview). Choose **继续未完成** (Resume unfinished) to skip tasks already verified for the day. |
| Run at a set time | In **托管 → 定时设置** (Queue → Schedule), choose reminders or automatic runs. The trigger uses the phone's clock. Each game's time zone and daily reset hour determine the task date. Automatic runs require exact alarm access and an active Shizuku service. |

You can switch apps during playback. **息屏挂机** (Idle mode) dims AutoApp in the foreground and keeps the device awake. The screen stays on. Double-tap or press Back to leave idle mode.

## Troubleshooting

- **A button appears before it responds.** Set an expected result that appears only after a successful tap, such as the next page's title or an image. AutoApp can then wait for that marker. If the layout changes, re-record a section or restore an earlier script revision.
- **A task needs review.** Open **托管 → 执行报告** (Queue → Run reports) and check the captured screen. Verify what happened in the game before marking the task complete or retrying it. Handle sign-in checks, payments and unfamiliar prompts yourself.
- **The preview is black or launch fails.** Check that Shizuku is running and access is granted. Some apps restrict virtual displays or screen capture. Power-saving settings can also interrupt background or scheduled runs.

Recognition can make mistakes. Supervise the first run and use automation only where the app and account rules permit it.

## Privacy and data

- **On-device processing.** PP-OCRv5 Mobile runs through ONNX Runtime for Simplified Chinese, Traditional Chinese, Japanese and English. OpenCV handles image matching. Test the four languages in **设置** (Settings). Playback uses no AI requests. The game itself may need network access.
- **Optional DeepSeek assistance.** A key held in Android Keystore encrypts your API key. Live suggestions run locally. Post-recording cloud analysis defaults to off. If enabled, you can select OCR text, button crops or full screenshots along with step parameters. Screenshots can contain account details and chat messages. Connection tests use a synthetic button. Manual failure diagnosis sends match status and limited menu labels. API charges may apply. Local analysis remains available offline.
- **Backups and issue reports.** Raw recordings, step images and failure captures can contain account details. ZIP backups exported under **设置 → 备份与素材** are **unencrypted** and include recordings and images. They exclude the API key, run history and prior script revisions. Import only trusted backups. Use synthetic examples in bug reports and keep backups, keys and private screenshots out of public issues.

## Build from source

Use JDK 17 or 21 with Android SDK Platform 36, Build Tools 36.0.0, NDK 29.0.14206865 and CMake 3.22.1. Set `ANDROID_HOME` or define `sdk.dir` in your local `local.properties`. The repository includes the Gradle Wrapper and OCR models.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

In Windows PowerShell use `.\gradlew.bat`. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The debug application ID is `com.konpaku.autoapp.debug` and the release ID is `com.konpaku.autoapp`.

GitHub Actions builds and tests pushes to `main` and pull requests. A `vX.Y.Z` tag matching the app version triggers signing and publication. See the [release guide](docs/RELEASING.md) for setup.

## License and credits

AutoApp is licensed under [GNU AGPL-3.0](LICENSE). Virtual display, touch mapping, capture and preview components are adapted from [MAA-Meow](https://github.com/Aliothmoon/MAA-Meow). See [third-party notices](THIRD_PARTY_NOTICES.md) for dependency licenses and model sources.
