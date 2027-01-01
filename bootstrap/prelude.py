"""stdlib/prelude.ln の写しを、Java版とLunet版の処理系に埋め込みます。"""
from pathlib import Path

root = Path(__file__).resolve().parent.parent
source = (root / "stdlib/prelude.ln").read_text(encoding="utf-8")

java = source.replace("\\", "\\\\").replace('"""', '\\"""')
body = "".join("            " + line if line.strip() else line for line in java.splitlines(keepends=True))
(root / "languages/Lunet.runtime/src/lunet/runtime/Prelude.java").write_text(f'''package lunet.runtime;

/** The text of stdlib/prelude.ln; written by bootstrap/prelude.py. */
final class Prelude {{
    private Prelude() {{ }}

    static final String SOURCE = """
{body}            """;
}}
''', encoding="utf-8", newline="\n")

lines = [line.replace("\\", "\\\\").replace('"', '\\"') for line in source.splitlines()]
(root / "compiler/prelude.ln").write_text(
    "// stdlib/prelude.ln の写し。bootstrap/prelude.py が作ります\n"
    "fn preludeText(): String = [\n" + "".join(f'    "{line}",\n' for line in lines) + '    ""].join("\\n")\n',
    encoding="utf-8", newline="\n")
