#!/usr/bin/env bash
# 一键构建 Release 未签名 IPA，并归档到仓库 dist/
# 用法：bash ios/scripts/build_ipa.sh [额外的 xtool 参数]
set -euo pipefail

IOS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROOT_DIR="$(cd "$IOS_DIR/.." && pwd)"

if [ -f "$HOME/.local/share/swiftly/env.sh" ]; then
  # shellcheck disable=SC1091
  . "$HOME/.local/share/swiftly/env.sh"
fi

cd "$IOS_DIR"
xtool dev build --configuration release --ipa "$@"

# 校验 LC_BUILD_VERSION：minos 应为 17.x，sdk 应为 26+（否则 iOS 26+ 会回退旧版外观，没有悬浮液态玻璃导航栏）
if [ -f ".build/out/Products/Release-iphoneos/JaptPocket-App" ] && command -v python3 >/dev/null 2>&1; then
  python3 scripts/patch_sdk.py --check ".build/out/Products/Release-iphoneos/JaptPocket-App" 2>/dev/null | head -1 || true
fi

VERSION="$(grep -A1 'CFBundleShortVersionString' Info.plist | tail -1 | sed -E 's/.*<string>([^<]+)<\/string>.*/\1/' | tr -d '[:space:]')"
mkdir -p "$ROOT_DIR/dist"
OUT="$ROOT_DIR/dist/japt-pocket-v${VERSION}-ios-unsigned.ipa"
cp -f xtool/JaptPocket.ipa "$OUT"
echo "IPA: $IOS_DIR/xtool/JaptPocket.ipa"
echo "归档: $OUT ($(wc -c < "$OUT") bytes)"
