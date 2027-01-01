""".ln を単独で実行する jar と起動コマンドを作る開発用スクリプトです。MPSは使いません。"""

from pathlib import Path
import os
import subprocess
import sys
import tempfile
import zipfile


def main():
    module = Path(__file__).resolve().parent
    # MPS用のjar（lib/、build_jar.py）とは別の場所に出力する
    target = module / "dist"
    sources = sorted((module / "src").rglob("*.java"))
    with tempfile.TemporaryDirectory(prefix="lunet-cli-", dir=module) as output:
        try:
            subprocess.run(["javac", "-encoding", "UTF-8", "--release", "17", "-d", output, *map(str, sources)],
                           check=True)
        except FileNotFoundError:
            print("JDK 17以降のjavacをPATHに設定してください。", file=sys.stderr)
            return 2
        except subprocess.CalledProcessError as error:
            return error.returncode
        # C への変換で使う実行時ライブラリ
        runtime = Path("lunet") / "runtime" / "lunet.c"
        (Path(output) / runtime).write_bytes((module.parent / "runtime" / "lunet.c").read_bytes())
        target.mkdir(exist_ok=True)
        with zipfile.ZipFile(target / "lunet.jar", "w", zipfile.ZIP_DEFLATED) as jar:
            jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nMain-Class: lunet.runtime.Main\n\n")
            for compiled in sorted([*Path(output).rglob("*.class"), Path(output) / runtime]):
                jar.write(compiled, compiled.relative_to(output).as_posix())
    # import して使う標準ライブラリも一緒に置く
    library = target / "stdlib"
    library.mkdir(exist_ok=True)
    for source in sorted((module.parent / "stdlib").glob("*.ln")):
        (library / source.name).write_bytes(source.read_bytes())
    # 大きい関数も機械語にし、繰り返し起きたエラーにも位置を付ける
    options = b"-XX:-DontCompileHugeMethods -XX:-OmitStackTraceInFastThrow"
    (target / "lunet.cmd").write_bytes(b'@java ' + options + b' -jar "%~dp0lunet.jar" %*\r\n')
    launcher = target / "lunet"
    launcher.write_bytes(b'#!/bin/sh\nexec java ' + options + b' -jar "$(dirname "$0")/lunet.jar" "$@"\n')
    os.chmod(launcher, 0o755)
    print(target)
    return 0


if __name__ == "__main__":
    sys.exit(main())
