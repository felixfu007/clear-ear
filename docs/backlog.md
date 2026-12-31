# Clear Ear 產品待辦清單（Backlog）

維護者：專案主管 ｜ 建立：2026-12-11 ｜ 狀態值：待辦／進行中／完成／卡關／休眠

## P0 — 立即執行

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 1 | GitHub Actions CI（assembleDebug + 紅線測試） | release-engineer | 完成 | 2026-12-15 push run 49482874615 的 assembleDebug、紅線測試及 assembleRelease（R8）皆成功 |
| 2 | release buildType + R8 設定 | release-engineer | 完成 | release buildType 已套用 R8 與 ProGuard 規則；2026-12-15 CI 及本機 JDK 17 的 assembleRelease 均成功；不含簽章（見 #8） |

## P1 — 下一批

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 3 | 無障礙設計規格：contentDescription/TalkBack、WCAG 對比驗算、觸控目標、200% 字級版面 | ux-designer → android-platform | 進行中 | 設計與 MainActivity 實作完成；安全／UX 靜態複審通過。API 34 模擬器量得按鈕 56dp、SeekBar 48dp，200% 字級及橫向可垂直捲動至警語；TalkBack 僅部分節點焦點觀察、遍歷不完整且無語音驗證，未判任何 A11Y 項目通過。實機清單已補 A6 TalkBack 操作步驟；Pixel 9 實機語音、對比與其他項目仍待驗收 |
| 4 | 自有 App 啟動圖示與通知單色圖示（vector） | ux-designer → android-platform | 進行中 | Vector 資源已建立、manifest／通知已接線；debug／R8 build、lint 與靜態審查通過，最新 debug 與 unsigned R8 release APK 的 `aapt dump resources` 均含 launcher foreground、monochrome、notification 及 launcher 資源。API 34 模擬器曾呈現主題式圖示；實機清單已補 A7 通知檢查，但不得為了驗證通知而單獨啟動收音；通知實機外觀仍待驗收 |
| 5 | 實機驗證清單文件化（docs/release/device-checklist.md） | test-engineer | 完成 | 清單已建立；列出權限/API、路由、斷線、焦點、音量／SPL、延遲、回授、背景及隱私的測試步驟。未執行任何實機測試 |
| 6 | 發佈前檢查清單文件化（docs/release/release-checklist.md） | release-engineer | 完成 | 已建立內部測試與外部分發雙閘門；外部分發預設封鎖，需另經範圍／監管、聲學證據、審查與使用者批准 |
| 10 | 雜音／延遲原因分析及內建降噪可行性 | audio-dsp → test-engineer → safety-reviewer | 進行中 | Debug-only、預設關閉的內部 NoiseSuppressor 測試開關已實作；2026-12-16 lint、`assembleDebug`、含 R8 的 `assembleRelease`、JVM 測試（`-encoding UTF-8`）及 `git diff --check` 通過，完整安全審查 APPROVE WITH NITS（無阻擋項）。第一輪建議（失敗型別、清理例外記錄、Error 不卡 stopping、CI 編碼、release 不得 debuggable、規格書 1.1）已修正、重新驗證並二次審查 APPROVE WITH NITS；剩餘小項見 #11。待辦：Pixel 9 預設值基線與開關實機比較。未使用模擬器或實體裝置；實機比較仍須先完成預設值基線與原因分析。不得宣稱產品就緒或 NoiseSuppressor 實際效果已驗證 |
| 11 | 第二輪安全審查非阻擋建議 | audio-dsp／android-platform／ux-designer → safety-reviewer | 完成 | 2026-12-17 全數處置：releaseOutput 順序、單參數 onStopped 移除、三種 Failure 文案分支、測試區取消 live region、Switch 色、stopFatal、volatile。clean lint／debug／release（R8）、JVM 測試通過；safety-reviewer APPROVE WITH NITS；規格書升 1.2。殘留 NITS 見 #15 |
| 15 | 第三輪審查非阻擋建議 | audio-dsp／android-platform | 完成 | **2026-12-23 收尾**：MainActivity 遷移決策抽成 ControlLimits.migrateConservative（行為等價）＋ControlLimitsMigrationTest（15 方法、oracle 窮舉 3216 組、11 突變）、CI 獨立步驟；safety-reviewer APPROVE WITH NITS。規格 §4.3 0 dB 理由經查 commit 無記錄，改記「設計理由未記錄」＋觀察行為（`abfb0b0`）。已知行為不改：restored>12 原樣帶入 C-5 文字（可達 MAX_VALUE，僅影響顯示、來源為本 App saved state）。實機待驗：升級首次啟動 C-5、旋轉保留。更早處置——**2026-12-23 處置**（`1c22974`、`5c7e97a`、`419cb12`）：刪 ControlPreferences clamp()＋範圍別名；completeEngineStop 抽為純 Java StopMessages（保守 default）＋17 支 JVM 測試、CI 獨立步驟；pause Error 時 reason 重複句已於 AudioCleanup.stopMessage 逐句去重；mono process() 註解已加；規格書 1.6。剩：規格 §4.3「非法參數改為 0 dB」理由、MainActivity 遷移路徑不經 resolve。以下為原紀錄——~~pauseAndFlush 中 pause 拋 Error 會跳過 flush~~（2026-12-17 已修，含測試）；另 #13 審查 NITS：非法參數改為 0 dB 而非靜音的理由宜寫入規格 §4.3；pause 失敗後 flush 可能為 no-op（實際仍靠 release）。剩：pause Error 時 reason 可能重複一句；completeEngineStop 的 enum switch 無 default 不會警示新列舉值；HearingService 文案組合無 JVM 測試；（#14 審查 NIT）mono `process()` 現只作測試參考路徑，宜加註解：刪除前須把 `testStereoWorstCaseStaysUnderMonoAndCeiling` 改為直接斷言 ≤ 8192＋絕對衰減比例；~~（#16 審查 NITS）兩處組裝飄移風險、缺 JVM 測試~~（2026-12-22 已做：抽出純 Java ControlLimits＋5 支 JVM 測試含 boolean 參數對調偵測與極值紅線，CI 編譯清單同步；safety-reviewer APPROVE WITH NITS）；服務冷啟動首次讀偏好在主執行緒（影響可忽略）；ControlPreferences 的 clamp() 與範圍別名常數已無呼叫者，宜刪除；MainActivity 遷移路徑不經 resolve，JVM 測不到 |
| 12 | CI Actions 版本升級 | release-engineer | 完成 | 2026-12-17 `b14250c` 升 checkout v7／setup-java v6／setup-gradle v5／setup-android v4（均 node24）；run 49948904884 兩 job 綠燈，日誌無 Node.js 20 字樣；僅剩 setup-android 內部「sdkmanager is deprecated」資訊性警告，不影響。gradle/actions v6 需同意 Gradle 商業條款（快取專有元件），屬使用者決策，暫留 v5 |
| 13 | 安全強化：開始收音淡入＋增益平滑、嘯叫偵測自動降增益、保守模式（放大上限 +12 dB） | audio-dsp／ux-designer → android-platform → safety-reviewer | 進行中 | **2026-12-30 最新**：候選 `36d9565`＋`GX=1` 在模擬中解決兩顆警報、殘響、調幅與遮蔽問題；剩弱嘯叫退步、完整鄰近值與獨立情境驗證，偵測維持關閉。**2026-12-29**：新候選「短脈衝探測」（`1cb534d`，實驗 patch）解決輪流響與警報後接嘯叫；剩兩顆同步響 20/180 例誤確認、T4＋殘響 6/791 例誤確認未過，第二輪待派工，偵測維持關閉。**2026-12-28**：「兩顆失諧警報」情境完成（`019f527`）、根因已找到（三個機制），候選修正未達標，只存成實驗 patch（`996f065`）；使用者裁決**維持關閉、繼續改良、不放寬驗收**。細節見進度日誌 2026-12-28（線上第一日）。以下為先前紀錄——使用者 2026-12-17 選定。**第一步保守模式完成**（2026-12-17）：處理器層夾限（保守 gain ≤12、EQ ±12、NaN/Inf→0）＋ UI 開關（預設開、首次升級一次性下調、開→關畫面內確認、焦點回補）＋偏好值損毀不崩潰；clean lint／debug／release、JVM 測試通過；safety-reviewer APPROVE WITH NITS；UX 驗收符合；規格書 1.3、README 同步。實機待驗 BS-D2/D4/D5/D7、遷移實聽。**第二步淡入＋增益平滑完成**（2026-12-23 `5c7e97a`＋`419cb12`）：路由確認後 0.75 s raised-cosine；放大／平衡／EQ 一階平滑（升 τ 50 ms、降 τ 10 ms，EQ 每 32 樣本重算）；不過衝、保守上限立即夾限；延遲不變；safety-reviewer 兩次 APPROVE WITH NITS；規格書 1.7、README 同步。實機待驗：淡入聽感、滑桿拉鍊聲、保守模式瞬降、低階機 underrun。**第三步嘯叫偵測進行中**（2026-12-24 更新：v0.5 處理器（靜音探測停止驗證、RETRACT、C-4 16 s）經第五輪審查已併入 main `a4deb12`，偵測仍關閉；使用者裁決先不啟用，頻率記憶改良在 `wip/13-feedback-v05`，待解「兩顆失諧警報」衰減後才接線；第二階段前置：規格 1.5、SessionGainState 已完成）。以下為 12-23 紀錄——偵測器 v0.3（兩段式因果確認）已在 main（`9eef84f`、`a9c5cb3`），預設關閉、行為不變；AudioEngine 接線未合併——v0.3 深調幅外來音會誤確認並 S-a 停止，v0.4（`wip/13-feedback-v04`，勿合併）修掉該停止但使真嘯叫停止失效，第三輪 REJECT。下一步：重新設計停止驗證（e_D̂ 穩定性、停止率＋暴露對照）→ 接線 → 第二階段 UI（降值只限本次） |
| 14 | 左右平衡（手動、只衰減、不輸入聽力數據） | audio-dsp／ux-designer → android-platform → safety-reviewer | 完成 | 2026-12-22 safety-reviewer APPROVE WITH NITS（六項安全清單全 PASS、紅線測試未刪改）；docs-keeper 規格書 1.4；本機 JVM 測試、lint、debug／release 建置通過；已合併 main。實機待驗：S-LVL、左右方向、各類耳機立體聲路由、系統單聲道音訊設定、拔線 flush。以下為原實作紀錄——產品方向 B（見決策紀錄 2026-12-17）。程式原在分支 `wip/14-stereo-balance`：processStereo（單聲道鏈一次、L/R 只衰減、各聲道 ±0.25 FS 限幅）、STEREO_TRIM_DB −3、AudioTrack 改 STEREO（緩衝以幀數維持 480 幀）、平衡 UI ±12 dB＋轉介句 B-12；本機 clean lint／debug／release、JVM 測試通過；UX 驗收符合。**待辦**：safety-reviewer 強制審查（因用量上限中斷）、docs-keeper 規格書 1.4（中斷）、合併 main。實機 S-LVL 量測程序已寫於 device-checklist §9（在該分支） |
| 16 | 服務無 Activity 重建時平衡回到 0 dB | android-platform → safety-reviewer | 完成 | 2026-12-22 修正並合併：新增 ControlPreferences（鍵、範圍、預設、型別損毀安全讀取集中一處），HearingService 建立 AudioEngine 前以 load() 覆寫 CONTROLS（只讀、不寫回、不遷移；保守鍵缺失/損毀視為開啟並封頂 12）；MainActivity 委派共用讀取，行為不變。safety-reviewer APPROVE WITH NITS；規格書 1.5；lint／debug／release、JVM 測試通過。NITS 併入 #15。需實機驗證無 Activity 重建情境。原問題——docs-keeper 發現：HearingService 重建時 CONTROLS 預設平衡 0，直到 Activity updateControls 才套用偏好；被調低的一側最多比使用者設定大 12 dB（不超過置中位準、限幅照常，未觸紅線）。待評估：服務啟動時自行讀偏好值，或維持現狀並於 UI 說明。需實機驗證 |
| 17 | 零依賴低延遲：AudioTrack 低延遲模式＋靜音期間縮小輸出緩衝 | audio-dsp → safety-reviewer | 完成 | 規格 1.8 已同步（`e2555bb`）。2026-12-23 `0dcb152`：safety-reviewer APPROVE WITH NITS；OutputBufferTunerTest 20 支、CI 獨立步驟；lint/debug/release 通過。NITS：規格 §4.2/§7 同步（docs-keeper）、加大時系統取整可能略超上限一單位、L239 鎖外讀 underrun 宜加註解。實機待驗：模式是否授予、Log 緩衝值、延遲實測、長時間 underrun。原說明——依 [音訊套件調研](research/音訊套件調研.md) 方案 A。只改 AudioEngine；緩衝調整限預熱靜音期間；Log 記錄實際模式與緩衝。需使用者以有線耳機實測延遲（藍牙延遲無法由 App 改善） |

