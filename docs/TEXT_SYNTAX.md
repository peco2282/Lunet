# テキスト構文（.ln）

`.ln`ファイルは、MPSを使わずに実行できます。MPS版のSandboxで使っている文法は、すべてテキストで書けます。意味は[言語仕様](LANGUAGE_SPEC.md)と同じで、ここでは書き方を説明します。

```powershell
python languages/Lunet.runtime/run.py examples/tour.ln
```

出力されるのは`print`の内容だけです。ソースファイルの文字コードはUTF-8です。

`run.py`は毎回コンパイルします。何度も実行する場合は、一度だけjarを作ります。作った後の実行には、Java 17以降だけが必要です。

```powershell
python languages/Lunet.runtime/build_cli.py
```

```powershell
.\languages\Lunet.runtime\dist\lunet.cmd examples/tour.ln
```

Windows以外では`dist/lunet`を使います。ランタイムを変更した後は、作り直します。

ファイル名の**前**に次の指定を書けます。ファイル名より後ろは、プログラムの引数になります。

| 指定 | 動作 |
| --- | --- |
| `--check` | 実行せず、エラーだけを調べる |
| `--max-steps <n>` | 実行ステップの上限を変える（指定がなければ10万） |
| `--version` / `--help` | 版と使い方を表示する |

評価の深さは10,000まで（式の入れ子を含む。単純な再帰で約3,000回）で、変えられません。それより深い処理はループで書きます。回数の多い再帰は、ステップの上限にも当たるので`--max-steps`を指定します。

VS Codeの色分けは[editors/vscode](../editors/vscode/README.md)にあります。

## 基本

- 文は改行か`;`で区切ります。`()`の中では式を複数行に分けられます。
- コメントは`//`です。
- 変数は`val`（変更不可）と`var`です。型は`val n: Int = 1`のように書け、省略もできます。
- 変数は使う前に宣言します。`{}`の中の変数は外から見えません。内側の同名の変数は外側を隠します。
- 型と関数はファイル直下にだけ書けます。後ろで定義したものも使えます。
- `import "lib.ln"`で、別のファイルの型と関数を使えます。パスは書いたファイルからの相対です。変数は共有しません。

## 型

`Int` `String` `Bool` `Any` `IntRange` `Task` `Nothing`、`Array<T>`、`Result<T, E>`、関数型`(Int, Int) -> Int`、nullableの`T?`（`?`は型に続けて書きます）。

## 文

```
x = 1          x += 1          x ??= 1          object.field = 1
print(x)       assert(x > 0)   return x
if a { } else if b { } else { }
when { a -> { } b -> { } else -> { } }
while a { }    do { } while a    break    continue
for n in values { }    for i in 0 ..< 10 { }
defer { }      cancel task       yield value
```

`when`の`else`は必須です。

## 式

弱い順に並べます。

| 演算子 | 意味 |
| --- | --- |
| `c ? a : b`、`x \|> f` | 条件式、パイプ |
| `\|\|`、`&&` | 論理 |
| `== !=`、`< <= > >=`、`in`、`is` | 比較、包含、型テスト |
| `?:` | null時の代わりの値 |
| `.. ..<` | 範囲 |
| `+ - concat`、`* / %` | 算術と文字列の連結 |
| 単項`- !` | |
| `.` `?.` `[i]` `(…)` `?(…)` `?` `as T` `with { }` | 後置 |

- `+`は、片方が文字列なら連結です。両方とも文字列である必要があります（暗黙の変換はありません）。`concat`も同じ意味です。
- 文字列テンプレートは`$"合計は${a + b}"`です。
- `if c then a else b`も書けます。
- nullは、型が決まらない場所では`null as Int?`と書きます。
- `as`は実行時に検査するキャストです。`??=`と`?.`は[言語仕様](LANGUAGE_SPEC.md)のとおりです。
- `x?`は`Result`の失敗をそのまま返します。
- `collect as Array<Int> { yield 1 }`、`async 式`、`await t as Int`、`taskScope as Int { … yield v }`。

### 組み込みのメンバー

- 文字列: `trim() lowercase() uppercase() length() isBlank() startsWith(s) endsWith(s) contains(s) removePrefix(s) removeSuffix(s) repeat(n) split(s)`
- 配列: `length sum() min() max() reversed() distinct() sorted() map(f) filter(f) any(f) all(f) find(f) fold(初期値, f) join(区切り)`
- `Int`: `abs() sign()`。どの型にも`toString()`があります。
- `Result`: `map(f) mapError(f) flatMap(f) unwrapOr(値)`

