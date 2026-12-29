""".ln ソースと保存済み.mps用の開発用入口。MPSのMakeではありません。"""

from pathlib import Path
import subprocess
import sys
import tempfile


def main():
    module = Path(__file__).resolve().parent
    if len(sys.argv) < 2 or not sys.argv[1].endswith(".ln") and len(sys.argv) > 3:
        print("Usage: python3 languages/Lunet.runtime/run.py <source.ln> [arguments...] | <model.mps> [File-name=main]",
              file=sys.stderr)
        return 2
    sources = sorted((module / "src").rglob("*.java"))
    with tempfile.TemporaryDirectory(prefix="lunet-run-", dir=module) as output:
        try:
            subprocess.run(["javac", "--release", "17", "-d", output, *map(str, sources)], check=True)
            return subprocess.run(["java", "-cp", output, "lunet.runtime.Main", *sys.argv[1:]]).returncode
        except FileNotFoundError:
            print("JDK 17以降のjavaとjavacをPATHに設定してください。", file=sys.stderr)
            return 2
        except subprocess.CalledProcessError as error:
            return error.returncode


if __name__ == "__main__":
    sys.exit(main())