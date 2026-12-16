# Clear Ear 啟動圖示與通知圖示規格

## 結論與範圍

本文件記錄以三個不等高的圓角直條抽象表現環境聲音、沿用深綠與淺暖白的設計決策，以及目前已接線的啟動器與通知圖示資源；通知使用同一輪廓的簡化單色版本。資源已存在，但本文件不是裝置渲染或無障礙驗收報告。維持內部實驗定位，不暗示醫療器材、聽損補償或安全保證；不得使用醫療十字、聽診器、耳朵、助聽器或安全徽章。

## 現況與假設

**目前原始碼事實**：`app/src/main/AndroidManifest.xml` 的 `<application>` 設有 `android:icon` 與 `android:roundIcon`，兩者均指向 `@mipmap/ic_launcher`；啟動 Activity 有 `MAIN`／`LAUNCHER`。資源包含 `mipmap-anydpi-v26/ic_launcher.xml` adaptive icon、`drawable/ic_launcher_foreground.xml`、`drawable/ic_launcher_monochrome.xml`、`drawable/ic_notification.xml` 及 `values/colors.xml`。v26 adaptive icon 內含 `<monochrome>`，API 33+ launcher 可消費該圖層；沒有獨立 v33 `ic_launcher.xml`。`HearingService.notification()` 使用 `R.drawable.ic_notification`；通知有標題、內容及「停止」動作。`app/build.gradle` 為 minSdk 26、compileSdk／targetSdk 35。主畫面背景為 `#F5F8F7`、標題為 `#13332D`。

**API 34 模擬器觀察**：啟動器 App drawer 顯示 Clear Ear 及其標籤；開啟主題式圖示時，實際主畫面 dock 截圖顯示單色 bars 圖示，關閉設定後 dock 圖示恢復全彩；測試後已將設定還原為關閉。這只記錄該模擬器與啟動器的觀察，不代表實機或其他啟動器通過。

**仍未驗證事項**：系統啟動器決定遮罩、圖示尺寸、標籤及觸控區；系統／廠商決定通知圖示著色和實際背景。通知圖示渲染與對比、TalkBack 行為及實際裝置結果仍未驗證，沒有實機驗收結果。

## 設計決策：結構與視覺

靜態輪廓無方向性、無字母、無細線或漸層；三條的高度差提供不靠顏色的辨識特徵。不是音量狀態、聲壓或安全指示。不能把圖示當作收音中／停止的唯一提示；保留現有狀態文字及一步停止操作，不改寫通知或安全文字。

文字線框（非實際比例）：

```text
啟動器圖示（系統遮罩）         通知小圖示（透明底）
  ┌───────────┐                  ▮
  │     ▮     │               ▮  ▮  ▮
  │  ▮  ▮  ▮  │               ▮  ▮  ▮
  │  ▮  ▮  ▮  │                  ▮
  └───────────┘
     Clear Ear                  系統通知文字／停止
```

### 尺寸、色彩及字級

| 用途 | 設計尺寸與範圍 | 色彩／字級 |
|---|---|---|
| Adaptive foreground | 108 × 108dp，viewport 108 × 108；輪廓 bounds x=36..72、y=36..72 | 不透明 `#13332D`，其餘透明 |
| Adaptive background | 填滿 108 × 108dp 全畫布，包含超出遮罩的區域；不得自行畫圓形底 | 不透明 `#F5F8F7` |
| Adaptive monochrome | 與 foreground 同座標、同輪廓；白色實心及透明底，由支援的系統重新著色 | `#FFFFFFFF`，透明 `#00000000` |
| 通知小圖示 | 24 × 24dp，viewport 24 × 24；實心 bounds x=4..20、y=4..20 | `#FFFFFFFF` 實心、透明底；由系統著色 |
| 文字 | 圖示內無文字；啟動器標籤沿用 application label `Clear Ear` | 標籤為系統管理，無自訂 sp；不新增其他文案 |

**安全區**：兩個 adaptive 圖層均為完整 108dp 畫布；所有必要前景放在以 (54,54) 為中心、直徑 66dp 的圓內，預留遮罩及視差移動空間。實際路徑 bounds 為 36..72，整個 36 × 36 方框的四角距中心約 25.5dp，小於安全圓半徑 33dp；即使換遮罩形狀，關鍵形狀仍保留。背景需延伸至畫布四邊。系統遮罩和視差仍須實測。

