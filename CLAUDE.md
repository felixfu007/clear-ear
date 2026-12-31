# CLAUDE.md

Clear Ear：Android 環境聲音放大實驗程式（Java、無第三方依賴、minSdk 26 / targetSdk 35）。
麥克風收音 → DSP（高通、三段 EQ、增益、壓縮、±0.25 FS 限幅）→ 耳機輸出。

## 協作方式（雲端無本機記憶，以此為準；細節見 `docs/交接手冊.md` §3）
- 一律用台灣繁體中文回覆；使用者不是程式人員，回報與選項用白話、講對聽感/安全的影響。
- 主管自主運作：只有不可逆、花錢、改產品方向三類事先問；收工如實更新日誌與 backlog 後 commit + push。
- 倉庫為 PUBLIC：使用者個人健康/身分資料絕不寫入 repo、docs、commit。

## 必讀文件
- `docs/交接手冊.md` — 2026-12-28 由本機轉到線上開發；**第一次在新環境開工先讀完**（含環境差異）。
- `docs/進度日誌.md` — **每次開工先讀最新一筆**（含下次開工順序）；每次收工前由主管更新。
- `docs/backlog.md` — 待辦與優先序，狀態隨進度即時更新。
- `docs/系統規格書.md` — 系統行為的唯一契約（As-Built）。
- `docs/團隊守則.md` — 團隊編制、安全紅線、Definition of Done。**所有變更一律遵守。**

## 團隊派工（.claude/agents/）
- `android-platform`：MainActivity / HearingService / Manifest / Gradle。
- `audio-dsp`：AudioEngine / AudioProcessor——**唯一**可修改音訊路徑的角色。
- `test-engineer`：tests/、建置與回歸驗證。
- `safety-reviewer`：唯讀守門員；觸及音訊路徑、音量、路由、權限的變更合併前**強制**審查。
- `docs-keeper`：README / docs 與程式碼同步。
- `hearing-health-advisor`：聽力健康顧問（唯讀諮詢）；新功能構想、DSP 參數預設值、涉聽力/健康的文字，**先**諮詢其出具醫療器材邊界判定與科學意見；判定「越界」的構想未經主管裁決不得開發。顧問意見不取代 safety-reviewer 的工程審查。
- `ux-designer`：UI/UX 與視覺設計師（兼無障礙把關）；介面變更先出設計規格（`docs/design/`，含 WCAG 對比與 TalkBack 檢核），實作仍由 android-platform 執行，設計師驗收。不寫 Java。
- `release-engineer`：建置與發佈工程師；release buildType/簽章流程/R8、CI（.github/workflows/）、版本號與 tag、發佈前檢查清單（docs/release/）。keystore 與密碼絕不入版控，正式金鑰由使用者本人持有。不寫應用邏輯。

## 安全紅線（摘要，全文見團隊守則 §2）
1. 路由確認前只准寫入靜音。
2. ±0.25 FS 硬限幅不得移除、放寬、繞過。
3. 斷線/路由變更/焦點喪失必須停止並 flush。
4. 主迴圈路由驗證與 trackLock 寫入綁定不得拆解。
5. 無網路、不錄存、廣播限本套件。
紅線測試（限幅輸出 ≤ 8192）不得刪除或弱化。

## 建置與測試
- 建置：`gradlew.bat assembleDebug`（JDK 17；Linux 為 `./gradlew assembleDebug`，需 Android SDK 35，環境不具備時以 GitHub Actions CI 結果為憑據）。
- JVM 測試：
  `javac -encoding UTF-8 -d build/test-classes app/src/main/java/com/clearear/AudioProcessor.java app/src/main/java/com/clearear/AudioCleanup.java app/src/main/java/com/clearear/NoiseSuppressorController.java app/src/main/java/com/clearear/ControlLimits.java tests/com/clearear/AudioProcessorTest.java`
  `java -cp build/test-classes com.clearear.AudioProcessorTest`
  `javac -encoding UTF-8 -d build/test-classes-stop app/src/main/java/com/clearear/StopMessages.java app/src/main/java/com/clearear/NoiseSuppressorController.java app/src/main/java/com/clearear/AudioCleanup.java tests/com/clearear/StopMessagesTest.java`
  `java -cp build/test-classes-stop com.clearear.StopMessagesTest`
  `javac -encoding UTF-8 -d build/test-classes-buffer app/src/main/java/com/clearear/OutputBufferTuner.java tests/com/clearear/OutputBufferTunerTest.java`
  `java -cp build/test-classes-buffer com.clearear.OutputBufferTunerTest`
  `javac -encoding UTF-8 -d build/test-classes-limits app/src/main/java/com/clearear/ControlLimits.java app/src/main/java/com/clearear/AudioProcessor.java tests/com/clearear/ControlLimitsMigrationTest.java`
  `java -cp build/test-classes-limits com.clearear.ControlLimitsMigrationTest`
  `javac -encoding UTF-8 -d build/test-classes-session app/src/main/java/com/clearear/SessionGainState.java app/src/main/java/com/clearear/ControlLimits.java app/src/main/java/com/clearear/AudioProcessor.java tests/com/clearear/SessionGainStateTest.java`
  `java -cp build/test-classes-session com.clearear.SessionGainStateTest`
  `javac -encoding UTF-8 -d build/test-classes-mic app/src/main/java/com/clearear/MicSilenceGuard.java app/src/main/java/com/clearear/AudioCleanup.java app/src/main/java/com/clearear/StopMessages.java app/src/main/java/com/clearear/NoiseSuppressorController.java tests/com/clearear/MicSilenceGuardTest.java`
  `java -cp build/test-classes-mic com.clearear.MicSilenceGuardTest`
  `javac -encoding UTF-8 -d build/test-classes-tone app/src/main/java/com/clearear/SustainedToneMonitor.java app/src/main/java/com/clearear/SustainedToneNotice.java app/src/main/java/com/clearear/AudioProcessor.java tests/com/clearear/SustainedToneTest.java`
  `java -cp build/test-classes-tone com.clearear.SustainedToneTest`
  `javac -encoding UTF-8 -d build/test-classes-lower app/src/main/java/com/clearear/AutoLower.java app/src/main/java/com/clearear/SustainedToneMonitor.java app/src/main/java/com/clearear/SustainedToneNotice.java app/src/main/java/com/clearear/AudioProcessor.java tests/com/clearear/SustainedToneTest.java tests/com/clearear/AutoLowerScenarios.java tests/com/clearear/AutoLowerTest.java`
  `java -cp build/test-classes-lower com.clearear.AutoLowerTest`
  `javac -encoding UTF-8 -d build/test-classes-card app/src/main/java/com/clearear/SustainedToneCard.java app/src/main/java/com/clearear/SustainedToneNotice.java app/src/main/java/com/clearear/SustainedToneMonitor.java app/src/main/java/com/clearear/ControlLimits.java app/src/main/java/com/clearear/AudioProcessor.java tests/com/clearear/SustainedToneCardTest.java`
  `java -cp build/test-classes-card com.clearear.SustainedToneCardTest`
- 藍牙、路由時序、實際音量無法在模擬器驗證——報告中明列「需實機驗證」。
