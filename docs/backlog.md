# Clear Ear 產品待辦清單（Backlog）

維護者：專案主管 ｜ 建立：2026-12-11 ｜ 狀態值：待辦／進行中／完成／卡關／休眠

## P0 — 立即執行

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 1 | GitHub Actions CI（assembleDebug + 紅線測試） | release-engineer | 進行中 | ci.yml 已建立；待首次 push 實跑驗證綠燈 |
| 2 | release buildType + R8 設定 | release-engineer | 進行中 | proguard-rules.pro 已建立；build.gradle 編輯被權限拒絕**未套用**，待放行收尾；不含簽章（見 #8） |

## P1 — 下一批

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 3 | 無障礙設計規格：contentDescription/TalkBack、WCAG 對比驗算、觸控目標、200% 字級版面 | ux-designer → android-platform | 待辦 | 聽輔產品的無障礙是品質問題；先規格後實作，設計師驗收 |
| 4 | 自有 App 啟動圖示與通知單色圖示（vector） | ux-designer → android-platform | 待辦 | 現用系統預設圖示；避免醫療暗示圖像 |
| 5 | 實機驗證清單文件化（docs/release/device-checklist.md） | test-engineer | 待辦 | 路由、斷線、藍牙延遲、音量、嘯叫——目前只存在守則文字中，須成為可打勾清單 |
| 6 | 發佈前檢查清單文件化（docs/release/release-checklist.md） | release-engineer | 待辦 | 守則 §3 的出版關卡落地 |

## P2 — 卡關／休眠

| # | 項目 | 負責 | 狀態 | 說明 |
|---|---|---|---|---|
| 7 | DSP 預設值的聽力科學複核（高音 +4 dB、壓縮參數） | hearing-health-advisor | 待辦 | 低風險但值得一次完整複核，產出意見書 |
| 8 | 正式簽章 keystore | **使用者本人** | 卡關 | 金鑰必須由使用者產生並保管（遺失即失去更新能力）；團隊只建接線流程（keystore.properties + .gitignore） |
| 9 | Play 商店上架工程（AAB、Data Safety、目標 API 政策） | release-engineer + hearing-health-advisor | 休眠 | 等使用者有上架意圖才啟動；上架文案須過醫療邊界審核 |

## 決策紀錄
- 2026-12-11：主管裁決 P0 = CI + release 組建，先堵 DoD 漏洞再做功能面；無障礙列 P1 首位（產品性質使然）；美術不設獨立編制、行銷/ASO 不設編制。
- 2026-12-11：簽章金鑰認定為「唯一必須使用者親自執行」事項，其餘皆由團隊自主推進。