### 色彩對比計算

對不透明 sRGB 色值，將每個通道 `c = channel / 255` 線性化：`c ≤ 0.04045` 時 `c/12.92`，否則 `((c+0.055)/1.055)^2.4`；`L = 0.2126R + 0.7152G + 0.0722B`，對比為 `(L較亮+0.05)/(L較暗+0.05)`。

| 配對 | 理論對比 | 門檻與限制 |
|---|---:|---|
| 啟動輪廓 `#13332D`／背景 `#F5F8F7` | 約 12.77:1 | 超過本規格圖形辨識下限 3:1；非文字，不以文字 4.5:1 代替裝置檢查 |
| 白 `#FFFFFF`／黑 `#000000` | 21:1 | 僅說明極端背景下的理論值，**不能**證明通知在系統實際背景上通過 |

通知不得烘焙綠色底、陰影或多色；系統可能將白色 alpha 遮罩著為其他顏色。對實際渲染的輪廓及緊鄰背景在淺／深外觀分別量測，必要圖形對比目標 ≥3:1；抗鋸齒邊緣不作純色色值採樣。若系統背景或著色使其失敗，記錄版本、廠商及截圖並回報，不假定固定白色或承諾可控制所有系統。

## 向量路徑交付規格

以下列出已實作 vector drawable 所使用的路徑資料，供設計核對。所有 path 用 `fillType="nonZero"`、不描邊、不透明填色。`Q` 為二次曲線；座標單位為各自 viewport。各行對應獨立 `<path>`，未使用外部商標或素材。

**啟動 foreground／adaptive monochrome**：`android:width=\"108dp\"`、`android:height=\"108dp\"`、`viewportWidth=\"108\"`、`viewportHeight=\"108\"`。foreground 每條 `fillColor=\"#FF13332D\"`；monochrome 每條 `fillColor=\"#FFFFFFFF\"`。

```text
M40,45 Q44,45 44,49 L44,59 Q44,63 40,63 Q36,63 36,59 L36,49 Q36,45 40,45 Z
M54,36 Q58,36 58,40 L58,68 Q58,72 54,72 Q50,72 50,68 L50,40 Q50,36 54,36 Z
M68,41 Q72,41 72,45 L72,63 Q72,67 68,67 Q64,67 64,63 L64,45 Q64,41 68,41 Z
```

**通知**：`android:width=\"24dp\"`、`android:height=\"24dp\"`、`viewportWidth=\"24\"`、`viewportHeight=\"24\"`；每條 `fillColor=\"#FFFFFFFF\"`，其餘透明。此小尺寸輪廓特意加粗及簡化，非直接縮小 108dp 資產。

```text
M6,8 Q8,8 8,10 L8,14 Q8,16 6,16 Q4,16 4,14 L4,10 Q4,8 6,8 Z
M12,4 Q14,4 14,6 L14,18 Q14,20 12,20 Q10,20 10,18 L10,6 Q10,4 12,4 Z
M18,6 Q20,6 20,8 L20,16 Q20,18 18,18 Q16,18 16,16 L16,8 Q16,6 18,6 Z
```

## 目前資源與接線（As-Built）

以下為目前已存在的原生資源及程式接線：

| 資源 | 內容及接線 |
|---|---|
| `app/src/main/res/values/colors.xml`：`launcher_background` | `#F5F8F7`，供 adaptive background 使用 |
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | 108dp 綠色 vector，使用上述 launcher 路徑 |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | 108dp 白色 alpha vector，使用同一路徑；由 API 33+ 啟動器消費為 adaptive monochrome layer |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | adaptive icon：background 引用 `@color/launcher_background`，foreground 引用 `@drawable/ic_launcher_foreground`，並在此 v26 adaptive icon 內以 `<monochrome android:drawable="@drawable/ic_launcher_monochrome" />` 引用單色圖層；沒有獨立 v33 `ic_launcher.xml` |
| `app/src/main/res/drawable/ic_notification.xml` | 24dp 白色 alpha vector；`HearingService.notification()` 以 `R.drawable.ic_notification` 設為通知小圖示，不使用 adaptive icon |

`AndroidManifest.xml` 的 `<application>` 設定 `android:icon="@mipmap/ic_launcher"` 與 `android:roundIcon="@mipmap/ic_launcher"`；沒有在 Activity 覆寫。minSdk 26，v26 adaptive 資源涵蓋目前支援範圍。`HearingService.notification()` 的 `.setSmallIcon(...)` 使用 `R.drawable.ic_notification`；通知色彩由系統處理，不透過硬編背景修飾。

