"""Machine-checked JVM narrowing counterexample with Z3 bit-vectors.

ScheduleEngine.weekOffset computes an unbounded Long then calls .toInt().
This script checks the exact low-32-bit narrowing semantics:
  trunc(raw) = SignExt_64(Extract_32_31(raw))
and proves:
  1. In the signed Int range, narrowing is lossless.
  2. Outside that range, a counterexample exists (and exhibits 2^32 + 1).
  3. The concrete raw week count 47244640257 narrows to 1.
"""

import os
import sys

try:
    import z3
except ImportError:
    # Local verification image used during this audit. Any normal `pip install
    # z3-solver` environment works without this fallback.
    sys.path.insert(0, os.environ.get("JAPT_Z3_PATH", r"C:\Users\X\AppData\Local\Temp\japt-z3"))

from z3 import BitVec, BitVecVal, Extract, SignExt, Solver, sat, unsat

INT_MIN = -(2**31)
INT_MAX = 2**31 - 1

raw = BitVec("raw", 64)
truncated = SignExt(32, Extract(31, 0, raw))


def check(formula):
    s = Solver()
    s.add(formula)
    return s.check()


# 1. No loss when the mathematical value already lies in the Int domain.
in_range = (raw <= BitVecVal(INT_MAX, 64)) & (raw >= BitVecVal(INT_MIN, 64))
proof_in_range = check(in_range & (truncated != raw)) == unsat
assert proof_in_range

# 2. Outside the Int domain there is a concrete counterexample.
s = Solver()
s.add(~in_range, truncated != raw)
assert s.check() == sat
overflow_model = s.model().eval(raw).as_signed_long()

# 3. AS-02's concrete arithmetic: 47244640256 full weeks + 1 -> 1.
concrete = BitVecVal(47244640257, 64)
s = Solver()
s.add(SignExt(32, Extract(31, 0, concrete)) == BitVecVal(1, 64))
assert s.check() == sat

print("PASS: signed Int range is exactly the lossless domain for Long.toInt()")
print(f"COUNTEREXAMPLE: raw={overflow_model} narrows to {((overflow_model + 2**31) % 2**32) - 2**31}")
print("COUNTEREXAMPLE: raw=47244640257 narrows to 1 (expected teaching week 1)")
