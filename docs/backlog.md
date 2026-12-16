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
| 11 | 第二輪安全審查非阻擋建議 | audio-dsp／android-platform／ux-designer → safety-reviewer | 待辦 | releaseOutput 改為 pause → flush → 移除 listener → release；移除無呼叫者的單參數 `onStopped`；NOT_DEBUG_BUILD 測試區文字；主狀態與測試區文字重複；Switch 標籤色 #234139；`stop(null)` Error 標 fatal；`output／microphone` 跨執行緒可見性。詳見進度日誌 2026-12-16 第 37 條 |

## P2 — 卡關／休眠

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 7 | DSP 預設值的聽力科學複核（高音 +4 dB、壓縮參數） | hearing-health-advisor | 完成 | 顧問已完成唯讀意見：數位限幅不代表聲壓安全，產品邊界判定為模糊。使用者裁決維持內部實驗用途；不宣稱聽損補償或安全性，DSP 數值未變更 |
| 8 | 正式簽章 keystore | **使用者本人** | 卡關 | 金鑰必須由使用者產生並保管（遺失即失去更新能力）；團隊只建接線流程（keystore.properties + .gitignore） |
| 9 | Play 商店上架工程（AAB、Data Safety、目標 API 政策） | release-engineer + hearing-health-advisor | 休眠 | 等使用者有上架意圖才啟動；上架文案須過醫療邊界審核 |

## 決策紀錄
- 2026-12-11：主管裁決 P0 = CI + release 組建，先堵 DoD 漏洞再做功能面；無障礙列 P1 首位（產品性質使然）；美術不設獨立編制、行銷/ASO 不設編制。
- 2026-12-11：簽章金鑰認定為「唯一必須使用者親自執行」事項，其餘皆由團隊自主推進。
- 2026-12-16：使用者決定 Clear Ear 維持內部實驗用途；不對外宣稱聽損補償或聽力安全。顧問指出的數位峰值／實際聲壓界線需在系統規格中明確，DSP 數值不因本次諮詢變更。
