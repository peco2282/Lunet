#!/bin/sh
# C コンパイラだけで lunet を作り、bin/ に置きます（Linux、macOS）。説明は docs/NATIVE.md です
set -e
cd "$(dirname "$0")/.."
compiler=$LUNET_CC
for each in clang gcc cc; do
    if [ -z "$compiler" ] && command -v "$each" >/dev/null 2>&1; then compiler=$each; fi
done
[ -n "$compiler" ] || { echo "No C compiler found; install clang or gcc, or set LUNET_CC to one" >&2; exit 1; }
mkdir -p bin/stdlib
echo "1/2 bootstrap/lunet.c"
$compiler -std=gnu11 -O1 -ffp-contract=off -fno-math-errno -w bootstrap/lunet.c -o bin/first -lm -lpthread
cp languages/Lunet.runtime/src/lunet/runtime/lunet.c bin/
cp stdlib/*.ln bin/stdlib/
echo "2/2 compiler/lunet.ln"
bin/first --allow-files --allow-run --machine compiler/machine.c --native bin/lunet compiler/lunet.ln
rm bin/first
echo "bin/lunet"
