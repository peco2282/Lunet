# Lunet

**型で安全に守りながら、汎用のプログラムも数値計算も書ける言語**を目指しています。

JetBrains MPSの試作として始まり、現在はMPSなしで書いて実行できるテキスト版（`.ln`）もあります。長期の目標は、単独で使えるプログラミング言語にすることです。

## コンセプト

汎用と数値計算のどちらかに寄せず、同じ言語で両方を書けるようにします。

1. **実行前に誤りを見つける**
   - 静的型付きで、`val`（変更不可）が基本です。
   - `null`は`T?`で区別し、確認すると型が絞り込まれます。
   - 失敗は例外ではなく、`Result<T, E>`と`?`で扱います。
   - `match`は場合分けの漏れを許しません。
   - 暗黙の型変換はしません。
2. **汎用のプログラムを書く**
   - record、class、interface、enum、generic、ラムダ、パイプを使えます。
   - `if`・`when`・`match`は値になり、`val (a, b) = …`で分解でき、既存の型にも`fn Int.twice() = this * 2`とメンバーを足せます。自分の型でも、`fn plus(o: V) = …`があれば`a + b`と書けます。
   - 別ファイルの`import "x.ln" as x`、`private`と、文字列・辞書・入出力の標準ライブラリがあります。
3. **配列をそのまま計算する**
   - NumPyのように、`x * 2.0 + y`や`x > 0`が配列の要素ごとに効きます。
   - `a[a < 0] = 0`や`m[.., 0]`のように、条件、範囲、軸に合う要素をまとめて読み書きできます。
   - 形の違う配列はNumPyと同じ規則で補います。
   - 配列は値です。`a[0] = 10`と書き換えても、ほかの変数が持つ配列は変わりません。
4. **安心して実行できる**
   - 整数の桁あふれやゼロ除算は、黙って進めずエラーにします。
   - 実行ステップと再帰の深さに上限があります。
   - ファイル操作は`--allow-files`を付けたときだけ動きます。

```
import "stdlib/map.ln"

// 汎用: 型と辞書で集計する
record Sale(item: String, price: Int)
val sales = [Sale("apple", 120), Sale("banana", 80), Sale("apple", 130)]

val totals = emptyMap<String, Int>()
for sale in sales {
    totals.update(sale.item, 0) { it + sale.price }
}
print(totals["apple"] ?: 0)                          // 250

// 数値計算: 配列をまとめて計算する
val prices = sales.map { it.price }.toDouble()
print(prices * 1.1)                                  // 要素ごと
print(prices.select(prices > prices.mean()))         // 平均より高い値
```

### まだ足りないもの

次は、コンセプトに対して現在不足している点です（予定であり、実装済みではありません）。

| 分野 | 不足している点 |
| --- | --- |
| 数値計算 | 配列は最大1,000万要素。ほかの候補は[一覧](docs/BACKLOG.md) |
| 両方 | LinuxとmacOSでは未確認 |

## 方針（2026-12-30決定）

| 項目 | 方針 |
| --- | --- |
| 本体 | テキスト版`.ln`。MPS版は凍結して`legacy/mps/`に残し、新機能は`.ln`だけに追加する |
| 開発の中心 | LunetとC（2027-01-01決定）。コンパイラと道具はLunetで書き、実行時の土台だけをCで書く。Java版は当面、結果を照合するために残す |
| 優先する用途 | 数値計算を先に実用にする。汎用の言語を目指すことは変えない |
| 実行方式 | インタプリタでもバイナリでも動くようにする。独自の命令列を動かす方法（既定）と、Cを通して実行ファイルにする方法がある |
| 利用者 | まず自分用。公開とライセンスは後で判断する |

## MPS版

現状で凍結し、`legacy/mps/`に残しています。機能、操作、確認項目の記録は[MPS版の説明](legacy/mps/README.md)にあります。

## 使う

