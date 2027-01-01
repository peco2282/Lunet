""".ln ソースと保存済み.mps用の開発用入口。MPSのMakeではありません。"""

from pathlib import Path
import subprocess
import sys
import tempfile


def main():
    module = Path(__file__).resolve().parent
    # 引数の確認は lunet.runtime.Main が行う
    sources = sorted((module / "src").rglob("*.java"))
    with tempfile.TemporaryDirectory(prefix="lunet-run-", dir=module) as output:
        try:
            subprocess.run(["javac", "--release", "17", "-d", output, *map(str, sources)], check=True)
            # C への変換（--native）で使う実行時ライブラリ
            runtime = Path("lunet") / "runtime" / "lunet.c"
            (Path(output) / runtime).write_bytes((module.parent / "runtime" / "lunet.c").read_bytes())
            return subprocess.run(["java", "-cp", output, "lunet.runtime.Main", *sys.argv[1:]]).returncode
        except FileNotFoundError:
            print("JDK 17以降のjavaとjavacをPATHに設定してください。", file=sys.stderr)
            return 2
        except subprocess.CalledProcessError as error:
            return error.returncode


if __name__ == "__main__":
    sys.exit(main())