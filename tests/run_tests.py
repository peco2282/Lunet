"""Javaテストと examples/ の実行をまとめて行います（python tests/run_tests.py）。MPSの検査は含みません。"""

from pathlib import Path
import os
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(__file__).resolve().parent.parent
SANDBOX = "languages/Lunet.sandbox/models/Lunet.sandbox.mps"
# examples/<名前>.ln に渡す引数と標準入力。期待する出力は tests/expected/<名前>.txt
EXAMPLES = {"greet": (["Hi"], "Alice\n3\nBob\n4\n\n")}


def run(command, **options):
    return subprocess.run(command, cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace",
                          **options)


def main():
    update = "--update" in sys.argv[1:]
    failures = []
    with tempfile.TemporaryDirectory(prefix="lunet-test-") as output:
        sources = [str(p) for p in sorted((ROOT / "languages/Lunet.runtime/src").rglob("*.java"))]
        tests = sorted((ROOT / "tests").glob("*.java"))
        compiled = run(["javac", "-encoding", "UTF-8", "--release", "17", "-d", output, *sources, *map(str, tests)])
        if compiled.returncode != 0:
            print(compiled.stdout + compiled.stderr)
            return 1
        # C への変換で使う実行時ライブラリ
        runtime = Path("lunet") / "runtime" / "lunet.c"
        (Path(output) / runtime).write_bytes((ROOT / "languages/Lunet.runtime/src" / runtime).read_bytes())
        java = ["java", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", output]

        def check_test(test):
            result = run([*java, test.stem, SANDBOX])
            if result.returncode != 0:
                failures.append(test.stem)
                print(result.stdout + result.stderr)

        def check_example(source):
            arguments, stdin = EXAMPLES.get(source.stem, ([], ""))
            result = run([*java, "-Dnative.encoding=UTF-8", "lunet.runtime.Main", f"examples/{source.name}", *arguments],
                         input=stdin)
            expected = ROOT / "tests/expected" / (source.stem + ".txt")
            if update and result.returncode == 0:
                expected.parent.mkdir(exist_ok=True)
                expected.write_text(result.stdout, encoding="utf-8")
            elif result.returncode != 0 or not expected.exists() or result.stdout != expected.read_text(encoding="utf-8"):
                failures.append(source.name)
                print(result.stdout + result.stderr)
                return
            # 命令列を JVM に変換せずに実行しても同じ出力になることを確かめる（変換した方は下の .lnc で動く）
            slow = run([*java, "-Dnative.encoding=UTF-8", "lunet.runtime.Main", "--vm-interpret", f"examples/{source.name}",
                        *arguments], input=stdin)
            if slow.returncode != 0 or slow.stdout != result.stdout:
                failures.append(source.name + " (VM)")
                print(slow.stdout + slow.stderr)
            # .lnc に変換してから実行しても、同じ出力になることを確かめる
            program = str(Path(output) / (source.stem + ".lnc"))
            built = run([*java, "lunet.runtime.Main", "--build", program, f"examples/{source.name}"])
            compiled_result = run([*java, "-Dnative.encoding=UTF-8", "lunet.runtime.Main", program, *arguments],
                                  input=stdin)
            if built.returncode != 0 or compiled_result.returncode != 0 or compiled_result.stdout != result.stdout:
                failures.append(source.name + " (lnc)")
                print(built.stderr + compiled_result.stdout + compiled_result.stderr)

        # それぞれ別のプロセスで独立しているので、同時に動かす
        with ThreadPoolExecutor(max(1, (os.cpu_count() or 2) // 2)) as pool:
            jobs = [pool.submit(check_test, test) for test in tests]
            jobs += [pool.submit(check_example, source) for source in sorted((ROOT / "examples").glob("*.ln"))]
            for job in jobs:
                job.result()
    fresh = run([sys.executable, "bootstrap/prelude.py", "--check"])
    if fresh.returncode != 0:
        failures.append("prelude")
        print(fresh.stdout + fresh.stderr)
    total = len(tests) + 3 * len(list((ROOT / "examples").glob("*.ln"))) + 1
    print(f"{total - len(failures)}/{total} passed" + (f"; failed: {', '.join(failures)}" if failures else ""))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
