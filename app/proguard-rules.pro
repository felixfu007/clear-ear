# Clear Ear — R8/ProGuard 自訂規則
#
# 本專案現況（2026-12）：
#   - 無反射（reflection）
#   - 無 JNI / native 方法
#   - 無第三方函式庫（零依賴原則，見 docs/團隊守則.md §4.2）
#
# 因此目前不需要任何 -keep 規則；預設套用
# getDefaultProguardFile('proguard-android-optimize.txt') 即足夠。
#
# 注意：日後若引入反射、JNI 或第三方庫（須先依團隊守則提案核准），
# 必須在此補上對應的 keep 規則，並重跑 release 組建與實機驗證。