此配置依 Android adaptive-icon 官方指引：`<monochrome>` 放在 `mipmap-anydpi-v26/ic_launcher.xml` 的 adaptive icon 中；該圖層供 Android 13+ 啟動器使用，不另設 v33 的 `ic_launcher.xml`。官方文件：https://developer.android.com/develop/ui/compose/system/icon_design_adaptive

## 無障礙檢核結果

目前已完成靜態設計、資源實作與理論色值核對；API 34 模擬器已觀察到 App drawer 標籤及主題式圖示開／關時 dock 圖示的變化，但**不代表實機驗收通過**。通知渲染、實際對比及 TalkBack 行為仍未驗證。圖示不承載健康或安全宣稱、不以顏色獨自表達狀態；啟動器入口的可存取名稱沿用系統提供的 application label，通知及「停止」的可存取名稱沿用現有文字，不添加重複描述。啟動器／通知由系統管理，不假定其觸控 bounds 已達 48dp；實測並記錄。圖示沒有文字，自訂文字縮放不適用，但系統 200% 字級下須檢查標籤及通知文字不妨礙辨識和停止操作。

## 實作驗收條件

| ID | 驗收及檢查方法 |
|---|---|
| ICON-01 | 檢查合併後 manifest 和資源：icon／roundIcon、v26 adaptive icon（含 `<monochrome>` 子項）、單色 vector 與服務 `setSmallIcon` 均按表接線；不得另設 v33 `ic_launcher.xml`；debug build 可成功，API 26 與 33+ 無資源載入錯誤。 |
| ICON-02 | 對照路徑、色值與 bounds；108dp 的必要輪廓完整位於直徑 66dp 安全圓內，背景填滿畫布；通知為透明底白色 alpha，無灰底、多色或額外徽章。 |
| ICON-03 | 在至少 API 26 與 API 33+ 實機或模擬器，以可用的圓形及非圓形啟動器遮罩檢查；以實際啟動器尺寸及 48dp 預覽檢視，三條完整、間隔可辨、無裁切。紀錄機型、API、啟動器及截圖；不同遮罩不可用時記錄缺口，不宣稱覆蓋。 |
| ICON-04 | 在 API 33+ 支援主題式圖示的啟動器開／關該設定，確認啟動器可消費 v26 adaptive icon 內的 `<monochrome>` 圖層，且可用時輪廓仍完整；不支援時記錄未測，不視為已通過。API 34 模擬器已觀察到 dock 單色圖示及關閉後恢復全彩，設定已還原關閉；此為模擬器觀察，不是實機通過，其他啟動器仍待驗證。 |
| ICON-05 | 以淺／深系統外觀檢查實際狀態列及展開通知，並以 24dp 預覽與實際尺寸檢視三條可分辨、不成色塊；量測實際前景／相鄰背景 ≥3:1，記錄系統著色與截圖。不可因白色源檔推定實際對比。 |
| ICON-06 | 啟用 TalkBack：啟動器入口可由 `Clear Ear` 辨識並啟動；通知標題、內容與「停止」可辨識、可操作，停止仍一步執行。若系統暴露觸控 bounds，檢查 ≥48 × 48dp；若不可取得或由系統不足，記錄限制並回報，不假定通過。 |
| ICON-07 | 預設及 200% 系統字級下檢查啟動器標籤及展開通知：能辨識應用與停止操作、無遮擋或重疊；系統不提供精確 200% 時記錄實際級別。不得刪減安全文字或把狀態僅交給圖示。 |
| ICON-08 | 設計驗收時讀碼核對接線及安全出口，再由測試者提供上述畫面、TalkBack、色值及版本證據；未提供證據的項目標待驗證。 |

## 待決與邊界

- 本方案作為內部實驗的設計決策，不要求產品方向變更；若主管希望更換圖形方向或調色，須重新檢查安全區、對比與小尺寸辨識。
- 尚待實作者／測試者選定涵蓋不同遮罩及淺深通知外觀的裝置／啟動器矩陣；系統支援範圍與實際 200% 字級需逐項記錄。
- 本規格不新增或更動使用者健康／安全文案；若日後涉及此類改寫，須經 hearing-health-advisor 審核，且不得削弱安全警語。
