# Clear Ear 建置與發佈檢查清單

本文件是逐版填寫的檢查清單，不代表任何一次建置、測試、審查或發佈已完成。Clear Ear 目前定位為**內部實驗程式**；本清單將內部測試 APK 準備與任何外部散布分成兩道不同的門檻。

> **外部分發預設禁止。** 未完成本清單「外部分發閘門」全部要求，且未取得使用者明確決策前，不得對外提供 APK/AAB、上架或以公開方式散布。不得宣稱本程式可補償聽力損失、改善聽力或確保聽力安全。數位限幅不代表或量測耳機實際聲壓（SPL），不得據此作安全結論。

> **唯一例外（使用者裁決 2026-12-28）**：CI 可在本公開倉庫提供 **debug 測試版 APK** 下載（保留 14 天，任何登入 GitHub 的人都能取得）。此例外只涵蓋 CI artifact；上架、GitHub Release、正式簽章版及其他散布方式仍須通過第 6 節。提供下載不代表已通過實機、聲壓或安全驗證，也不放寬任何宣稱限制。

## 1. 本次建置紀錄

| 欄位 | 填寫 |
|---|---|
| 版本名稱／版本代碼 |  |
| Git commit／分支 |  |
| 建置日期、執行者 |  |
| 目標用途 | ☐ 內部實驗測試　☐ 外部分發（須另通過第 6 節） |
| CI 執行連結／結果 |  |
| 產物路徑、檔名及 SHA-256（如有） |  |
| APK 簽章狀態／檢查證據 |  |
| 總結 | ☐ 尚未完成　☐ 內部測試就緒　☐ 外部分發閘門全數通過 |

目前規格書記載的基線為 `versionCode 1`／`versionName 1.0`。每次對外發佈須將 `versionCode` 加 1，`versionName` 遵循語意化版本，並建立與版本一致的 annotated Git tag；不得只因本文件存在而視為已建立新版本或 tag。

## 2. 內部實驗測試 APK 就緒閘門

本節全部勾選後，只表示所記錄的建置可供**受控內部測試**；不構成外部散布許可、產品安全認證或聽力安全結論。

### 建置與自動測試

- [ ] 使用 JDK 17 與 Android SDK 35 建置；記錄工具版本及實際指令。
- [ ] GitHub Actions 的 `assembleDebug + 紅線測試` 工作成功；記錄 CI 執行連結及 commit。
- [ ] CI JVM 紅線測試成功：以 `javac` 編譯 `AudioProcessor.java` 與 `AudioProcessorTest.java`，執行 `com.clearear.AudioProcessorTest`；確認硬限幅最惡劣輸入的所有輸出樣本皆 **≤ 8192**。不得刪除或弱化此測試。
- [ ] CI `assembleRelease（R8）` 工作成功；記錄 CI 執行連結及 commit。此為 R8 release 建置證據，不代表實機行為或簽章已驗證。
- [ ] 保存 debug／release 建置輸出、完整錯誤紀錄（若失敗）及產物識別資訊；CI 失敗不得標記通過。
- [ ] 比較 debug 與 R8 release 行為／產物；調查 minify/R8 造成的任何差異。若無法驗證或有差異，記錄限制並停止放行。

### 版本、Manifest、權限與隱私

