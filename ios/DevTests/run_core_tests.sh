#!/usr/bin/env bash
# 纯逻辑自测：在 Linux/WSL 上用 Swift 工具链直接编译 Core/Models/Parsers 中的纯 Foundation 文件并运行断言。
# 用法：bash ios/DevTests/run_core_tests.sh
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
SRC="$IOS_DIR/Sources/JaptPocket"

if [ -f "$HOME/.local/share/swiftly/env.sh" ]; then
  # shellcheck disable=SC1091
  . "$HOME/.local/share/swiftly/env.sh"
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

cp "$SRC/Core/AppError.swift" "$SRC/Core/CampusTime.swift" "$SRC/Core/JSONUtil.swift" \
   "$SRC/Core/SchoolConfig.swift" "$SRC/Core/RSA.swift" "$SRC/Core/StringUtil.swift" \
   "$SRC/Core/ControlPlaneCore.swift" "$WORK/"
cp "$SRC/Models/ScheduleModels.swift" "$SRC/Models/GradeModels.swift" "$WORK/"
cp "$SRC/Models/TrainModels.swift" "$WORK/"
cp "$SRC/Models/MessageCenterModels.swift" "$WORK/"
cp "$SRC/Models/ElectricityModels.swift" "$WORK/"
cp "$SRC/Models/QzxyModels.swift" "$WORK/"
cp "$SRC/Models/QiekjModels.swift" "$SRC/Models/QiekjPayModels.swift" "$WORK/"
cp "$SRC/Library/LibraryModels.swift" "$WORK/"
cp "$SRC/Services/CampusLocationService.swift" "$WORK/"
cp "$SRC/Bus/BusModels.swift" "$WORK/"
cp "$SRC/Charging/ChargingModels.swift" "$WORK/"
cp "$SRC/Parcel/ParcelModels.swift" "$WORK/"
cp "$SRC/App/AppPrefs.swift" "$WORK/"
cp "$SRC/Data/TrainStationData.swift" "$WORK/"
cp "$SRC/Parsers/TrainTicketParser.swift" "$WORK/"
cp "$SRC/Parsers/ZfResponseChecks.swift" "$SRC/Parsers/ZfScheduleParser.swift" \
   "$SRC/Parsers/ZfGradeParser.swift" "$SRC/Parsers/ZfAcademicParser.swift" \
   "$SRC/Parsers/ZfExtraParsers.swift" "$WORK/"
cp "$SCRIPT_DIR/main.swift" "$WORK/main.swift"
cd "$WORK"
swiftc -O ./*.swift -o coretests
REPO_ROOT="$(cd "$IOS_DIR/.." && pwd)" ./coretests | tee run.log

# RSA 输出与 Python 大数模幂逐一比对
python3 - "$WORK/run.log" <<'PY'
import sys
mod = "00b5eeb166e069920e80bebd1fea4829d3d1f3216f2aabe79b6c47a3c18dcee5fd22c2e7ac519cab59198ece036dcf289ea8201e2a0b9ded307f8fb704136eaeb670286f5ad44e691005ba9ea5af04ada5367cd724b5a26fdb5120cc95b6431604bd219c6b7d83a6f8f24b43918ea988a76f93c333aa5a20991493d4eb1117e7b1"
n = int(mod, 16); e = 0x010001
got = {}
for line in open(sys.argv[1], encoding="utf-8"):
    if line.startswith("RSAOUT:"):
        _, plain, hexout = line.rstrip("\n").split(":")
        got[plain] = hexout
for plain in ["test123", "Japt@2026!", ""]:
    m = int.from_bytes(plain.encode()[::-1], "big")
    c = pow(m, e, n)
    digits = max(1, (c.bit_length() + 15) // 16)
    expected = format(c, "x").rjust(4 * digits, "0")
    if got.get(plain) != expected:
        print(f"FAIL: RSA({plain!r}) mismatch")
        sys.exit(1)
    print(f"ok: RSA({plain!r}) matches Python")
print("ALL CORE TESTS PASSED")
PY
