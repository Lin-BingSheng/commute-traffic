#!/usr/bin/env bash
# 真机/模拟器验证脚本：对三种样例路况逐一触发通知，抓取系统实际收到的标题/正文/展开文。
# 用法：bash verify.sh <serial> <apk路径>
set -u
SERIAL="$1"
APK="$2"
PKG=com.example.commutetraffic

echo "=== install APK on $SERIAL ==="
adb -s "$SERIAL" install -r "$APK" 2>&1 | tail -3

echo "=== grant POST_NOTIFICATIONS ==="
adb -s "$SERIAL" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>&1 | tail -1

declare -A EXPECT_TITLE=( [1]="上班 海翔大道 27分" [2]="上班 成功大道 31分" [3]="上班 环岛干道 38分" )
declare -A EXPECT_TEXT=(  [1]="缓行 · 800米  🟩🟩🟩🟩" [2]="拥堵 · 仙岳路5.1公里  🟨🟨🟨🟧" [3]="严重拥堵 · 演武大桥12.5公里  🟨🟨🟥🟥" )
declare -A EXPECT_BIG1=(  [1]="缓行 · 800米" [2]="拥堵 · 仙岳路5.1公里" [3]="严重拥堵 · 演武大桥12.5公里" )

for C in 1 2 3; do
  echo
  echo "############ CASE $C ############"
  adb -s "$SERIAL" shell am start -n "$PKG/.DebugNotifyActivity" --ei case "$C" 2>&1 | tail -1
  sleep 2
  echo "--- dumpsys (title/text + bigText line1) ---"
  adb -s "$SERIAL" shell dumpsys notification "$PKG" 2>/dev/null \
    | grep -E "android\.(title|text|bigText)=" | sed -E 's/^[[:space:]]+//'
  echo "--- EXPECT ---"
  echo "title = ${EXPECT_TITLE[$C]}"
  echo "text  = ${EXPECT_TEXT[$C]}"
  echo "big1  = ${EXPECT_BIG1[$C]}"
done
