# AutoApp

[简体中文](README.md) · **English**　｜　[Download APK](https://github.com/KONAPKU0/AutoApp/releases/latest) · [Builds](https://github.com/KONAPKU0/AutoApp/actions) · [Release guide](docs/RELEASING.md)

AutoApp records and replays Android game routines on a virtual display. Record short scripts, arrange them into a flow, and choose which days each script runs. Recording, recognition and playback work on the device without an API key.

**Android 10+ · ARM64 · Requires [Shizuku](https://shizuku.rikka.app/) · Simplified Chinese interface**

## 10.0 · Try a section with its flow parameters

New here? [Record a short script](#record-your-first-script), then [put scripts in order](#put-scripts-in-order). If the game is still loading after the last tap, choose **等目标页再结束** to wait for the destination. If the final screen remains unconfirmed, select or capture it under **怎样算成功**.

1. **Check the target.** Save the flow and tap **区间试跑 / 回测** on the entry you want to test. Check its position, target text and loop count. Start with **区间历史回测** to check local screenshots offline. **运行区间 sends real input to the game.** It runs the section for one round and leaves managed progress unchanged.
2. **Fix recognition.** Open **对照录制、实跑与失败画面** in the step editor. Choose **只换结果参考图** to replace the reference image without changing playback, or **重新选完成标志** to change how the step detects success. For an icon with several appearances, use **保留原图并追加外观** to add a variant. Tap **全部试识别** to check the samples before saving.
3. **Check the order.** After moving entries, open **一周预览**, select a day and tap **用本地样图检查衔接**. One screenshot must match both the previous exit and the next entry. Missing samples show **未验证** (unverified). You can try each entry separately.

Managed progress is tracked by flow entry and effective parameters. At the same position, a default value of A and an explicit A share progress. B has its own progress. Switching back to A restores its progress for the current reset period. Review any unresolved tap in **托管** before continuing.

## 9.0 · Repair a step and try the affected section

Open a script and select consecutive steps under **区间试跑**. The default debug mode taps once per step. **按正式策略试跑** uses configured click counts, retries and timeout jumps. Both modes operate the game and can submit actions, but neither updates daily progress. External return-home scripts and game restarts stay outside the range. Pausing ends a fixed burst of taps.

| Version | What to try |
| --- | --- |
| 8.1 | Choose one click policy under failure handling. Counts include the first tap. An explicit single tap overrides automatic navigation retries. |
| 8.2 | For a simple image tap, point to the correct icon on a failure image or in a burst of three live frames. Check the result before applying it. Scrolled, anchored and multi-template targets still use their own editors. Local recording samples are limited to 24 MiB per script. |
| 8.3 | Compare the original and masked heatmaps, nearby alternatives and the actual tap point. The map uses the primary template at its original scale. Use the recognition test for the full decision including color, fallbacks and model checks. |
| 8.4 | Compare before and after frames in the result editor and select up to four markers. After the last action, optionally wait for the destination and confirm the final screen. |
| 8.5 | Undo the last recorded gesture. In-game effects remain. Multi-select top-level steps to edit delays, timeouts, image thresholds and text matching together. |
| 8.6 | Ordinary and numeric branches may continue, finish the script, skip today, retry on the next remaining run or recheck after a delay. An exit ends the current script including later rounds. Only scheduled automatic runs can arrange a timed recheck within the game day and schedule. Place conditions before resource-consuming actions. |
| 8.7 | Resume queues by task, reviewing edited or disabled entries and retaining verified rounds. An unresolved tap is never automatically sent again. |
| 8.8 | Name text targets and ordinary loop counts in the script parameter editor. Supply values per run or per flow entry, including shared steps. Replaced text disables the old target image fallback. Check search regions and result markers. |
| 8.9 | Today separates earlier completions from skipped work. Open the report for grouped incidents and slow steps. Repeated misses on the same version can indicate a layout change. |
| 9.0 | Optionally keep up to 48 MiB of local evidence from successful runs for missing frames in offline reviews. This is off by default. Samples stay out of script exports and do not override a failed original frame. |

Use 9.0 or later for new scripts. Older versions may ignore parameters or branch rules. Normal playback runs locally.

## 8.0 · Build steps from screenshots and try a section

Start with the target, choose how to find it, then define what should change. Use recorded frames for offline checks. **Live trials, debugging and recording send real input.** Repeated taps can submit an action more than once.

| Version | What to try |
| --- | --- |
| 7.1 | Combine up to four result checks using any or all. Choose appearance, disappearance, or a change in a rectangular area. Sample the original frame for the latter two. If a disabled button keeps its shape, use a color change in its interior. |
| 7.2 | Choose one tap, retry on an unchanged page, keep locating and tapping until the result appears, or send a fixed number at the original hit point. Set a minimum interval and total count including the first tap. Result timeouts have their own policy and pause by default. |
| 7.3 | Build both sides of an ordinary branch from screenshots. Each side can use its own text, image, search area, color filter and threshold. Try both on the same frame to check for overlap. |
| 7.4 | Select a scrollable region, direction and swipe limit. Tap a matching item, a relative offset, or a text button on the same row. When scrolling stops moving the list, lookup continues without additional swipes until timeout. |
| 7.5 | Read a number, compare it, or set a bounded loop count. For 187/240, select the current value and divide by 10 to obtain 18. Variables last for one script round. Unreadable numbers are not treated as zero. |
| 7.6 | Record missing actions at eligible paused targets inside ordinary branches and loops. The demonstration counts for the current pass. After a tap, correct its result without replaying the tap. You can also confirm the result, skip, or explicitly retry an unchanged text or image target once. Edit shared groups and special generated structures in the editor. |
| 7.7 | Select consecutive top-level steps to replay offline or run live. Compare two frames to suggest a starting step. Pause at the end or start recording after a verified finish. Section trials tap once per step, pause on timeouts and do not update daily progress. |
| 7.8 | Enable icon calibration and automatic optimization in image matching settings. AutoApp compares masks across distinct successful examples. The original rule runs first. Inspect or revoke locally validated candidates. |
| 7.9 | Unresolved results hold the affected game while other games can proceed in order. Optional catch-up windows start at the original scheduled time and expire by local midnight. |
| 8.0 | Expand the relevant target, recognition, outcome, timeout or delay settings as needed. Existing rules stay with the step. |

Use 8.0 for scripts with these options. Earlier builds may ignore unfamiliar fields. All of these features work locally without a cloud model.

## 7.0 · Which routines still need your help?

Open **托管 → 执行报告 → 长期验收** (Queue → Run reports → Trends) and choose 7 or 30 days. Each cell represents one game day, using that game's time zone and reset hour. Choose **逐日查看记录** to inspect individual attempts. The report highlights the script and step interrupted on the most days. Open the latest incident at that step to investigate.

Retries add attempts to the same day. Earlier failures and requests for review remain visible. **全自动** means every retained entry for that day completed automatically. Conditions already met, assisted runs and skips have separate labels. A launch alone or a day without records cannot establish completion. All games share a limit of **500 flow entries**, including launches. Older days may be incomplete.

New here? [Record a short script](#record-your-first-script), then [arrange scripts into a flow](#put-scripts-in-order). In the table, **More** means **重新分析、历史与更多** in the script editor.

| Version | How to use it |
| --- | --- |
| 6.1 | For icons on animated backgrounds, wait for the page transition to finish before tapping. The recorder compares frames from the same page before the tap and filters out duplicates and obvious transitions. Capture another sample after recording if prompted. |
| 6.2 | Enable **设置 → 图片匹配 → 自动蒙版** (Automatic masks). The recorder tries crops around stable edges, preserves the tap point and checks colors and nearby rivals on a held-out frame. If the check fails, crop the icon manually or narrow the search area. |
| 6.3 | Open **模拟运行与历史回测** and check the step's **相似模板** (Similar templates) notes. If two different buttons look alike, add a text anchor or narrow the search area. Retrieval runs locally. |
| 6.4 | Fix and save a button, then open **More → 统一目标库 → 查找并回测**. Select steps that pass the offline checks for the same game and display profile. Confirm each update. The steps keep their own tap points, timeouts and completion checks. |
| 6.5 | Save at least two distinct pages in **页面库** in the preview. Under **More → 按已录路径找回页面**, check and approve a recorded navigation route. Set the script to pause on errors and the step to inherit that policy. If an eligible top-level wait or navigation lookup times out before input, recovery can run once per segment for up to three hops. Ambiguous routes pause playback. |
| 6.6 | On a supported claim, dispatch or check-in text tap, choose **⋮ → 已完成时跳过**. Select a recorded frame, capture the finished page or import it. Confirm two page markers and the steps to skip. A “Claimed” row also needs a task name on that row and only covers that item. Skipping a block requires an explicit page-wide status. Two consecutive frames must agree. A timeout pauses playback. |
| 6.7 | After a layout change, open the recorded page in the virtual display and choose **改版适配** in the preview controls. Review the offsets, select steps and keep the page still while tapping **核实并适配**. Two frames must confirm the page markers and a unique target before search areas change. Repeat for each affected page. |
| 6.8 | **设置 → 图片匹配 → 超时后找回偏移的导航按钮** is off by default. Under the default pause policy, eligible navigation text or icons with text anchors get one temporary correction attempt per script. A successful live check permits a real tap. Unclear results pause playback. The script stays unchanged. |
| 6.9 | Use **今日** (Today) to record, review deferred items or pin a script. **运行一次** runs the pinned script independently of the managed queue and its completion records. Follow prompts to review checkpoints or unresolved tasks first. Use **上次中断** to revisit an interruption. |

## 6.0 · Fix the steps that matter first

After recording, open **集中检查 → 优先修复**. Deferred prompts appear first. Choose the highest priority item to edit the exact step, check recognition, save and move on to the next issue. Run an offline simulation when the list is clear. A match on recorded frames cannot guarantee a successful live run.

| Version | Where to start |
| --- | --- |
| 5.2 | The editor suggests previous manual corrections for similar targets in the same game and display profile. Review and save each draft. Disable or clear the local history in Settings. |
| 5.3 | Compare the original, current and proposed masks. The history check holds out a frame and tests competing icons, negative examples and original colors. |
| 5.4–5.5 | Open 模拟运行与历史回测 → 页面关系 for before and after pages and nearby labels. Review similar templates on each step card. |
| 5.6 | Configure post-recording analysis, cache reuse and the daily request limit (default 12). Zero permits only local results and available cache entries. Failed calls, format fallbacks and connection tests count. |
| 5.7 | Open 重新分析、历史与更多 → 查看上次执行路径 to compare branches, iterations and skips with the last verified route. Incident details show matching local evidence. |
| 5.8 | If a top-level lookup times out before input, use 补录 / 关窗 to demonstrate dismissing a notice once. Check its title, close control and destination before allowing reuse. Disable rules in 主页与弹窗. |
| 5.9 | Mask trials are opt-in. Eligible icons require successful samples, a negative check on the destination and two live frames. Trials persist only after result verification. Revoke them per step without changing the script. |

## 5.1 · Scheduled wake and PIN unlock

Save an automatic schedule in **托管 → 定时设置**, then select **设置 PIN** on the schedule card. This optional feature is off by default. It requires a compatible lock screen, Shizuku, and a 4–16 digit device PIN for the primary user. Unlock manually once after reboot. Manual runs, reminders, test notifications and empty queues do not request unlocking.

AutoApp encrypts the PIN locally using Android Keystore and excludes it from script exports. The local Shizuku wake service needs the PIN during unlock. An unattended unlocked phone is accessible to others. Normal system locking applies after the task. An unconfirmed PIN attempt suspends further attempts until you reconfigure it. Turning off the schedule retains the PIN. Select **关闭并删除** to remove it.

Select **测试解锁 → 确认测试**, immediately lock the phone with the power button, then wait about 20 seconds. This one-time test does not launch a game or change your schedule. Avoid overlapping automation apps. If the system input recipient cannot be verified, the run stops.

## 5.0 · Recording and background recovery

| Version | How to use it |
| --- | --- |
| 4.1–4.2 | Recording hints flag missing samples and unchanged results. Icon calibration keeps up to three successful examples with distinct backgrounds on this device. |
| 4.3 | With failure captures enabled, scrub the incident timeline to see touch points and search areas. It holds up to 12 keyframes from the last 10 seconds, subject to storage limits and sensitive-screen filtering. |
| 4.4 | Repair a missing target inside ordinary branches and loops while paused, then resume the current iteration after verification. Recording extra steps during playback remains limited to the top level. Optional mask repair is off by default. It applies to eligible icons only before input, after a timeout, with at least two historical successes. All samples and two current frames must pass. The change lasts for this run only. |
| 4.5 | Save local page examples and check for false matches in the offline simulator. Explore paths through branches and loops under loading, timeout or popup scenarios. Simulated paths send no input and never count as live tests. |
| 4.6 | Managed games run one at a time. After an interruption, review pending items on Today. Recovery checks the game day, versions and configuration. Uncertain input requires review. Stopping explicitly ends recovery. |
| 4.7 | Review affected steps, images and historical results after a game package update. In-game content updates that keep the Android version code cannot be detected automatically. |
| 4.8 | Filter steps without result checks, return to the same review after simulation, and find the next match across branches. |
| 4.9–5.0 | Press Home during playback, then open Settings → Device and notifications → Background diagnostics. The latest interval shows frame reads, changes and scheduling gaps in memory. A timed wait can have no reads, and a static screen can produce identical frames. |

## 4.0 · Check recordings offline and repair paused steps

**One game at a time.** The queue waits for Android to remove the previous virtual display. If removal cannot be confirmed, AutoApp blocks the next launch. Release and debug builds of 4.0 share this limit. Close any active preview in the other build before trying again. Android may still cache a previous game process.

1. **Record and find steps** (3.9). Flag the last tap during recording to review it later. Search by name, recognition text or `#number`, including child actions. Filter for pending issues, missing result checks, optional steps or disabled actions.
2. **Simulate locally** (3.5). Compare the recorded frames with available revisions and incident samples. If the result is visible before a tap, select a marker unique to the destination. Simulation checks both branches and one loop body without launching the game, sending input, invoking AI or changing progress. A still image cannot prove live timing or responsiveness.
3. **Identify states** (3.1, 3.2, 3.4). Save pages with an icon and a separate text anchor. Bind 2–8 pages to a contiguous selection of actions or an explicit skip. Two frames must agree. Ambiguous or timed-out observations pause playback. Test proposed masks against held-out successes and available negative samples. New recordings can preserve distinct touch offsets for text and image matches.
4. **Repair in place** (3.3, 3.6). On eligible top-level lookup timeouts, test the edited target against two live frames. Use it for this run or save the change. Pending taps remain in result verification. Diagnostics compare local evidence and proposed changes. Since 5.6, incident diagnostics are entirely local.
5. **Manage longer runs** (3.7, 3.8). Slow loading and historical timing can extend observation by up to 10 seconds by default. Choose 5 or 20 seconds or disable extensions. Extra time never permits another tap. Optionally defer a missing first entry and continue with other games after confirming home twice, before any input. This is off by default. Unfinished tasks remain visible. Reports distinguish automatic, assisted and conditional completion.

**Mode switch example**　Configure a pure text tap on “Manual” with “Auto” as the result in the same small area, 12–320 pixels wide and 8–150 pixels high. The player skips an already enabled switch. Add a separate wait for the end of the battle. Limited retries require explicit retry eligibility and continued evidence of the unchanged screen and control.

## 3.0 · Today and weekly resets

- Today is the default home screen. Select and order flows in batch management, then run remaining tasks from Today. Progress, incident details and the latest report are grouped by game. Playback keeps the configured order. Estimates use the median of up to five recent successful runs for the same game, script and round count. Incomplete timing data produces no estimate.
- Expand a flow item's conditions to reset verified progress daily or on a chosen weekday at the game's local reset time. The weekday filter controls eligibility. The reset controls how long a verified result counts. Direct flow runs and Run all still repeat verified tasks.
- Switch between simple and professional layouts in settings. The professional layout opens the game library and keeps flows and scripts in the main navigation. Switching layouts preserves batch selection.

## 2.13 · Insert while paused and resume verified progress

For eligible top-level pauses before input, record missing actions in the preview, return to the expected screen and finish the insertion. After verification the current round skips the demonstration and subsequent rounds use the updated script. An optional block can be skipped if its first target is absent for three seconds. Unverified recordings stay separate.

After interruption, return to the expected screen and confirm recovery in the editor. A checkpoint requires the same game day, an unchanged script and two matching frames. Only this script and its remaining rounds resume. Check the rest of the queue separately. Consumed or manually resolved batch checkpoints cannot be reused. Automatic relaunch requires an enabled restart policy, a valid checkpoint and no pending input for this step.

## 2.12 · Recorded loops

Open smart loops in the editor after demonstrating at least two rounds of two to six text actions. The app suggests matching navigation or claim-and-return patterns with verified outcomes. Set a cap within the recorded rounds. Each keeps its own position, delay and result. Missing exact text pauses the run. No retries or extra taps are added.

Claim loops can exit early when two frames show a complete all-claimed or no-rewards message and no claim button. A single claimed row is insufficient. Optional DeepSeek classification runs only on request, sharing action categories, whether positions changed and the round count. Local checks also work offline.

## 2.11 · Page library and notice handling

Name a page in the preview. Two frames must reproduce a local crop and its position relative to a separate text landmark. The editor can insert a wait for that page or use it as a tap result. Each step keeps its own copy.

Recording review can suggest remembering a notice dismissal for this game, making it optional, or ignoring the suggestion. Reuse requires explicit approval. Playback checks the title, close control and return state.

## On-device icon verification and offline retrieval

Local vision is on by default. Test an image step to compare its crop with positive and negative samples. Playback checks only candidates scoring below 94% or with explicit negatives. Reference vectors are cached. The model can veto a match but cannot initiate a tap. Regular image checks remain active if the model is disabled or unavailable.

The APK bundles three icon models, about 4 MiB in total. The 48D model checks candidates during playback. Version 6.3 introduced 576D features from MobileNetV3 Small. Offline simulation and the shared target library prefer those features for similarity search. If either template lacks them, the comparison falls back to the 96D model. Both small models were trained on generated shapes. Simulation indexes up to 256 distinct templates per script. Similarity scores guide review and never authorize taps.

<details>
<summary>Reproduce the model comparison locally</summary>

Install NumPy and OpenCV. From the repository root, evaluate the two small models on synthetic examples. The `--evaluate` flag reads the bundled weights without overwriting them.

```sh
python tools/train_icon.py --evaluate
python tools/train_icon.py --evaluate --search
```

To include MobileNetV3, also install `onnx` and `onnxruntime`. Create `../icon-eval/` outside the repository. Save the full ONNX model from the revision pinned in [third-party notices](THIRD_PARTY_NOTICES.md) as `source.onnx` there. The script checks its digest. The bundled `mobile.onnx` lacks the classification head and cannot serve as the source file.

Place at least eight distinct icons you created in the same directory. Save this example as `samples.json` there. Paths are relative to the manifest.

```json
[{"templates":["a.png","b.png","c.png","d.png","e.png","f.png","g.png","h.png"]}]
```

```sh
python tools/compare_icons.py ../icon-eval/samples.json ../icon-eval/source.onnx
```

The tool alternates icons between two groups. It fits comparison weights on one group and checks retrieval on the other. The fusion score is experimental. Append `--export ../icon-eval/pooled.onnx` to export the feature network. Keep inputs and outputs local. Synthetic results cannot predict accuracy in a specific game.

</details>

## 2.9 · Image matching and exclusions

Choose **对比识别算法** to test template matching, ORB, AKAZE and multiple scales on other images of the same page. Only methods that locate the correct target in every sample qualify. Faster methods take priority. Recording skips extra comparisons when the original rule is stable. Playback tries the backup only on a miss. Descriptor matches must also pass color and position checks. Small icons may lack distinctive features.

Use **添加同位置模板** for alternate appearances and **记为错误目标** for up to three exclusions, such as disabled states. An unsuccessful test can look farther on the same page. Review the location before choosing **采用扩大的搜索范围**. Playback respects the saved search area.

## 2.8 · Shared steps and batch updates

Save a navigation sequence once and reuse it in several scripts.

1. Use **多选与粘贴** to save selected steps as a shared group, or mark a whole script with **设为公共步骤组**.
2. In a regular script for the same game and display configuration, choose **重新分析、历史与更多 → 引用公共步骤**. Pick a group and insertion point.
3. Edit the source once. Choose **批量更新引用**, review the affected scripts and publish to the selected references. Unpublished references keep their previous version. Locally edited children are protected. Detach a reference to keep an independent copy.
4. Use **撤销上次批量操作** to undo the batch. If a destination has changed since publication, use **历史版本** to preview and restore individual revisions.

Shared groups cannot reference one another. Restored references bind to the imported group. Local calibration samples and playback statistics stay on the original device.

## 2.7 · Playback stability

Choose **重新分析、历史与更多 → 运行稳定性与更新检查** to review the last 20 observations per tap or wait, including children. Target and result timeouts are counted separately. Optional skips do not affect the pass rate. Inspect a step to edit its rule or see guidance about verified local samples. You can retest steps affected by failures or a changed game version. Retests use saved screenshots. Use the live display to check the updated game.

After at least three consecutive verified runs on the same game version, adaptive polling uses the median of up to seven recent successes. The first check is immediate. Your timeout, skip and result rules still apply. Turn adaptive polling off in power settings or clear a script's statistics in the stability view. Rule and position changes use separate histories.

## 2.6 · Multiple templates and nearby text

Select **图片** for a tap or wait, draw the primary template and choose **添加同位置模板** to add up to three appearances from the same page. All share the crop size, mask, threshold and tap offset. Choose **关联附近文字** to pair an icon with a distinctive label or row title. Both must match within 16 pixels of their recorded relative positions. Conflicting locations pause playback.

Automatic result checks compare the original screen with later frames and prioritize stable text and position. When the artwork moves, corroborated text can stand alone. Loading, warnings and conflicting evidence require review.

## 2.5 · Repair a missed image tap while paused

Open **异常诊断 → 图标匹配诊断** to compare the original template, the failed crop and match scores. When **应用推荐并继续** is available, AutoApp verifies two live frames, saves a revision and resumes the queue. Stop and undo in the editor to restore the earlier version.

Only a top-level image tap with a recorded crop and explicit result check qualifies. Already dispatched taps, pending actions, manual masks, dialogs, ambiguous icons and changed pages are excluded.

## 2.4 · Post-recording checks

Open **集中检查** (Review) or leave automatic review on after recording. AutoApp checks the recorded action and result, then retests the target on up to two distinct screenshots of the same page. The pass rate excludes the source image. **需核对** flags insufficient evidence, shifted taps and misses. Temporary pre-touch samples stay in memory, capped at 8 MiB.

No game input is sent. Review proposed masks, waits and result checks, deselect unwanted changes and press **一键优化**. A proposed mask must pass on both extra images. Edited and deferred steps stay under your control. Saved changes can be undone in version history.

## 2.3 · Icons on animated backgrounds

Tap as usual. **设置 → 图片匹配 → 自动蒙版** (Automatic masks) is on by default. AutoApp samples up to four frames from the same scene in the three seconds before touch-down. It aligns the icon, tries several crop sizes and matching methods, and favors stable details and contours over moving pixels. Playback preserves your tap offset within the icon.

| Goal | Where to go |
| --- | --- |
| Inspect a match | In the step editor, choose image matching and tap the thumbnail to zoom. Toggle **显示蒙版** to see excluded pixels in red. Compare coverage and scores before and after masking. If only the source frame is available, test against another screenshot of the same page or the live display. |
| Fix an existing template | Choose **生成蒙版** or **重新生成蒙版**, or crop a new frame. Turn off **允许自动蒙版** for a single step. Replacing a hand-drawn mask requires confirmation. |
| Handle a new background | **回放时校准图标** (Playback calibration) is on by default. If an ordinary image tap with an explicit result check misses, AutoApp checks the page, location and uniqueness, then verifies the target on a fresh frame. Uncertain matches follow the existing timeout policy. Only a verified result can save a calibration. Use **套用实机蒙版** to apply it in the editor. |

Calibration leaves the script unchanged. The local cache holds up to three sample frames per target, with a limit of 12 MiB and 96 files per script. It stays out of script exports. Choose **清除图标校准记录** in Settings to clear it. For icons that change shape or look alike, narrow the search area or choose a more distinctive feature.

## 2.2 · Review and editing

Tap **稍后处理** (Review later) while recording. The hint, text candidates and image templates stay with the step. Open **集中检查 → 稍后处理** to choose a candidate directly or edit the step. Saving or canceling an edit returns to Review. **保存并处理下一项** marks the current item resolved even if the target is unchanged, then opens the next one. For recordings made inside a flow, closing the review returns to the flow draft. Hints already discarded by older versions cannot be recovered.

| Goal | Where to go |
| --- | --- |
| Catch missed hints | In Settings, enable live analysis and **自动收集未处理的低可信度提示**. This optional setting is off by default. Collected hints show why they were saved. Explicitly ignored hints stay dismissed. |
| Recheck a target | Choose **重新识别此步** in a tap or wait step. Compare the current rule with matching text, enhanced OCR and image candidates on the same frame. You can also choose a screenshot with the same resolution. Selecting a candidate updates the draft until you save. |
| Fix a nested action | Expand **展开子步骤** in the editor or review and choose **编辑子步骤** at the correct branch or loop path. |
| Test several edits | Select steps under **多选与粘贴** and choose **批量试识别**. The test checks recorded frames in their original context, including nested steps, without touching the game. |
| Revisit AI guidance | Saved notes stay with each step across restarts, renames and reordering. Changes to a target or result mark its note as outdated. Notes are included in script backups and can be read offline. |

## Optional steps and timeout actions

For an occasional announcement, record the close button as a step. Choose **⋮ → 超时处理 → 可选步骤** (Optional step), select **3 秒** and save. AutoApp clicks the button when present and moves on when the lookup times out. Check for the home screen in the following step. The same controls appear in step settings and in **子步骤超时处理** for actions inside branches and loops.

Each lookup can inherit the script policy, pause, skip the current step, skip it plus the next N positions, jump to a specific step, skip the remaining script and rounds, verify home before skipping the script, or stop the whole run. N includes disabled positions and stops at the current block boundary. Direct script skips leave the game on its current page, so check where the next script starts.

**跳转至指定步骤** selects an enabled step later in the same block. The editor shows the destination and adjusts jumps and skip counts when you insert or reorder steps or apply review suggestions. If the target is removed, disabled, moved ahead of the source or moved outside the block, the timeout action changes to pause with a warning. Select a new destination or confirm the pause.

Automatic skips apply only to missing targets. Loading and uncertain results after a tap still require attention. A separate outcome timeout policy is available under tap settings. Single-step tests and debugging pause for inspection. A wait with its own policy runs independently of the preceding tap. Set an explicit result marker on that tap if necessary. A skipped script cannot satisfy a dependency.

## Upgrading from 1.4 to 2.x

**This version starts with a fresh library.** Game profiles, recordings, flows and history from 1.4 are not migrated. To retain older flows, export them before updating and keep the backup for use with the older version.

| Problem | What to do |
| --- | --- |
| OCR includes a changing counter | Pick text from the screenshot and deselect unwanted characters. A tap can match a substring such as “Menu” in “Menu 40”. Completion checks and branches stay strict. |
| The recorded page is still loading | Compare later frames in **集中检查** (Review), or capture the destination again. Pick a marker that appears only after the action. A static frame alone cannot prove readiness. |
| Text is unreadable or a timer changes | Draw a template, preview contrast, inversion, thresholding or stroke changes, then review the automatic mask or paint a mask by hand. Test on a saved, imported or live image. |
| Several scripts share a starting sequence | Copy steps and their assets with **多选与粘贴**. To share future changes, save the selection as a reusable group and reference that script from multiple flows. |
| Resume recording midway | Choose **运行到这里并续录** in a step menu. Recording starts after the endpoint is verified. If the result is uncertain, inspect the preview first. New steps go after the chosen step. |
| Inspect a single action | Select a start point and breakpoints in **断点调试**. Step through, inspect live matches or repair a target before dispatch. A dispatched tap can only be rechecked. |

**Review and image tests do not send touches. Debugging and prefix playback operate the actual game.** Configure local hints, enhancement and review in Settings.

## Record your first script

The library starts empty. Try opening a menu and returning to the home screen first. This gives you a quick way to check that the virtual display and recognition work on your device.

1. Download the APK from [Releases](https://github.com/KONAPKU0/AutoApp/releases/latest) and compare its SHA-256 checksum with the one published for the same release. Install it and start Shizuku. Grant access in the top right of AutoApp and check for **Shizuku 已连接** (connected). Allow notifications to pause, resume or stop a run from the notification shade.
2. Go to **游戏 → 添加游戏** (Games → Add game) and search installed apps by name or package. Tap **启动游戏** (Launch), sign in manually and wait for the home screen to load. The default virtual display is 1280 × 720 in landscape at 160 DPI. Choose a resolution before recording. Existing scripts keep their original display settings.
3. Tap the floating control on the right, then **开始录制** (Start recording). Open a menu, wait for its contents and return home. Tap **结束录制** (Finish). AutoApp records taps, long presses, swipes and multi-touch gestures.
4. In **脚本** (Scripts), review each target and its expected result. Return to the starting screen and try a run. **Test runs perform real actions.** Automatic suggestions filter out sensitive screens. Playback follows your local script and won’t pause solely because it reads “Sign in”, “Buy” or “Confirm”.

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
- **A task needs review.** Open **托管 → 执行报告** (Queue → Run reports) and check the captured screen. Verify what happened in the game before marking the task complete or retrying it.
- **The preview is black or launch fails.** Check that Shizuku is running and access is granted. Some apps restrict virtual displays or screen capture. Power-saving settings can also interrupt background or scheduled runs.

Recognition can make mistakes. Supervise the first run and use automation only where the app and account rules permit it.

## Privacy and data

- **On-device processing.** PP-OCRv5 Mobile runs through ONNX Runtime for Simplified Chinese, Traditional Chinese, Japanese and English. OpenCV handles image matching. Test the four languages in **设置** (Settings). Playback uses no AI requests. The game itself may need network access.
- **Optional DeepSeek assistance.** A key held in Android Keystore encrypts your API key. Live suggestions run locally. Post-recording cloud analysis defaults to off. If enabled, you can select OCR text, button crops or full screenshots along with step parameters. Screenshots can contain account details and chat messages. Connection tests use a synthetic button. You can request analysis of a recorded loop in the editor. Playback, scheduled runs and incident diagnosis never call the cloud service. API charges may apply. Local analysis remains available offline.
- **Backups and issue reports.** Raw recordings, step images and failure captures can contain account details. ZIP backups exported under **设置 → 备份与素材** are **unencrypted** and include recordings and images. They exclude the API key, run history and prior script revisions. Import only trusted backups. Use synthetic examples in bug reports and keep backups, keys and private screenshots out of public issues.

## Build from source

Use JDK 17 or 21 with Android SDK Platform 36, Build Tools 36.0.0, NDK 29.0.14206865 and CMake 3.22.1. Set `ANDROID_HOME` or define `sdk.dir` in your local `local.properties`. The repository includes the Gradle Wrapper and all OCR and icon models. Building the app requires no model training.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

In Windows PowerShell use `.\gradlew.bat`. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The debug application ID is `com.konpaku.autoapp.debug` and the release ID is `com.konpaku.autoapp`.

GitHub Actions builds and tests pushes to `main` and pull requests. A `vX.Y.Z` tag matching the app version triggers signing and publication. See the [release guide](docs/RELEASING.md) for setup.

## License and credits

AutoApp is licensed under [GNU AGPL-3.0](LICENSE). Virtual display, touch mapping, capture and preview components are adapted from [MAA-Meow](https://github.com/Aliothmoon/MAA-Meow). See [third-party notices](THIRD_PARTY_NOTICES.md) for dependency licenses and model sources.
