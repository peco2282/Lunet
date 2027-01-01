"""stdlib/prelude.ln の写しを、Java版とLunet版の処理系に埋め込みます。--check は、写しが新しいかだけを調べます。"""
import sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
source = (root / "stdlib/prelude.ln").read_text(encoding="utf-8")


def write(path, text):
    target = root / path
    if "--check" not in sys.argv:
        target.write_text(text, encoding="utf-8", newline="\n")
    elif target.read_text(encoding="utf-8") != text:
        sys.exit(f"{path} is out of date; run python bootstrap/prelude.py")


java = source.replace("\\", "\\\\").replace('"""', '\\"""')
body = "".join("            " + line if line.strip() else line for line in java.splitlines(keepends=True))
write("languages/Lunet.runtime/src/lunet/runtime/Prelude.java", f'''package lunet.runtime;

/** The text of stdlib/prelude.ln; written by bootstrap/prelude.py. */
final class Prelude {{
    private Prelude() {{ }}

    static final String SOURCE = """
{body}            """;
}}
''')

lines = [line.replace("\\", "\\\\").replace('"', '\\"') for line in source.splitlines()]
write(
    "compiler/prelude.ln",
    "// stdlib/prelude.ln の写し。bootstrap/prelude.py が作ります\n"
    "fn preludeText(): String = [\n" + "".join(f'    "{line}",\n' for line in lines) + '    ""].join("\\n")\n')