## 関数とラムダ

```
fn add(a: Int, b: Int = 10): Int = a + b      // 本体は `= 式` か `{ … return … }`
fn first<T: Named & Aged>(items: Array<T>): T = items[0]
native fn reverse(s: String): String = "string.reverse"

add(b = 2, a = 1)          // 名前付き引数
first<Int>([1])            // 型引数の明示
values.map((n) => n * 2)   // ラムダ。型が分かる場所では引数の型を省略できます
val f = (n: Int) => n + 1
val g = function<(Int) -> Int> { (n) => n * 10 }
::add      ::object.method      ::object?.method      ::Type.method
```

## 入力と引数

次の関数を`native fn`で宣言して使います。名前は自由で、`=`の後の文字列が対象を決めます。

```
native fn hasLine(): Bool = "io.hasLine"        // まだ入力があるか
native fn readLine(): String = "io.readLine"    // 1行読む（改行は含まない）
native fn args(): Array<String> = "io.args"     // ファイル名の後ろに書いた引数
```

```powershell
python languages/Lunet.runtime/run.py examples/greet.ln Hi
```

- 入力が終わった後に`readLine()`を呼ぶと、実行中のエラーになります。先に`hasLine()`を確認します。
- 入力の文字コードは、コンソールの既定のものです。
- MPSの「Run Lunet File」や保存済みモデルの実行には、入力がないため、この3つは使えません（`Unknown native function`になります）。
- 入力を繰り返し読むループも、10万ステップの上限を消費します。

## 標準ライブラリ

`stdlib/std.ln`（数、文字列、配列、乱数、日付）と`stdlib/io.ln`（入力と引数）に、`native fn`の宣言をまとめています。書いているファイルからの相対パスで`import`します。`build_cli.py`は`dist/stdlib/`にもコピーします。

```
import "../stdlib/std.ln"

print(substring("lunet", 0, 3))          // lun
print(indexOf("lunet", "net"))           // 2（なければ -1）
print(replace("a-b-c", "-", "+"))        // a+b+c
```

importすると、そこで宣言している関数名（`max`、`count`、`args`など）は、そのファイルで定義できなくなります。必要な関数だけを使いたい場合は、`native fn`の行を自分のファイルに書きます。実行例は`examples/stdlib.ln`です。

## 型の定義

```
record Point(x: Int, y: Int) { fn sum(): Int = this.x + this.y }
interface Speaker { fn speak(): String }
fun interface Mapper<T> { fn apply(value: T): T }
abstract class Animal(val name: String) implements Speaker { abstract fn legs(): Int }
class Dog(var barks: Int) extends Animal {
    override fn legs(): Int = 4
    override fn speak(): String = this.name
}
enum Shape<T> { Circle(r: T), Empty }

val p = Point(1, 2) with { y = 5 }
val dog = Dog("Pochi", 0)            // 引数は、継承したフィールドが先です
val s = Shape<Int>.Circle(2)
val n = match s { Circle(r) => r, else => 0 }
val m = Mapper<Int> { (x) => x * 3 }
```

- フィールドは指定がなければ変更できません。classでは`var`で変更できます。
- メンバーは`this.name`のように参照します。
- 型パラメータには`out`、`in`、上限`T: A & B`を付けられます。
- `match`は列挙子をすべて書くか、`else`が必要です。`Result`は`Success(v)`と`Failure(e)`で分けます。結果の型が決まらない場合は`match s as Int { … }`と書きます。

## エラー

文法の誤り、存在しない名前、型の誤りは、何も実行する前に行と列を付けて表示します。型の誤りと、型の定義どうしの誤り（未実装のメソッドなど）は、最大20件をまとめて表示します。定義の誤りがある間は、文の型は調べません。文法の誤りと存在しない名前は、最初の1件です。

```
Lunet: main.ln:2:13: Right side of + must be Int, not Bool
```

先頭の「ファイル名:行:列」は、import先のファイルで見つかった誤りなら、そのファイルを指します。

型の検査はMPSの型規則とは別の実装です。静的に型が決まらない一部の箇所は通し、実行時の検査に任せます。このため、MPSで赤くなるコードがすべてここでエラーになるとは限りません。

ゼロ除算、整数の桁あふれ、配列の範囲外、10万ステップの上限超えは、実行中のエラーです。止まった場所を「ファイル名:行:列」で表示し、関数の中なら関数名も付けます。

```
Lunet: Division by zero
  at lib.ln:1:26 in half
```