- [ ] 核對 `versionCode`、`versionName`、`applicationId` 與本次建置紀錄一致；任何對外版本符合「versionCode +1、語意化版本、annotated tag 一致」規則。
- [ ] 檢視合併後 Manifest 與 APK 權限；確認沒有未核准的新增權限或元件匯出範圍變更。依目前規格核對 `RECORD_AUDIO`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MICROPHONE` 及選擇性的 `POST_NOTIFICATIONS`。
- [ ] 確認 release 產物**不可除錯**：debug 專用功能（如 NoiseSuppressor 測試開關，見 `MainActivity`／`AudioEngine`）的 release 守門依賴 `ApplicationInfo.FLAG_DEBUGGABLE`，因此 `app/build.gradle` 的 `release` buildType 不得設定 `debuggable true`（或等效設定），Manifest 亦不得出現 `android:debuggable="true"`。以下列指令確認並記錄輸出（Git Bash，於 repo 根目錄；`assembleRelease` 之後）：
  ```sh
  SDK=/c/Users/felixfu007/AppData/Local/Android/Sdk   # 或 $ANDROID_HOME；路徑依本機而定
  APK=app/build/outputs/apk/release/app-release-unsigned.apk
  # (a) 設定面：release buildType 無 debuggable 設定（預期無輸出）
  grep -n "debuggable" app/build.gradle
  # (b) release merged manifest 無 debuggable（預期輸出 0）
  grep -c "debuggable" app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml
  # (c) 產物面：release APK 無 application-debuggable（預期印出 PASS）
  "$SDK/build-tools/35.0.0/aapt" dump badging "$APK" | grep -q "application-debuggable" && echo "FAIL: debuggable" || echo "PASS: not debuggable"
  ```
  對照：同一指令對 `app/build/outputs/apk/debug/app-debug.apk` 應印出 FAIL（可用於確認指令本身有效）。任一項出現 debuggable 即停止放行，交由 `safety-reviewer` 重新審查 debug 專用功能的守門。
- [ ] 確認沒有網路權限／網路存取、音訊錄存或上傳功能；確認 `allowBackup="false"`、服務非 exported、應用內廣播限於本套件。若程式、Manifest 或依賴使上述界線改變，停止並重新審查。
- [ ] 核對安全警語及免責文字仍清楚呈現：實驗性質、非醫療器材、不能取代聽力檢查或專業助聽器、數位限幅不保證實際音壓安全、聲音不適立即停止，以及藍牙／系統緩衝延遲限制。
- [ ] 使用的任何內部說明、測試邀請或介面文字均未加入聽力損失補償、治療、改善或聽力安全保證等公開宣稱。
- [ ] 內部測試版說明已註明本次建置的**嘯叫偵測狀態**（backlog #13 第三步）：偵測器是否啟用、第二階段（事件接線、UI 同步、文案）是否完成、R-2／R-3／R-4 實機驗證是否完成。未經 R-4 實測，不得寫成藍牙迴路下有嘯叫保護。內部自用測試不受第 6 節嘯叫偵測閘門阻擋；誘發嘯叫的測試依 [`feedback-detection-proposal.md` §5.2](../design/feedback-detection-proposal.md) 安全程序進行（禁止戴耳機）。

### 產物處理與裝置驗證

- [ ] 明確記錄產物類型、路徑、雜湊值及簽章狀態；不可只憑檔名推定已簽章或未簽章。
- [ ] 內部測試限於指定測試人員與受控用途，記錄取得者及分發範圍；不得公開上傳、上架或轉作外部分發（CI debug 測試版 APK 依本文件開頭的例外處理）。
- [ ] 在指定實機安裝本次候選內部測試 APK，核對安裝的 variant／版本，並驗證啟動、權限流程、開始與停止等核心流程；詳細記錄於[實機驗證清單](device-checklist.md)。若候選產物無法按已授權流程安裝，不得自行簽章或繞過檢查，標記未就緒並請使用者決策。
- [ ] 不建立、不匯入、不使用金鑰，不執行簽章，也不嘗試繞過簽章檢查。release APK 若為 unsigned，保持 unsigned；需要簽章或更換正式金鑰時停止，交由使用者本人決定並親自處理。
- [ ] 執行並記錄 [實機驗證清單](device-checklist.md)：路由、斷線、藍牙延遲、音量及清單中適用項目。每項填實際結果與證據；未執行、無法判定不得標為通過。不得以人的耳朵作為聲壓量測工具，也不得把測試結果表述為 SPL 安全證明。
- [ ] 由 `safety-reviewer` 審查本版相關差異；記錄審查者、範圍、結果及紀錄位置。音訊路徑、音量、路由或權限變更須完成強制審查，FAIL 即停止。
- [ ] 文件已同步本次實際建置與限制；如需 release notes，由 `docs-keeper` 撰寫，本角色只負責在獲准的發佈項目中掛載，不自行撰寫商店文案。
- [ ] 所有失敗、未驗證項目、風險及使用者待決事項已如實記錄；沒有以「應該」或未提供證據的推測代替通過結果。

## 3. APK 簽章、金鑰與憑證處理

- [ ] 檢查簽章狀態並記錄證據；簽章狀態未知即停止分發。
- [ ] 不把 keystore、密碼、憑證或簽章材料放入 repo、提交紀錄、CI 設定／輸出或一般文件。
- [ ] 不在 CI 配置正式簽章憑證或密碼；簽章資訊不得由工程師代為建立或保管。
- [ ] 確認 `.gitignore` 涵蓋 `keystore.properties` 及本機簽章材料；`keystore.properties`（如專案未來採用）與所有本機簽章材料須排除於版控。不得為了完成本清單而建立該檔或金鑰。
- [ ] 正式金鑰的建立、保管、備份、使用或更換均由使用者本人決定並親自操作。任何需要新金鑰、正式簽章或無法確認金鑰所有權的情況，立即停止並請使用者處理。

## 4. 版本、文件與批准紀錄

| 檢查項目 | 紀錄 |
|---|---|
| 版本號及 tag 一致性（對外發佈時必填） | ☐ 通過　☐ 不適用　證據： |
| CI debug、JVM 紅線、release-R8 證據 | 連結／識別： |
| safety-reviewer 審查紀錄 | 審查者／日期／位置： |
| 實機驗證清單及未完成項 | 位置／摘要： |
| 警語、免責聲明與隱私核對 | 結果／證據： |
| release notes（docs-keeper 撰寫；對外發佈時） | 位置／狀態： |
| 使用者決策／批准及日期 |  |
| 其他阻擋項、限制或偏差 |  |

## 5. 內部測試停止條件

以下任一項成立，不得標示「內部測試就緒」：CI 或 JVM 紅線測試失敗；R8 release 建置失敗或差異未釐清；Manifest／隱私界線偏離規格；安全警語缺失或弱化；必要審查未完成；實機結果有異常或未如實記錄；產物簽章狀態不明；金鑰或憑證處理不符合本文件。

如實機測試出現不適、異常大聲、嘯叫、非預期喇叭輸出或無法停止，立即停止測試並記錄，不為取得通過而重試危險條件。

## 6. 外部分發閘門（目前封鎖）

**目前決策（使用者 2026-12-28）：方向改為「公開的一般聲音放大工具」，但本節全部完成前仍不進行外部分發；唯一例外是文件開頭的 debug 測試版 APK。** 第 2 節通過不會自動開啟本節。只有使用者明確改變產品方向並批准外部分發評估後，才可逐項處理；以下任一項未完成，均不得外部分發：

- [ ] 使用者明確批准從內部實驗用途進入外部分發評估，並確認目標對象、用途與散布方式。
- [ ] 完成適用範圍及監管邊界審查，記錄適格審查者、依據、未決問題及處理決定；未審查前不得作法律或監管結論，也不得散布。
- [ ] 針對擬定用途、裝置及輸出組合，取得並審查相關聲學證據；證據適切性、方法、限制及未解風險須有紀錄。未完成前不得作 SPL、聽力安全或療效宣稱；本項不是預設的安全認證或通過標準。
- [ ] hearing-health-advisor 完成所有聽力健康相關文字與宣稱的邊界審查；任何越界或邊界模糊內容不得使用，待主管決策並記錄。
- [ ] safety-reviewer 對準備分發的確切版本及差異完成審查並通過；版本建置、紅線測試、R8 建置、實機驗證、警語、隱私及版本/tag 證據全部符合本清單。
- [ ] 嘯叫偵測（backlog #13 第三步）第二階段（事件接線、UI 同步、文案）已完成，且 safety-reviewer 已核准；記錄審查位置。
- [ ] 嘯叫偵測 R-2（誤判／誤確認）、R-3（三種停止與 flush）、R-4（各類耳機確認延遲）實機驗證已依 [`feedback-detection-proposal.md` §5.2](../design/feedback-detection-proposal.md) 完成並記錄結果；未完成即不得外部分發。
- [ ] 對外文件、release notes 與商店文字未宣稱藍牙迴路下有嘯叫保護；R-4 實測前一律不得宣稱（proposal §1.6：藍牙迴路約超過 280 ms 時無法確認嘯叫）。R-4 完成後的任何相關宣稱仍須經 hearing-health-advisor 邊界審查。
- [ ] 使用者本人決定並親自處理正式簽章金鑰及簽章。此角色不建立、不使用金鑰、不簽署產物；未經使用者明確處理的 signed artifact 不得使用。
- [ ] `docs-keeper` 完成適用的 release notes／對外文件；所有公開文字均通過相應審查，且未包含未核准的聽力宣稱。
- [ ] 使用者對具體產物、版本、目標及散布管道作最後明確批准；批准前不得上架、上傳或提供給外部對象。

### 外部分發最終批准

| 欄位 | 填寫 |
|---|---|
| 使用者決策及日期 |  |
| 確切版本／tag／產物雜湊 |  |
| 範圍／監管審查紀錄位置及未決事項處置 |  |
| 聲學證據紀錄位置及限制 |  |
| safety-reviewer／hearing-health-advisor 審查紀錄 |  |
| 嘯叫偵測第二階段核准及 R-2／R-3／R-4 實機紀錄位置 |  |
| 最終批准 | ☐ 未批准（禁止外部分發）　☐ 已明確批准 |

**任何必填項空白、未完成或未獲批准時，最終狀態一律為「禁止外部分發」。**
