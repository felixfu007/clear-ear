# feedback-scan：嘯叫偵測長時間掃描工具（backlog #13）

JVM 閉迴路掃描 harness，用來產生 `docs/design/feedback-detection-proposal.md` §0.5 的對照數據。
**不在 CI 編譯清單內**，不是 JVM 單元測試的一部分；跑一次要幾分鐘到十幾分鐘（多核心平行）。
模擬模型與 `tests/com/clearear/AudioProcessorTest.java` 的 `FeedbackLoop` 相同：
麥克風 = 外來音 + g × 帶通 3 kHz（Q5 或 Q15）（左聲道輸出延遲 D）+ −70 dBFS 雜訊，麥克風 int16 飽和。
JVM 結果不能取代實機量測（proposal §5.2、R-1..R-9）。

## 建置

在 repo 根目錄（需要 git，會從歷史取出舊版處理器）：

```sh
sh tools/feedback-scan/build.sh
```

- `build/harness/v03`：`a9c5cb3` 的 AudioProcessor（提案 0.3）
- `build/harness/v04`：`wip/13-feedback-v04`（提案 0.4，已否決；分支不存在時略過）
- `build/harness/v05`：工作樹中的 AudioProcessor（含 safety-reviewer 第四輪的重現程式 `Review*.java`）

預設使用 JDK 17（`C:\Program Files\Eclipse Adoptium\jdk-17.0.19.10-hotspot`），可用環境變數 `JDK17_HOME` 覆寫。

## 執行

```sh
java -cp build/harness/v05 com.clearear.FeedbackScan <模式> [參數] [retract|noacc|keep]
```

| 模式 | 內容 |
|---|---|
| `neg 30` | 負向矩陣 1232 例 × 30 s：正弦／方波調幅、成串響調幅警報、線性顫音、trill、同頻隨機階梯。印出各族群的誤確認、**停止數**、驗證次數、靜音、最終降值、**衰減時間占比**（duck、−6 dB 上限、靜音任一生效） |
| `must 15`、`must 90` | 必停矩陣 96 例：Q5/Q15 × 迴路 5/100/200 ms × 超額 6/12/18/24 × 放大 0/18 × EQ 0/+12 |
| `pos 30`、`pos 120` | 擴充矩陣 420 例：Q5/Q15 × 迴路 5–250 ms × 超額 2–24 × 放大 0/12/18 × EQ 0/12 |
| `masked` | C-4 最壞情況：每次靜音驗證期間都疊加同頻外來音的真嘯叫，90 s 暴露 |
| `duty` | 持續外來純音（−40／−20 dBFS、+12 dB、30 s）的暫降占比（D-9） |
| `alarm 120` | 顧問語料：T3（3 kHz 正弦、520 Hz 方波）、T4 CO（3.1 kHz）× 放大 0/12/18：停止、警報響時的衰減占比（顧問主觀目標 ≤ 10%）、C-4 預算過滿時間占比 |
| `alarm2 60 mem=10` | 兩顆失諧 T3 同時響：3100 Hz 與 +5/10/15/20/30 Hz × 第二顆 0／−6 dB × 放大 0/12/18 × 同步（起音差 0／±20 ms、載波相位 0／90°）與錯開（0.25／0.5／1／2 s），300 例。分同步／錯開／全部報告停止數、誤確認數、響時（任一顆在響）≥ 1 dB 與 ≥ 6 dB 衰減占比、只因增益上限造成的部分、超過 10% 的例數。`-Dcases=true` 逐例列出。**不加 `mem=10` 時頻率記憶是關閉的** |
| `alarm2howl mem=10` | 兩顆失諧 T3（3000 Hz 與 +5/15/30 Hz；同步，或錯開 0.25/0.5/2 s）之後接**同頻真嘯叫**：切換點 8.0 s（停頓後）或 10.5 s（緊接在一聲之後）× Q5/Q15 × 迴路 5/100/200 ms × 放大 12/18 × 超額 8/16，576 例。報告切換後的首次確認、30 s 內暴露、> 5 s 例數、未解決例數，以及切換前的誤確認／誤停。驗收：最大暴露 ≤ 5 s |
| `hop <換音秒數> <種子數> <放大> <秒數> <種子起點>` | 第四輪審查的誤停掃描：12 個音高輪換＋隨機階梯；每個停止列出確認的 D̂、最後一次驗證的 lag／onset／路徑與先前每次驗證結果。例：`hop 0.6 200 18 180 20000` |
| `old` | v0.3 既有負向掃描（衰減、淡出、突然結束、鐘聲、殘響必要＋擴充 791 例） |
| `holdout` | 第三輪的獨立驗證情境 1160 例（外來音 60 s、嘯叫 30 s；內容見 `Holdout.java`）：單顆／成對警報、殘響、倒車提示音、門鈴、語音樣、口哨、音樂，以及 0.8–5 kHz × 迴路 40–250 ms 的嘯叫（藍牙 150–250 ms 單獨列出）。**不得用來調參**；`-Dsmoke=true` 只確認能執行、不印判定 |
| `trace <放大> <EQ> <迴路ms> <超額> <Q> <秒數>` | 單一閉迴路例的狀態變化 |

`-Dstride=<k>`（JVM 參數）：`neg` 與 `alarm2` 只跑每第 k 例，供快速比較；正式驗收須跑完整矩陣。

「≥ 6 dB」含 0.05 dB 容差：處理器的 −6 dB 步階恰為 6 dB，舊版直接比較會因浮點捨入時計時不計（同一情境 +12 與 +18 dB 曾差約一倍），故與 2026-12-24 以前的 ≥ 6 dB 數字不能逐位比較，≥ 1 dB 不受影響。

政策旗標只對 v0.5 有效：`retract`（產品預設）、`keep`、`noacc`。

**暴露時間**：以與迴路同 Q 的 3 kHz 帶通濾波左聲道輸出，取 5 ms 區塊峰值，高於 −30 dBFS 的累積秒數（從開始算到停止或 run 結束）。
**首次確認時間**：從第一次探測開始，到第一次進入 CONFIRMED／VERIFY 或停止（5 ms 解析度）。

## 第四輪審查重現程式（原樣匯入，只讀私有欄位，僅 v0.5）

```sh
java -cp build/harness/v05 com.clearear.ReviewFalseStop 0.6 200 18 180 20000
java -cp build/harness/v05 com.clearear.ReviewTrace3 5240 0.6 18 87.38
java -cp build/harness/v05 com.clearear.ReviewGone 0.6 20024 20076 20060
java -cp build/harness/v05 com.clearear.ReviewFalseStopP 0.6 200 18 180 20000 <0=KEEP|1=RETRACT|2=NO_ACCUMULATE>
```

這些程式以反射讀取 `AudioProcessor` 的私有欄位（`verifyLag`、`verifySegment`、`verifyRunStart` 等）；欄位改名時需要同步修改。