Cコンパイラ（clangなど）で、一度だけ`bin/lunet`を作ります（[詳細](docs/NATIVE.md#javaを使わずに作る)）。作った後は、Cコンパイラも要りません。

```powershell
.\bootstrap\build.cmd
```

```powershell
.\bin\lunet.exe examples/tour.ln
```

### 実行の形

型検査まで済んだプログラムは、`lunet --build out.lnc main.ln`で独自形式の`.lnc`に書き出し、`lunet out.lnc`で実行できます（[テキスト構文](docs/TEXT_SYNTAX.md)）。中身は独自の命令列です（[仕組み](docs/BYTECODE.md)）。`lunet --native out main.ln`では、Cコンパイラを使って、単独で動く実行ファイルを作れます（[Cへの変換](docs/NATIVE.md)）。

```powershell
.\bin\lunet.exe examples/hello.ln
```

型は実行前に検査します。1行ずつの入力とコマンドライン引数も読めます（例: `examples/greet.ln`）。詳しくは[テキスト構文](docs/TEXT_SYNTAX.md)を参照してください。

### 文書

| 文書 | 内容 |
| --- | --- |
| [入門](docs/TUTORIAL.md) | 初めての場合はここから |
| [テキスト構文](docs/TEXT_SYNTAX.md) | 書き方と実行指定 |
| [一覧](docs/LIBRARY.md) | 組み込みのメンバーと標準ライブラリ |
| [エディタで使う](docs/EDITOR.md) | 補完、誤りの表示、名前の変更。VS CodeとCLion |
| [Cへの変換](docs/NATIVE.md) | 実行ファイルの作り方と仕組み、コンパイラの構成 |
| [命令列](docs/BYTECODE.md) | 命令列と`.lnc` |
| [デバッガとプロファイラ](docs/DEBUG.md) | `--debug`と`--profile` |
| [一覧（残り）](docs/BACKLOG.md)、[開発進捗](docs/DEVELOPMENT_PROGRESS.md) | できていないことと、変更の記録 |

### テスト

テストは次の1行でまとめて確認します。

```powershell
.\bin\lunet.exe --allow-files --allow-run tests/run.ln
```

照合用のJava版は、JDK 17以降とPython 3で確かめます。

```powershell
python tests/run_tests.py
```

## 構成

| パス | 役割 |
| --- | --- |
| `cli/` | `lunet`コマンドの入口（`lunet.ln`） |
| `compiler/` | Lunetで書いたコンパイラ。字句解析、構文解析、型検査、命令列、Cへの変換。自分自身をコンパイルでき、できた実行ファイルはJavaなしで動く（[使い方](docs/NATIVE.md#lunetで書いたコンパイラ)） |
| `tools/` | コンパイラを使う道具。言語サーバー、整形、対話実行、テスト実行 |
| `runtime/` | Cで書いた実行時の土台。`lunet.c`（ライブラリ）と`machine.c`（命令列の実行） |
| `stdlib/` | Lunetの標準ライブラリ |
| `bootstrap/` | Cコンパイラだけで`lunet`を作るためのCのソース（生成物）とスクリプト |
| `editors/` | エディタの拡張 |
| `CMakeLists.txt` | CLionなどでCを読み、デバッガで追うための設定（[使い方](docs/EDITOR.md#clion)）。ふだんのビルドには要らない |
| `tests/` | テスト。Javaのテストには、保存モデルの構造契約テスト（MPS型推論実行とは別）も含む |
| `java/` | 照合用のJava版。`src/`に処理系と保存モデルの読込、`run.py`に開発用ランチャー、`build_cli.py`にjarの作成 |

依存の向きは`cli` → `tools` → `compiler` → `stdlib`です。`compiler/`から`tools/`や`cli/`を`import`しません。`runtime/`は、Lunet版とJava版のどちらが作るCにも入ります。

MPS版は`legacy/mps/`です（[構成](legacy/mps/README.md#構成)）。