## P2 — 卡關／休眠

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 7 | DSP 預設值的聽力科學複核（高音 +4 dB、壓縮參數） | hearing-health-advisor | 完成 | 顧問已完成唯讀意見：數位限幅不代表聲壓安全，產品邊界判定為模糊。使用者裁決維持內部實驗用途；不宣稱聽損補償或安全性，DSP 數值未變更 |
| 8 | 正式簽章 keystore | **使用者本人** | 卡關 | 金鑰必須由使用者產生並保管（遺失即失去更新能力）；團隊只建接線流程（keystore.properties + .gitignore） |
| 9 | Play 商店上架工程（AAB、Data Safety、目標 API 政策） | release-engineer + hearing-health-advisor | 休眠 | 等使用者有上架意圖才啟動；上架文案須過醫療邊界審核 |
| 18 | 產品定位改為對外公益的可行性評估 | hearing-health-advisor → 主管 → **使用者** | 進行中 | 使用者 2026-12-28 表達公益方向。**顧問評估完成（同日；非法律意見，條文讀自工具摘要，引用前須核對官方原文）**：A 維持現狀＝邊界內偏模糊；B 公開的一般聲音放大工具、不指向聽障者＝模糊但可管理（顧問建議）；C 以聽障者為對象＝越界，未經食藥署確認前不建議。功能與用途都列入醫療器材判斷，免費或加免責聲明不保證豁免。B 的缺口：食藥署屬性查詢、耳機實際音量量測、嘯叫偵測第二階段與 R-2／R-3／R-4、對外文字審查、正式簽章。README 已加強警語；**使用者裁決 B（2026-12-28）**：README 首段已改。2026-12-29 通知頻道與規格書 1.8.1 用字已改（刪除「協助更清楚地聽到」）。待做：食藥署屬性查詢（使用者本人）、音量量測。補完前不推廣 |
| 19 | 長期目標：做得比 Google 聲音擴大器更好 | 主管統籌；各專家 | 待辦 | 使用者 2026-12-30 提出。[對照與路線](research/與Google聲音擴大器比較.md)：先並排比較建立基準 → #13 嘯叫保護 → #10 平台降噪實測 → 小聲提升調整（先諮詢顧問）。未實測前不得對外宣稱較優 |
| 20 | 麥克風被其他 App／通話／系統靜音時沒有偵測 | audio-dsp → safety-reviewer | **已完成，待實機（清單 C3）** | PR #6 已合併（規格 1.9）；Android 8–9 無法偵測。2026-12-31 safety-reviewer 審比較單時發現：系統只給靜音時 App 仍顯示正在收音，使用者可能因此調高音量，恢復時突然變大聲且不會重新淡入。作法：比照其他中斷，停止並提示（分支 `fix/mic-silenced`） |
| 21 | 「小聲提升」（只提高小聲） | audio-dsp 原型；顧問；ux-designer | 待辦（原型） | [提案](design/quiet-boost-proposal.md)。顧問有條件同意：離線原型可做，接進 App 要等 #13 啟用 |
| 22 | 嘯叫提醒（只提示、不改聲音）＋開始前戴耳機提醒 | ux-designer、顧問、audio-dsp、android-platform → safety-reviewer | 進行中 | 獨立設計審查（2026-12-31）建議的 M1：先交付不改聲音的提醒。M2「長音慢降」**使用者裁決 A（2026-12-31）：同一尖銳聲連續約 5 秒就自動把「放大」降到 0 並可一鍵恢復**，M1 完成後接著做；M3 短脈衝（#13 第四輪）只考一次保密考題，不過就封存，不開第五輪 |

