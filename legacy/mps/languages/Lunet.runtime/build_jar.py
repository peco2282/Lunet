"""MPSから使うランタイムjarを作る開発用スクリプトです。MPSのMakeではありません。"""

from pathlib import Path
import os
import subprocess
import sys
import tempfile
import zipfile


def main():
    module = Path(__file__).resolve().parent
    home = Path(sys.argv[1] if len(sys.argv) > 1 else os.environ.get("MPS_HOME", ""))
    openapi = home / "lib" / "mps-openapi.jar"
    if not openapi.is_file():
        print("Usage: python legacy/mps/languages/Lunet.runtime/build_jar.py <MPS install directory>  (or set MPS_HOME)",
              file=sys.stderr)
        return 2
    # モジュールの外にある Java版のソースも一緒に入れる
    root = next(folder for folder in module.parents if (folder / "java" / "src").is_dir())
    sources = sorted((root / "java" / "src").rglob("*.java")) + sorted((module / "mps-src").rglob("*.java"))
    target = module / "lib" / "lunet-runtime.jar"
    target.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="lunet-jar-", dir=module) as output:
        try:
            subprocess.run(["javac", "-encoding", "UTF-8", "--release", "17", "-cp", str(openapi), "-d", output,
                            *map(str, sources)], check=True)
        except FileNotFoundError:
            print("JDK 17以降のjavacをPATHに設定してください。", file=sys.stderr)
            return 2
        except subprocess.CalledProcessError as error:
            return error.returncode
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as jar:
            jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n\n")
            for compiled in sorted(Path(output).rglob("*.class")):
                jar.write(compiled, compiled.relative_to(output).as_posix())
    print(target)
    return 0


if __name__ == "__main__":
    sys.exit(main())