## 決策紀錄
- 2026-12-11：主管裁決 P0 = CI + release 組建，先堵 DoD 漏洞再做功能面；無障礙列 P1 首位（產品性質使然）；美術不設獨立編制、行銷/ASO 不設編制。
- 2026-12-11：簽章金鑰認定為「唯一必須使用者親自執行」事項，其餘皆由團隊自主推進。
- 2026-12-16：使用者決定 Clear Ear 維持內部實驗用途；不對外宣稱聽損補償或聽力安全。顧問指出的數位峰值／實際聲壓界線需在系統規格中明確，DSP 數值不因本次諮詢變更。
- 2026-12-17：經聽力健康顧問判定，使用者裁決產品方向 B：本人自用，可手動調整左右平衡與 EQ，但**不輸入聽力圖、不依聽力數據自動調整、不宣稱補償**。顧問判定越界、不做的項目：依聽力圖產生增益（含 NAL/DSL 驗配公式）、App 內聽力自測、把任何聽力檢查數值直接換算成增益。任何個人健康資料不入版控、不入文件。安全強化優先做 #13。
- 2026-12-17：左右平衡由使用者選擇「App 內做，優先處理」（需改立體聲輸出；合併前必須實機量測單聲道→立體聲是否有 +3 dB 位準差，量測需使用者操作）。顧問意見主管採納：平衡 ±12 dB 只衰減、不允許單耳靜音；保守模式預設開啟，既有 >+12 設定僅在首次升級時降一次；嘯叫採混合模型（引擎 5–10 ms 內暫時壓低 −12 dB，同時永久調低「放大」6 dB，回升不超過新設定值），壓低中持續、60 s 內第 3 次或放大已為 0 仍嘯叫則自動停止；淡入 0.75 s 套用於每次路由確認後的開始。實作順序：保守模式＋處理器夾限 → 立體聲平衡 → 淡入／增益平滑 → 嘯叫偵測，每步獨立 commit 並經 safety-reviewer。
- 2026-12-17：單聲道→立體聲位準差未量測前，使用者選擇保守預設：立體聲路徑一律 −3 dB（`STEREO_TRIM_DB = -3`），最差比現行小 3 dB、不會變大；之後依 device-checklist §9 S-LVL 量測確認後再決定是否改回 0（改回前需量測證據＋safety-reviewer）。S-LVL 所需 debug 測試掛勾（H1–H11）暫不實作。
- 2026-12-23：使用者詢問音質／延遲取捨與第三方套件。調研（[報告](research/音訊套件調研.md)）結論：延遲主因為藍牙；降噪才需以延遲換取，且單通道降噪對清晰度效益有限、可能壓低警報聲。使用者裁決：**維持零依賴，先做方案 A（AudioTrack 低延遲模式＋縮緩衝）**；RNNoise（降噪）與 Oboe（低延遲引擎）暫不做，待有線耳機實測數據後再議（兩者皆需放寬「無第三方依賴」）。
- 2026-12-23：嘯叫偵測（#13 第三步）經顧問指出 12-17 模型會讓煙霧警報在數秒內觸發自動停止（停止後入耳式耳機反而再隔絕 10–30 dB）。使用者裁決**修改 12-17 模型為「先確認再永久降」**：判定後 2 ms 內暫降 −12 dB（不變），再觀察一個迴路延遲以上，麥克風端同頻峰值隨暫降下降才確認為嘯叫，方才永久調低放大 6 dB 並計入 S-a／S-b／S-c 停止條件；峰值不降則視為外來聲音（警報、口哨），快速回升、不永久降、不計數、不停止。D-3 回升 τ 50 ms、D-5 放大 0 dB 仍嘯叫（確認後）直接停止、D-4 自停文案去「已停止。」前綴（ux-designer 定案）。
- 2026-12-23（主管裁決，經顧問）：v0.2 單段確認被 safety-reviewer 與顧問指出漸弱／殘響尾音 100% 誤確認（B-3），改為 v0.3 兩段式因果確認。D-6 −24 dB 深度再確認僅在輸入 ≥ −6 dBFS 或估計輸出 ≥ −18 dBFS 時，失敗退避 1→2→4 s。D-9 所有再確認共用退避，但位準升過深度門檻即重設為 1 s 並用 −24 dB（M1）。D-10 否決「未確認也停止」（維持使用者「停止只在確認後」）；靜音探測兜底待 R-8 實機證實麥克風飽和嘯叫存在再議。藍牙迴路 > 280 ms 下真嘯叫可能永不確認：R-4 實測前不得對外宣稱藍牙下有嘯叫保護，若實測 > 280 ms 提高 D-7 優先序。
- 2026-12-23：深調幅外來音（warble 警報、電話鈴）在模擬中仍約 23% 誤確認（每次放大 −6 dB）。使用者裁決：**接受此殘餘，但嘯叫造成的降值只限本次收音、不寫回偏好值**，重新開始即回到使用者設定（第二階段接線時套用；ux-designer 規格 §4.4「服務寫入偏好」需修訂）。前提仍是「外來音不得導致停止」與「真嘯叫必須能停止」同時成立（v0.4 未達成，見 #13）。
- 2026-12-24（主管裁決，經顧問與 safety-reviewer）：#13 v0.5 改以「停止前靜音探測」驗證（顧問附條件可接受、邊界內：每次 ≤ 2 段靜音、每段 ≤ D̂+40 ms／400 ms、序列 ≤ 1.2 s、恢復不高於確認後位準、斜坡、無提示音、不持久化）。靜音探測判外來時**撤回該次 −6 dB 並解除該音 duck（RETRACT）**——顧問建議、safety-reviewer 第四輪同意（撤回第三輪「照常降值」意見）；只減輕使用者已接受的副作用，不改方向。C-4 單音退避 4 s 起加倍、**上限 16 s**（原 60 s，顧問附條件同意），全域預算任何 60 s 內實際靜音 ≤ 3 s 為硬上限，預算用完只延後探測、不得改走未確認停止。
- 2026-12-24（使用者裁決）：v0.5 啟用後，確認期 −12 dB 暫降會讓 T3/T4 警報響時 64%／88% 的時間被降 ≥ 6 dB（現行 App 偵測關閉、不受影響）；「頻率記憶」可降到約 1–2%，但模擬出現 1 次誤停、同頻警報後真嘯叫最大暴露 2.5 → 10.4 s。使用者選擇**先不啟用、繼續改良**：處理器程式（偵測預設關閉）經審查後可合併 main，AudioEngine 接線待改良版同時達成「警報衰減 ≤ 10%、誤停 0、真嘯叫不退步」才合併。
- 2026-12-24（主管裁決）：第二階段 UI 決策點 D-U1=A（收音中拖動「放大」即成新設定值、清除本次降值）、D-U2=A（服務回報已停止後滑桿回到設定值，配 H-4）、D-U3=B（重新開始以 H-5 非播報提醒）。文案經顧問審定（規格 1.5 §7）。
- 2026-12-28（使用者裁決）：接受 CI 在公開倉庫提供 debug 測試版 APK 下載（任何登入 GitHub 的人可取得，保留 14 天），條件是不得洩漏個人資料與機密。使用者並表示本專案是公開的公益專案，希望幫助有聽力障礙的人（此為當時意向；產品定位已由同日 #18 裁決 B 取代）。此裁決**只**放寬 debug APK 下載；正式對外發佈閘門（release-checklist 第 6 節）、不宣稱聽損補償／聽力安全的限制不變。產品定位是否由「本人自用、內部實驗」正式改為「對外公益」，須先經 hearing-health-advisor 判定醫療器材邊界，再請使用者裁決（見 #18）。
- 2026-12-28（使用者裁決）：#13「兩顆失諧警報錯開響」候選修正未達標，選擇**維持關閉、繼續改良**；否決放寬驗收（約 1/5 時間變小聲）與加長退避（尖銳聲最長約 13 s）。
- 2026-12-28（使用者裁決）：#18 對外定位選 **B：公開的一般聲音放大工具**，不指向聽障者、不宣稱幫助或改善聽力。不輸入聽力圖、不依聽力數據自動調整、不宣稱補償的限制不變。
- 2026-12-28（使用者裁決）：之後的 commit 作者信箱改用 GitHub noreply；不改寫既有歷史。
- 2026-12-31（使用者裁決）：#22 M2 選 **A**：同一窄頻音連續約 5 秒，不分嘯叫或警報，自動把「放大」降到 0 dB 並提供一鍵恢復。已告知代價：連續型警報、汽笛、水壺聲也會變小聲；尖銳聲會先持續約 6 秒；降到 0 後仍可能有尖銳聲。否決「只提醒」與「等能準確分辨再做」。
