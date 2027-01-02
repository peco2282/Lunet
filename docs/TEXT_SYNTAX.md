# テキスト構文（.ln）

`.ln`ファイルは、MPSを使わずに実行できます。MPS版のSandboxで使っている文法は、すべてテキストで書けます。意味は[言語仕様](LANGUAGE_SPEC.md)と同じで、ここでは書き方を説明します。

最初に一度だけ、Cコンパイラ（clangなど）で`bin/lunet`を作ります。作った後の実行には、Cコンパイラは要りません。

```powershell
.\bootstrap\build.cmd
```

```powershell
.\bin\lunet.exe examples/tour.ln
```

出力されるのは`print`の内容だけです。ソースファイルの文字コードはUTF-8です。LinuxとmacOSでは`sh bootstrap/build.sh`で作ります（実行は未確認）。

照合用のJava版は、`python java/build_cli.py`で作り、`java\dist\lunet.cmd`で動かします（Java 17以降）。

ファイル名の**前**に次の指定を書けます。ファイル名より後ろは、プログラムの引数になります。表の「Java版だけ」のほかは、`bin/lunet`で使えます。`bin/lunet`だけの指定は[一覧](NATIVE.md#使い方)にあります。

| 指定 | 動作 |
| --- | --- |
| `--allow-files` | ファイルの読み書きを許可する |
| `--allow-run` | ほかのプログラムの実行と、環境変数の読み取りを許可する |
| `--check` | 実行せず、エラーだけを調べる |
| `--max-steps <n>` | Java版だけ。実行ステップの上限を変える（指定がなければ5億。終わらないループは1分ほどで止まります） |
| `--vm` | Java版だけ。命令列に変換し、機械語にして速く実行する。ステップの上限はない |
| `--vm-interpret` | Java版だけ。命令列を1つずつ実行する（`--vm`の結果を確かめるとき用） |
| `--list` | 実行せず、命令列を表示する |
| `--build <出力.lnc>` | 型検査まで済ませて`.lnc`に書き出す（実行しない） |
| `--native <出力>` | Cに変換し、単独で動く実行ファイルを作る（[Cへの変換](NATIVE.md)） |
| `--emit-c <出力.c>` | 変換したCのソースを書き出す |
| `--time` | 読み込みと実行にかかった秒数を、標準エラーに表示する |
| `--profile` | 実行の後、行ごと・関数ごとにかかった時間を標準エラーに出す（[説明](DEBUG.md)） |
| `--debug` | デバッガの中で動かす。ブレークポイント、1文ずつの実行、変数の表示（[説明](DEBUG.md)） |
| `--version` / `--help` | 版と使い方を表示する |

Java版で指定なしに動かすと、評価の深さは10,000まで（式の入れ子を含む。単純な再帰で約3,000回）で、変えられません。それより深い処理はループで書きます（`--vm`と`.lnc`では、より深い再帰もできます）。

## コンパイル済みのプログラム（.lnc）

型検査まで済んだプログラムを、命令列のファイルに書き出せます。実行時には構文解析と型検査をしません。`import`したファイルも1つにまとまります。

```powershell
.\bin\lunet.exe --build stats.lnc examples/stats.ln
```

```powershell
.\bin\lunet.exe stats.lnc
```

- 動かす速さは、ソースから動かすときと同じです。実行には`lunet`が必要です。単独で動くものは`--native`で作ります。
- `bin/lunet`とJava版では形式が違い、互いのファイルは動かせません。Java版の形式は[命令列とVM](BYTECODE.md#lncの形式)にあります。
- まれに命令列に変換できないプログラムがあります（[変換できないもの](BYTECODE.md#変換できないもの)）。その場合は、理由を表示して止まります（Java版は構文木を保存します）。
- 命令や標準関数の変わった別の版の`lunet`では、読まずに断ります。作り直してください。
- 読み込み時に型を検査し直さないので、自分で作ったファイルだけを実行してください。ファイル操作に`--allow-files`が必要なのは同じで、実行するときに指定します。

エディタでの補完や誤りの表示は[エディタで使う](EDITOR.md)にあります。

## 基本

- 文は改行か`;`で区切ります。`()`の中では式を複数行に分けられます。括弧の外でも、行頭が`&&`、`||`、`?:`、`.`なら前の行の続きです。
- コメントは`//`と`/* … */`（入れ子にはできません）です。
- 数は`1_000_000`のように`_`で区切れます。
- `'a'`は文字の番号（Unicode）を表す`Int`です。`'a'`は97です。`'\n' '\t' '\r' '\'' '\"' '\\' '\$'`も書けます。
- 変数は`val`（変更不可）と`var`です。型は`val n: Int = 1`のように書け、省略もできます。
- 変数は使う前に宣言します。`{}`の中の変数は外から見えません。内側の同名の変数は外側を隠します。
- 型と関数はファイル直下にだけ書けます。後ろで定義したものも使えます。
- `import "lib.ln"`で、別のファイルの型、関数、直下の`val`を使えます。パスは書いたファイルからの相対です。`var`は共有しません。名前を分けたいときは`import "lib.ln" as lib`と書きます（下の「ファイルを分ける」）。
- 数は`0xFF`（16進）と`0b101`（2進）でも書けます。

## 型

`Int` `Long` `Double` `String` `Bool` `Unit` `Any` `IntRange` `Task` `Nothing`、`Array<T>`、`Result<T, E>`、関数型`(Int, Int) -> Int`、nullableの`T?`（`?`は型に続けて書きます）。

## 数値

`Int`は32bit整数、`Double`は64bit浮動小数点数です。小数点か指数があると`Double`になります（`1.5`、`2.0`、`1e9`、`1.0e-3`。`1.`や`.5`は書けません）。`Double`は`.ln`だけの型で、MPSにはありません。

- `+ - * / %`と比較は、両辺が同じ型である必要があります。`Int`と混ぜる場合は`n.toDouble()`で変換します。
- `Long`は64bit整数で、`5_000_000_000L`のように`L`を付けて書きます（10進だけ）。`Long`どうしで`+ - * / %`と比較ができ、桁あふれとゼロ除算はエラーです。`Long`を求めているところ（`val n: Long = 7`、`a + 1`、`a > 1`、引数）の整数のリテラルは`Long`になります。それ以外の`Int`は`n.toLong()`で変換し、`Long`は`toInt()`（収まらなければエラー）、`toDouble()`、`abs()`、`sign()`、`toString()`が使えます。`"123".toLong()`と`toLongOrNull()`でも作れます。`**`には使えません。辞書のキーや並べ替えには使えます。`Long`の配列も`xs * 2L`、`xs > 1L`、`sum() min() max() product() cumsum() argmax() argmin() toDouble() abs()`でまとめて計算できます（`mean`などの統計と、軸の指定は`Int`と`Double`だけ）。
- `Int`に戻すときは`toInt()`（0方向へ切り捨て）、`floor()`、`ceil()`、`round()`（ちょうど半分は大きい方）を使います。
- `text.toIntOrNull()`、`text.toLongOrNull()`、`text.toDoubleOrNull()`は、読めない数や範囲を超える数なら`null`を返します。
- 無限大や非数にはなりません。0で割るとエラー、表せる範囲を超えてもエラーです。
- 文字列から読むには、`stdlib/std.ln`の`toDouble(text)`を使います。

## 配列の演算

NumPyのように、`Int`か`Double`の配列をまとめて計算できます。多次元（配列の配列）も同じです。実行例は`examples/arrays.ln`です。

```
val x = [1.0, 2.0, 3.0]
print(x * 2.0 + x)                      // [3.0, 6.0, 9.0]
print(100 - [1, 2])                     // [99, 98]
print([[1, 2], [3, 4]].dot([[5, 6], [7, 8]]))   // 行列の積 [[19, 22], [43, 50]]
```

- `+ - * / %`と単項`-`は要素ごとです。`*`は行列の積ではありません。
- 配列と値では、値をすべての要素に適用します。どちらを左に書いても構いません。
- 配列どうしの形が違う場合は、NumPyと同じ規則で補います。内側の次元から順に比べ、足りない次元と長さ1の次元は繰り返します。たとえば行列＋ベクトルは、各行にベクトルを足します。それ以外の長さの違いはエラーです。
- `x += y`の`y`の次元は、`x`以下である必要があります。`+=`は数と配列のほか、文字列をつなぐときにも使えます。
- `transpose()`は行列の行と列を入れ替えます。3次元以上では軸を逆の順にし、`transpose(0, 2, 1)`のように順を書くこともできます。要素の型は問いません。
- `== != < <= > >=`は要素ごとに比べて`Bool`の配列を返します。大小の比較は数の配列だけです。配列全体が同じかを調べるには`(a == b).all((same) => same)`と書きます（形の違いは上の規則で補われます）。
- `select(条件)`は、条件（同じ形の`Bool`の配列）が真の要素を1次元で返します。`x.select(x > 0)`のように書きます。
- `x > 0 & x < 5`のように`&`、`|`で条件を組み合わせます。比較より弱いので括弧は要りません。`!`も要素ごとに使えます。
- `x[1 ..< 3]`は範囲の切り出しです。終端は含みません。`x[1 .. 3]`なら終端も含みます。行列では行を切り出します。列は`x.column(i)`、列の範囲は`x.columns(1 ..< 3)`で取り出します。
- `abs() sqrt() exp() log() sin() cos() toInt() floor() ceil() round()`は、配列の全要素に適用できます。
- `flatten()`は1次元に、`reshape(行, 列)`は行列に、`reshape(2, 3, 4)`は3次元の配列にします（要素数が合う必要があります）。大きさの1つを`-1`にすると、残りから決まります。
- `sum() mean() min() max()`は多次元なら全要素が対象です。軸も指定でき、行列の`sum(0)`は列ごと、`sum(1)`は行ごとです。3次元以上も同じで、`sum(0, 2)`のように複数の軸をまとめられます。指定した軸が結果からなくなります（[多次元の配列](#多次元の配列)）。
- `variance() std() median()`も同じ指定ができ、結果は`Double`です。分散と標準偏差は、NumPyの既定と同じく要素数で割ります（不偏分散ではありません）。CSVの形のデータを集計する例は`examples/stats.ln`です。
- `stdlib/array.ln`を`import`すると、`zeros(n)`、`ones(n)`、`zerosMatrix(行, 列)`、`onesMatrix(行, 列)`、`identity(n)`、`filled(n, 値)`、`filledMatrix(行, 列, 値)`で`Double`の配列を作れます。
- `Int`と`Double`は自動で変換しません。`toDouble()`で変換します。例外は`**`の右側だけです（下の「べき乗」）。
- `dot(other)`はベクトルなら内積、行列なら行列の積です。`mean()`は平均（`Double`）です。
- 要素ごとの関数は`x.map((v) => v.sqrt())`のように書きます。
- MPSの型規則が認めるのは、左が`Array<Int>`で右が`Int`か`Array<Int>`の場合だけです。それ以外は`.ln`だけで使えます。

### 多次元の配列

```
val t = (0 ..< 24).toArray().reshape(2, 3, 4)   // Array<Array<Array<Int>>>
print(t.sum(0, 2))          // [60, 92, 124]
print(t[1, 2, 3])           // 23（t[1][2][3] と同じ）
print(t[.., 0])             // [[0, 1, 2, 3], [12, 13, 14, 15]]
print(t[1, .., 1 ..< 3])    // [[13, 14], [17, 18], [21, 22]]

var m = [[1, 2], [3, 4]]
m[.., 0] = 0                // どの行も、最初の列を0にする
m[1, ..] = [7, 8]
m[.., 1] *= 10
print(m)                    // [[0, 20], [7, 80]]
```

- `[ ]`の中に、軸ごとの位置を`,`で区切って書けます。軸ごとに書けるのは、1つの位置、範囲（`a ..< b`、`a .. b`）、全体を表す`..`です。1つの位置を書いた軸は、結果からなくなります。
- 後ろの軸は省けます。`t[1]`は`t[1, .., ..]`と同じです。
- 範囲を変数で渡せるのは、初めの範囲より前がすべて1つの位置で、かつ最後に書いた軸だけです（`t[1, r]`）。ほかの軸では、その場に範囲を書きます。条件や番号の配列も同じです。
- 代入できるのは、1つの値か、選んだところと同じ形の配列です。代入では、形の違いは補いません。
- 負の位置や負の軸はエラーです。
- 軸の操作では、同じ深さの配列の長さがそろっている必要があります。
- 空の配列は、その中の長さを覚えていません。`[].reshape(0, 3)`は`[]`です。
- `get`のあるクラスでは、複数の位置は使えません。

### 要素への代入

`var`の配列と、クラスの`var`フィールドの配列は、要素へ代入できます。

```
var a = [1, 2, 3]
val before = a
a[0] = 10            // a = a.updated(0, 10) と同じ
a[1] += 5            // -= *= /= %= も使える
print(before)        // [1, 2, 3]（ほかの変数から見える配列は変わらない）

var m = [[1, 2], [3, 4]]
m[1][0] = 9

class Counter(var counts: Array<Int>) {
    fn add(i: Int) { this.counts[i] += 1 }
}
```

- 範囲、条件、番号の配列で、いくつもの要素をまとめて読み書きできます。

```
var b = [5, 1, 4, 2, 3]
print(b[b > 2])          // [5, 4, 3]（select と同じ）
print(b[[0, 4, 0]])      // [5, 3, 5]
b[0 ..< 2] = [7, 8]      // 同じ長さの配列か、
b[b > 4] = 0             // 1つの値を入れる
b[[4, 0]] *= 2
m[m < 0.0] = 0.0         // 条件は行列でもよい
```

- 配列は値のままです。コンパイルした実行（`--vm`、`--native`）では、ほかから見えない間だけ中身を直接書き換えるので、要素の数に関係なく速く動きます。既定のインタプリタでは、代入のたびに配列を写します。
- 位置、右辺の順に計算し、その後で配列を見ます。位置は1度だけ計算します。
- `val`の配列、引数、recordのフィールドには代入できません。文字列の文字も変えられません。

### べき乗

`a ** b`は`a`の`b`乗です。数にも配列にも使え、配列では形の違いを上の規則で補います。

```
2 ** 10            // 1024
x ** 2             // x が Double でも、整数の指数をそのまま書ける
[1.0, 4.0] ** 0.5  // [1.0, 2.0]
```

- `*`や前に付く`-`より強く、右からまとまります。`-2 ** 2`は`-4`、`2 ** 3 ** 2`は`2 ** 9`です。`-2`の2乗は`(-2) ** 2`と書きます。
- `Int`同士の結果は`Int`です。負の指数と、`Int`の範囲を超える結果は実行時エラーです。`2 ** 0.5`は型のエラーなので、`2.0 ** 0.5`と書きます。
- 左が`Double`なら、右の`Int`を`Double`に変換します（右が`Int`の配列なら変換しません）。結果が有限の数にならなければ実行時エラーです。

## 既定値

```
fn area(width: Int, height: Int = width): Int = width * height
print(area(3))
print(area(3, 4))
```

- 省略した引数の既定値は、呼び出しのたびに計算します。前にある引数を使えます。後ろの引数は使えません。
- レコードとクラスのフィールド、列挙子の値、メソッドの引数も、`= 値`で省けるようになります。この既定値からは、ほかのフィールドや引数、`this`は使えません。
- 引数は`名前 = 値`でも渡せます。関数、メソッド、構築、列挙子の値で使え、順序は自由です。値は書いた順に求め、省いた分はその後です。`?.`の呼び出しだけは、宣言の順に書きます。

```
record Conf(host: String = "localhost", port: Int = 80, tags: Array<String> = [])
val conf = Conf(port = 8080)

class Counter(var n: Int = 0, val step: Int = 1) {
    fn add(by: Int = 1, times: Int = 1) { this.n += by * times * this.step }
}
val counter = Counter(step = 2)
counter.add(times = 3)
```

## 拡張関数

`fn 型.名前(…)`と書くと、その型の値に`.名前(…)`で呼べる関数を足せます。中の`this`が、点の前の値です。

```
fn Int.twice() = this * 2
fn Array<T>.second<T>(or: T): T = if this.length > 1 then this[1] else or
fn T.let<T, R>(f: (T) -> R): R = f(this)      // どの型にも使える

print(3.twice())
print(["a"].second(or = "b"))
print("abc".let((s) => s.length() + 1))
```

- 点の前には、組み込みの型、レコード、クラス、`interface`、`enum`、関数の型引数を書けます。型引数は名前の後ろに並べます。nullになれる型には書けません（`x?.twice()`と呼びます）。
- 型の中で宣言したフィールドとメソッドが先で、次が拡張関数、最後が組み込みの操作です。親クラスと`interface`、`enum`への拡張も使えます。
- 使えるのは、同じファイルと、直接importしたファイルの拡張関数です。同じ型に同じ名前のものは1つだけです（`Array<Int>`と`Array<String>`も同じ型と数えます）。
- 中では`this.`を省けます（`fn P.area() = x * y`）。
- どの拡張関数を呼ぶかは、実行前の型で決まります。`::`での参照はできません。

## 戻り値のない関数

本体が`{ … }`の関数で結果の型を省略すると、`Unit`を返す関数になります。途中で抜けるには、値のない`return`を使います。

```
fn greet(name: String) {
    if name.isBlank() { return }
    print("hi " + name)
}
val run: (String) -> Unit = ::greet
```

値を返す`return`の式は、`return`と同じ行に書きます。

`()`は`Unit`のただ1つの値です。`Result<Unit, String>`の成功は`Success(())`と書きます。

## 文

```
x = 1          x += 1          x ??= 1          object.field = 1
print(x)       assert(x > 0)   return x
if a { } else if b { } else { }
when { a -> { } b -> { } else -> { } }
while a { }    do { } while a    break    continue
object.field += 1
for n in values { }    for i in 0 ..< 10 { }
defer { }      cancel task       yield value
if val x = value { } else { }
```

`when`の`else`は必須です。

### 値になる分かれ道

`if`、`when`、`match`は、値としても使えます。`{ … }`の中では、最後の値が全体の値になります。

```
val size = if n > 9 { "big" } else { "small" }        // if n > 9 then "big" else "small" も同じ
val half = if val x = found { x / 2 } else { 0 }
val sign = when { n < 0 -> -1, n == 0 -> 0, else -> 1 }
val name = match n {
    1 => "one"
    2, 3 => "few"
    4 ..< 10 => "some"
    else => {
        print("many")
        "many"
    }
}
```

- 値にする`if`と、値で分ける`match`には`else`が必要です（`true`と`false`の両方を書いた`match`を除く）。
- 値で分ける`match`の最初のケースは、数、文字列、`true`、`false`で始めます。2つ目からは定数の名前も書けます。上から順に`==`で比べ、範囲なら含まれるかを見ます。
- ブロックの途中で抜けるなら`return`や`break`、途中で値を決めるなら`yield`を使います。
- ブロックのラムダも、最後の値が結果になります。最後が呼び出しだけのときは、これまでどおり`return`を書きます。`fn`の`{ … }`は`return`が必要です。

### ラベル

内側から外側のループを抜けるには、ループの前に`名前:`を書き、`break 名前`か`continue 名前`とします。名前は同じ行に書きます。

```
search: for row in table {
    for x in row {
        if x < 0 { continue search }
        if x == wanted { break search }
    }
}
```

`i++`と`i--`は、`i += 1`と`i -= 1`と同じ文です。値としては使えません。

### 分割代入

レコードや配列の値を、まとめて名前で受け取れます。

```
record Pair<A, B>(first: A, second: B)
fn divide(n: Int, by: Int) = Pair(n / by, n % by)

val (q, r) = divide(17, 5)
val (head, _, last: Int) = [1, 2, 3]      // `_`は要らない値。型も書ける
for (name, age) in people { print(name) }
for i, (name, _) in people { print(i) }
```

レコードでは、名前の数がフィールドの数と同じでなければなりません。配列では長さを実行時に調べ、足りなければエラーです（余りは無視します）。`var (a, b) = …`なら変えられる変数になります。

### 繰り返しの刻み幅と番号

`for (i in 0 ..< 3) { … }`のように括弧で囲んでもかまいません。


```
for i in 0 ..< 10 step 3 { }      // 0 3 6 9
for i in 10 .. 0 step -5 { }      // 10 5 0
for i, x in values { }            // i は 0 から数えた番号、x は要素
```

- `step`は範囲を直接書いたときだけ使えます。負の数なら減っていきます。`..`は終わりの値を含み、`..<`は含みません。`step`はここ以外ではふつうの名前です。
- 始まり、終わり、刻み幅は、この順に最初に1度だけ計算します。刻み幅が0なら、リテラルでは型検査の、それ以外では実行時のエラー（`Division by zero`）です。
- 終わりと始まりの差が`Int`の範囲を超えると`Int overflow`になります。
- 番号は、配列、範囲、文字列で使えます。`for i, x in 10 ..< 0 step -3`のように刻み幅と一緒にも書けます。型を書くなら`for i: Int, x: Double in …`です。回っている配列の変数へ途中で代入しても、回る要素は変わりません。

`defer { }`は、囲む`{ … }`を出るときに動きます。ファイル直下に書くと、プログラムの最後（エラーで止まるときも含む）に、後に書いたものから動きます。

`if val`は、nullでない値か、`Result`の成功を取り出します。値がnullか失敗なら`else`へ進みます。

```
if val n = text.toIntOrNull() { print(n + 1) }
else if val v = half(3) { print(v) }     // half は Result<Int, String> を返す
else { print("none") }
```

`x`は最初の`{ … }`の中だけで使えます。失敗の中身を使うなら`match`で書きます。

`match`は文としても書けます。各ケースには、`{ … }`か1つの文を書きます。

```
match half(n) {
    Success(v) => total += v
    Failure(e) => { print(e)
        return }
}
```

- ケースは改行か`,`で区切ります。`return`、`break`、`continue`も使えます。
- すべてのケースを書くか、`else`が必要です。`Result`は`Success`と`Failure`の片方と`else`でも書けます。
- 値を使わないケースは`Success => …`のように`(v)`を省けます。

`if a != null { … }`や`a != null ? a.length : 0`の中など、nullでないと分かる場所では`T?`の変数を`T`として使えます。`var`は次に代入するまでです。nullでない値を代入すれば、その後も`T`として使えます。`a is Any && a is Int`のように型を重ねて調べると、狭いほうの型になります。

```
if a != null { a = a.append(1) }        // 右辺のaはnullではない
while node != null { node = node.next }
```

nullかもしれない値を代入した後は、もう一度調べます。ループの中では、後ろの代入が次の回に影響するので、代入より前の使用も絞り込まれません（ループの中で調べ直せば使えます）。関数やラムダが代入する`var`は絞り込まれません。

関数やメソッドの呼び出しは、`counts.put("a", 1)`のようにそれだけで文にできます。返した値は捨てます。`xs.append(1)`のような組み込みのメンバーは値を作るだけなので、代入か`print`が必要です。

## 式

弱い順に並べます。

| 演算子 | 意味 |
| --- | --- |
| `c ? a : b`、`x \|> f` | 条件式、パイプ |
| `\|\|`、`&&` | 論理 |
| `\|`、`&` | 真偽値と真偽値の配列の要素ごとの論理（`.ln`だけ） |
| `== !=`、`< <= > >=`、`in`、`is` | 比較、包含、型テスト |
| `?:` | null時の代わりの値 |
| `.. ..<` | 範囲。`a .. b`は`b`を含み、`a ..< b`は含まない。`1 .. 3`は`1 ..< 4`と同じ値で、表示も`1..<4`になる。`b`には`Int`の最大値を書けない（`Int overflow`） |
| `+ - concat`、`* / %` | 算術と文字列の連結 |
| 単項`- !` | |
| `.` `?.` `[i]` `(…)` `?(…)` `?` `as T` `with { }` | 後置 |

- `+`は、片方が文字列なら連結です。両方とも文字列である必要があります（暗黙の変換はありません）。`concat`も同じ意味です。
- 関数どうしは比べられません（`f == null`は書けます）。
- `< <= > >=`は、数どうしと文字列どうし（文字コード順）で使えます。文字列の大小比較は`.ln`だけです。
- 文字列テンプレートは`$"合計は${a + b}"`です。名前だけなら`$"Hi $name"`と書けます。`$`そのものは`\$`です。
- `"""`で囲むと、何行もの文字列を書けます（`$"""`ならテンプレート）。最初と最後の改行、そろっている行頭の空白は取り除きます。
- `if c then a else b`も書けます。片方が`T`でもう片方が`T?`なら、全体は`T?`です。片方が`Success(1)`でもう片方が`Failure("x")`なら、`Result<Int, String>`です。式の`match`のケース、`return`する値、配列の要素でも、`Success`と`Failure`を合わせて型を決めます。
- nullは、型が決まらない場所では`null as Int?`と書きます。条件式と`match`では、ほかの値の型から決まります（`c ? 3 : null`は`Int?`）。
- 条件式、`?:`、式の`match`では、値の代わりに`return`、`break`、`continue`を書けます。`match`のケースには、これらで終わる`{ … }`も書けます。`{ … }`の中で`yield v`とすると、`v`がそのケースの値になり、ブロックを抜けます。

```
val v = match half(n) { Success(x) => x, Failure(e) => return Failure(e) }
val name = user ?: return "nobody"
val price = match item {
    Free => 0
    Paid(n) => {
        val tax = n / 10
        yield n + tax
    }
}
```

`{ … }`は`yield`、`return`、`break`、`continue`のどれかで終わります。`collect`の中でも、ケースの`{ … }`の`yield`はそのケースの値です。

- `as`は実行時に検査するキャストです。`??=`と`?.`は[言語仕様](LANGUAGE_SPEC.md)のとおりです。`names?.length`のように、組み込みのメンバーにも`?.`を使えます。
- `x?`は`Result`の失敗をそのまま返します。使えるのは、`Result`を返す関数と、結果の型が`Result`だと分かるラムダの中だけです。伝える失敗の型は、その関数の失敗の型に入るものにします。`if c then f()? else 2`、`c ? f()? : 2`、`if f()? { … }`とも書けます。`f()?.name`と`f()?[0]`は、`f()`が失敗ならそれを返し、成功なら中身のメンバーや要素を読みます。条件式の`c ? [1] : [2]`は、`?`の前を空けます。
- `collect as Array<Int> { yield 1 }`、`async 式`、`await t as Int`、`taskScope as Int { … yield v }`。

- `a ?: b`は、`a`がnullなら`b`です。`b`もnullになれる値なら、全体も同じです（`x ?: y ?: 0`）。`a`がnullになれない呼び出しや計算なら誤りです（`"12".toInt() ?: 0`。`toIntOrNull()`の書き間違いなどが見つかります）。

### importなしで使えるメンバーと型

次のものはLunetで書いた[プレリュード](../stdlib/prelude.ln)にあり、使ったファイルにだけ読み込まれます。同じ名前の型やメンバーを自分で宣言すると、そちらが優先されます。

- どの値でも: `let(f)`（`f(値)`の結果）、`also(f)`（`f(値)`をして、値を返す）
- 配列: `isEmpty() isNotEmpty() first() last() firstOrNull() lastOrNull() indexOfFirst(f) none(f) forEach(f) mapIndexed((i, x) => …) flatMap(f) zip(配列) takeWhile(f) dropWhile(f) partition(f) chunked(n) windowed(n) groupBy(f)`
- `Int`と`Double`: `max(値) min(値) clamp(下限, 上限)`
- 文字列: `isEmpty() isNotEmpty() take(n) drop(n) replace(前, 後) lines() padStart(幅, 文字列 = " ") padEnd(幅, 文字列 = " ")`
- `Pair<A, B>(first, second)`: 2つの値の組。`zip`、`partition`、`groupBy`の結果に使います

```
for (name, score) in names.zip(scores) { print($"${name.padEnd(8)}${score}") }
val (even, odd) = (1 .. 10).partition((x) => x % 2 == 0)
for (key, words) in all.groupBy((w) => w.length()) { print(key) }
```

### 組み込みのメンバー

- 文字列: `trim() lowercase() uppercase() length() isBlank() startsWith(s) endsWith(s) contains(s) removePrefix(s) removeSuffix(s) repeat(n) split(s) chars()`。`indexOf(部分) reversed() toInt() toDouble()`は`.ln`だけで、読めない数はエラーです。`s[i]`は1文字、`s[a ..< b]`は部分文字列です（数え方は`length()`と同じ）
- 配列: `length sum() min() max() reversed() distinct() sorted() map(f) filter(f) any(f) all(f) find(f) fold(初期値, f) join(区切り)`、`append(値) concat(配列) updated(位置, 値) slice(開始, 終了) indexOf(値)`（`append`以降は`.ln`だけです。配列を作るものは新しい配列を返し、最大1,000万要素。`slice`は終了位置を含まず、`indexOf`はなければ-1）。`sum() min() max()`は`Array<Int>`と`Array<Double>`で使えます。`toDouble() mean() dot(other)`は「配列の演算」を参照してください
- `Int`: `abs() sign() toDouble()`
- `Double`: `abs() sqrt() exp() log() sin() cos() toInt() floor() ceil() round()`
- どの型にも`toString()`があります。
- 配列（`.ln`だけ）: `cumsum() product() argmax() argmin()`は数の配列（行列や多次元なら`cumsum(0)`、`argmax(1)`のように軸を1つ。`cumsum`は形を保ち、`argmax`と`argmin`はその軸が消えて番号が残ります。`product`は`sum`と同じで、全要素でも複数の軸でも使えます）、`count()`は`Bool`の配列の真の数（多次元可）、`count(条件)`、`contains(値)`、`take(n)`、`drop(n)`（足りなければあるだけ）、`reduce((a, b) => …)`（空はエラー）、`sortedBy((v) => キー)`（キーは数か文字列）。`join(区切り)`は文字列以外の配列にも使えます。
- 範囲は配列のメンバーをそのまま使えます（`(0 ..< 5).map((i) => i * i)`、`toArray()`）。
- `Double`と`Double`の配列は`pow(指数)`、`Double`は`format(小数の桁数)`が使えます。
- `for c in "text"`は1文字ずつ回します。
- `Result`: `map(f) mapError(f) flatMap(f) unwrapOr(値)`（`flatMap`の関数は、元と同じ失敗の型の`Result`を返します）

## 関数とラムダ

```
fn add(a: Int, b: Int = 10): Int = a + b      // 本体は `= 式` か `{ … return … }`
fn first<T: Named & Aged>(items: Array<T>): T = items[0]
native fn reverse(s: String): String = "string.reverse"

fn square(x: Double) = x ** 2                 // `= 式` なら、結果の型を省略できる

add(b = 2, a = 1)          // 名前付き引数
first<Int>([1])            // 型引数の明示
values.map((n) => n * 2)   // ラムダ。型が分かる場所では引数の型を省略できます
values.map(n => n * 2)     // 引数が1つなら、括弧も省けます
values.map({ it * 2 })     // 引数が1つなら it。括弧の外に書く形は下
val f = (n: Int) => n + 1
val g: (Int) -> Int = { it + 1 }
val g = function<(Int) -> Int> { (n) => n * 10 }
::add      ::object.method      ::object?.method      ::Type.method
```

genericな宣言の中では、型引数`T`の値には`T`そのものと`null`（`T?`のとき）だけを入れられます。`T`の値は、`T?`、`Any?`と、境界に書いた型（`T: Named`なら`Named`）として使えます。境界のない`T`には`null`も入るので、`Any`としては使えません（`T: Any`と書きます）。`T`をほかのgenericな関数や型の型引数にも渡せます（`emptyMap<T, Int>()`）。その境界も守ります。

最後の引数がラムダなら、括弧の外に`{ … }`で書けます。引数が1つなら`it`と書けます。`x => …`と`{ … }`の引数の型は、期待する型から決まります。`val f = x => x + 1`のように決まらないところでは、`(x: Int) => x + 1`と書きます。

```
xs.map { it * 2 }
xs.fold(0) { a, b => a + b }
xs.forEach { x =>
    val y = x * x
    print(y)
}
```

`if`、`while`、`for`などの`{`の前では、`{`は本体の始まりです。そこでラムダを渡すには、括弧で囲みます（`if (xs.any { it > 2 }) { … }`）。

`= 式`で書いた関数とメソッドは、結果の型を省略できます。型は本体から決まり、後ろや別のファイルに書いた関数を呼んでいてもかまいません。次の場合は書く必要があります。

- 自分自身を（ほかの関数を通してでも）呼ぶ関数
- 本体に、その関数から抜ける`return`や`?`がある関数
- 本体だけでは型が決まらない関数（`[]`、`null`、片方の型が分からない`Success(1)`など）
- `override`のメソッド、抽象メソッド、`native fn`、値を返す`{ … }`の関数


### 末尾再帰

`tailrec fn`と書くと、最後に自分を呼ぶところをループに直します。何回繰り返しても、再帰の深さは増えません。

```
tailrec fn gcd(a: Int, b: Int): Int = if b == 0 then a else gcd(b, a % b)
```

- 最後の呼び出しとして使えるのは、`return`する値、`= 式`の本体、それらの`if … then … else`・`c ? a : b`・`&&`・`||`の枝、`Unit`を返す関数の最後の文です。ほかの場所で自分を呼ぶと誤りです（`1 + f(n - 1)`など）。
- 結果の型を書き、呼び出しではすべての引数を渡します。拡張関数とメソッドには使えません。

型引数とラムダの型は、次のものから推論します。決まらなければ、書くように伝えます。

- 引数の型と、期待する型。`val b: Box<Int> = Box(empty())`や`c ? empty() : [1]`のように、入れ子の引数や条件式でも使います。
- ブロックのラムダの結果は、`return`した値の型です。`return`する値がなければ`Unit`です。`Int`と`null`を返せば`Int?`になります。
- `J { (a) => a }`（`fun interface J<T>`）の型引数は、期待する型から決まります。期待する型がなければ`J<Int> { … }`と書きます。

## 入力と引数

次の関数を`native fn`で宣言して使います。名前は自由で、`=`の後の文字列が対象を決めます。

```
native fn hasLine(): Bool = "io.hasLine"        // まだ入力があるか
native fn readLine(): String = "io.readLine"    // 1行読む（改行は含まない）
native fn readText(bytes: Int): String = "io.readText"          // UTF-8でちょうどこのバイト数を読む
native fn args(): Array<String> = "io.args"     // ファイル名の後ろに書いた引数
native fn write(text: String): Bool = "io.write"                 // 改行を付けずに書く
native fn printError(message: String): Bool = "io.writeError"   // 1行をエラー出力に書く
```

```powershell
.\bin\lunet.exe examples/greet.ln Hi
```

- 入力が終わった後に`readLine()`を呼ぶと、実行中のエラーになります。先に`hasLine()`を確認します。
- 入力の文字コードは、コンソールの既定のものです。
- MPSの「Run Lunet File」や保存済みモデルの実行には、入出力をつながないため、これらは使えません（`Unknown native function`になります）。
- 入力を繰り返し読むループも、ステップの上限を消費します。

## 標準ライブラリ

`stdlib/std.ln`（数、文字列、配列、乱数、日付）と`stdlib/io.ln`（入力と引数）に、`native fn`の宣言をまとめています。書いているファイルからの相対パスで`import`します。`build_cli.py`は`dist/stdlib/`にもコピーします。

```
import "../stdlib/std.ln"

print(substring("lunet", 0, 3))          // lun
print(indexOf("lunet", "net"))           // 2（なければ -1）
print(replace("a-b-c", "-", "+"))        // a+b+c
```

importすると、そこで宣言している関数名（`max`、`count`、`args`など）は、そのファイルで定義できなくなります。必要な関数だけを使いたい場合は、`native fn`の行を自分のファイルに書きます。実行例は`examples/stdlib.ln`です。

## 文字を番号で扱う

1文字ずつ調べる処理は、`stdlib/text.ln`で文字をUnicodeの番号にすると速くなります。

```
import "../stdlib/text.ln"

val c = codes("a漢")               // [97, 28450]。長さは length() と同じ
print(c.map((n) => n >= 'a' && n <= 'z'))
print(fromCodes(c, 1, 2))          // 漢（c[1 ..< 2] の文字列）
```

`fromCodes`は、範囲が配列からはみ出すときと、文字ではない番号があるときにエラーになります。使用例は`compiler/lexer.ln`です。

## 数値計算、グラフ、集合

- `stdlib/numeric.ln`: `linspace` `arange` `minimum` `maximum` `clip` `percentile` `covariance` `correlation` `standardize` `fitLine`（最小二乗の直線）、`solve`（連立方程式）`inverse` `det`、`randomUniform(seed, 個数)` `randomNormal(seed, 個数)`、`parseTable(CSVの文字列, 見出しの有無)`、`fail(文)`（エラーで止める）。分散などは要素数で割ります。実行例は`examples/numeric.ln`です。
- `stdlib/plot.ln`: `lineChart(題, x, y)`と`scatterChart(題, x, y)`がSVGの文字列を返します。保存には`stdlib/files.ln`の`writeFile`と`--allow-files`を使います。実行例は`examples/plot.ln`です。
- `stdlib/set.ln`: `emptySet<T>()`か`setOf(配列)`で作り、`add` `addAll(配列)` `has` `remove` `size` `isEmpty` `clear`と、`union` `intersect` `minus`（新しい集合を返す）が使えます。要素は追加順の`items()`。速さは辞書と同じです。実行例は`examples/set.ln`です。
- `stdlib/std.ln`の`millis()`は経過時間（ミリ秒）で、2回の差を使います。

## JSON

`stdlib/json.ln`で読み書きします。値は`Json`型で、数は書いてあるままの文字で持つので、大きな整数も崩れません。

```
import "../stdlib/json.ln"

val json = parseJson("{\"name\": \"Lunet\", \"tags\": [\"typed\"], \"n\": 3}").unwrapOr(Json.Null)
print(json.field("name").text())          // Lunet
print(json.at("tags.0").text())           // typed（点で区切ってたどる。数は配列の位置）
print(json.field("n").int() + 1)          // 4
val made = jsonOf([Pair("ok", jsonBool(true)), Pair("xs", jsonInts([1, 2]))])
print(jsonText(made))                     // {"ok":true,"xs":[1,2]}
print(prettyJson(made))                   // 字下げと改行つき
```

- 読む: `parseJson(文字列)`は`Result<Json, String>`で、読めなければ理由と位置（`Expected ':' at line 1, column 6`）が失敗に入ります。
- たどる: `field(名前)`、`get(位置)`、`at("a.b.0")`。なければ`Json.Null`が返り、`isNull()`で分かります。`has(名前)`、`keys()`、`items()`、`entries()`、`size()`。
- 取り出す: `text()` `int()` `long()` `double()` `bool()`は型が違えば`""`、`0`、`0L`、`0.0`、`false`。`textOrNull()`などは`null`。配列は`strings()` `ints()` `doubles()`。
- 作る: `jsonOf(組の配列)`、`jsonString` `jsonInt` `jsonLong` `jsonDouble` `jsonBool`、`jsonStrings` `jsonInts` `jsonDoubles`、`Json.Null`、`Json.Items(配列)`。`set(名前, 値)`と`without(名前)`は新しい値を返します。
- 書く: `jsonText(値)`は1行、`prettyJson(値, 字下げ = 2)`は読みやすい形。実行例は`examples/json.ln`です。

## 日付と時刻

`stdlib/time.ln`です。`DateTime`は年月日・時分秒・ミリ秒と、UTCからのずれ（分）を持ちます。

```
import "../stdlib/time.ln"

val t = now()                                   // この機械の時間帯。utcNow() は UTC
print(t.toString())                             // 2027-01-02T10:05:09.123+09:00
print(t.format("yyyy/M/d (E) HH:mm"))           // 2027/1/2 (Sat) 10:05
print(t.plusDays(30).dateText())                // 2027-02-01
print(t.toMillis())                             // 1970-01-01T00:00Z からのミリ秒（Long）
val d = parseDateTime("2027-01-02T10:05:09+09:00")   // 読めなければ null
```

- 作る: `now()`、`utcNow()`、`fromMillis(ミリ秒, ずれ)`、`dateTimeOf(年, 月, 日, 時, 分, 秒, ミリ秒, ずれ)`（範囲を外れればエラー）、`parseDateTime(文字列, ずれ)`（`2027-01-02`、`T10:05`、`:09.123`、`Z`や`+09:00`まで）。
- 進める: `plusMillis` `plusSeconds` `plusMinutes` `plusHours` `plusDays` `plusMonths`（月末を超えれば月末）。`withOffset(分)`と`toUtc()`は同じ瞬間を別の時間帯で。
- 見る: `weekday()`（0が日曜）、`dayOfYear()`、`dateText()`、`timeText()`、`toString()`（ISO 8601）、`format(書式)`（`yyyy MM dd HH mm ss SSS`、0詰めなしの`M d H m s`、`E`曜日、`xxx`ずれ）。`daysBetweenDates(a, b)`、`epochMillis()`、`zoneOffset()`。
- 暦の計算は`daysFromCivil(年, 月, 日)`と`civilFromDays(日数)`（1970-01-01からの日数）で、`stdlib/std.ln`の`isLeapYear` `daysInMonth`も使えます。

## 正規表現

`stdlib/regex.ln`です。Lunetだけで書いてあるので、どの実行方式でも同じに動きます。

```
import "../stdlib/regex.ln"

val date = regex("(\\d{4})-(\\d{2})-(\\d{2})")
val m = date.find("on 2027-01-02")               // 最初に合うところ。なければ null
print(m?.group(1))                               // 2027
print(date.findAll(text).map { it.value })
print(date.replace(text, "$3.$2.$1"))            // $1 は組、$0 は全体
print(regex(",\\s*").split("a, b,c"))          // [a, b, c]
print(regex("hello", true).matches("HeLLo"))     // 大文字と小文字を区別しない
```

- 書けるもの: 文字、`.`、`[a-z]` `[^…]`、`\d \w \s`と大文字の否定、`\b \B`、`^ $`、`( )`と`(?: )`、`|`、`* + ? {n} {n,} {n,m}`と後ろの`?`（最短）、`\.`や`\u0041`のエスケープ。
- `regex(文字列)`は書き方が違えばエラーにします。`tryRegex`は`Result<Regex, String>`を返します。
- `Match`は`value` `start` `end`（文字の位置。`end`は含まない）と`groups`（組ごとの文字列。合わなかった組は`null`）を持ち、`group(n)`でも取れます。
- `matches`（全体が合うか）、`containsMatch`、`find(text, from)`、`findAll`、`replace`、`replaceWith((m) => …)`、`split`。照合は後戻りで、繰り返しが深いと`Regex takes too many steps`で止まります。

## 辞書

`stdlib/map.ln`の`Map<K, V>`を`import`して使います。

```
import "../stdlib/map.ln"

val counts = emptyMap<String, Int>()
counts.put("a", (counts.get("a") ?: 0) + 1)
print(counts.has("a"))       // true
counts.remove("a")
print(counts.size())         // 0
```

`keys()`は追加順のキーの配列、`values()`は同じ順の値の配列です。検索・追加・上書き・削除の速さは件数にほとんど依存しません。消したキーをもう一度入れると、最後に並びます。実行例は`examples/map.ln`です。

- 作る: `Map<K, V>()`、`emptyMap<K, V>()`、`mapOf(組の配列)`（`mapOf(names.zip(ages))`）
- 数える、まとめる: `update(キー, 最初の値, (今の値) => 新しい値)`、`getOrPut(キー, () => 値)`
- 回す: `for (key, value) in map.entries() { … }`
- ほか: `isEmpty()`、`removeWhere((key, value) => …)`、`clear()`

## ファイルの読み書き

`stdlib/files.ln`に`readFile`、`writeFile`、`appendFile`、`fileExists`、`directoryExists`（フォルダがあるか）、`listFiles`、`deleteFile`、`createDirectory`（1段だけ作る。あれば何もしない）、`deleteDirectory`（空のフォルダだけ）、`temporaryDirectory`（新しい一時フォルダを作って場所を返す。消すのは自分で行う）があります。`--allow-files`を付けて実行したときだけ動き、付けないと呼び出した時点でエラーになります。付けた場合、プログラムは実行した人が触れるファイルをすべて読み書きできます。信頼できないプログラムには付けないでください。

```powershell
.\bin\lunet.exe --allow-files main.ln
```

相対パスは、実行した場所が基準です。内容はUTF-8で、読めるのは約1MBまでです。

## ほかのプログラムの実行

`stdlib/system.ln`に次の関数があります。

| 関数 | 動作 |
| --- | --- |
| `run(command: Array<String>): Int` | プログラムを実行して終わるまで待ち、終了コードを返す。先頭がプログラム、残りが引数。始められなければ`-1` |
| `output(command, input = ""): Output` | 実行して、`Output(code, text, errors)`（終了コード、標準出力、エラー出力）を返す。`input`は標準入力に渡す |
| `outputs(commands, inputs = [], together = 0, seconds = 0): Array<Output>` | いくつも同時に実行する。答えは`commands`の順。`together`は同時に動かす数（0ならCPUの半分、最大64）、`seconds`は1つの時間の上限（0なら無制限。過ぎると止めて`code`は`-2`）。出力が1MBほどを超えたものは止めて、`code`は`-3` |
| `env(name): String` | 環境変数。なければ空の文字列 |
| `programPath(): String` | 実行ファイル自身の場所。`lunet`で実行しているときは空の文字列 |
| `exit(code: Int)` | すぐに終わる |

`run`、`output`、`outputs`、`env`は`--allow-run`を付けて実行したときだけ動きます。引数はシェルを通さずに渡します。`run`で実行したプログラムの入力と出力は、そのまま画面につながります。`output`で受け取れるのは、標準出力とエラー出力のそれぞれ約1MBまでです。信頼できないプログラムには付けないでください。

## テスト

`lunet --test`は、プログラムを実行して、出力をソースに書いた期待と比べます。Lunetで書いた`lunet`（[作り方](NATIVE.md#javaを使わずに作る)）だけの機能です。

```
// sums.ln
print([1, 2].sum())     //> 3
print(1 / 0)
//! Division by zero
//!   at sums.ln:3:9
```

```powershell
bin\lunet --test sums.ln
```

| 書き方 | 意味 |
| --- | --- |
| `//> 文` | 出力の1行。書いた順に、すべての出力と比べる |
| `//! 文` | エラーの1行。型検査などの、実行前のエラーにも使う。あれば、終了コードが1であることも確かめる |
| `//---`だけの行 | ファイルを別々のプログラムに分ける。エラーの行番号は、分けた後のもの |

- どちらも書かなければ、終了コードが0なら成功です。`assert(条件)`だけのテストが書けます。
- 行の終わりの空白は比べません。
- フォルダを渡すと、直下の`.ln`のうち、期待の書いてあるものと、名前が`_test.ln`で終わるものを実行します。複数のファイルやフォルダも渡せます。
- プログラムは入力なしで、CPUの半分の数まで同時に動きます。1つが60秒を超えたら失敗です。
- `--allow-files`と`--allow-run`は、テストするプログラムへの許可です。
- `--test --update`は、期待を今の結果に書き直します。行数が同じなら元の場所に、違えばプログラムの最後にまとめて書きます。間違った結果も書き込むので、差分を確かめてください。文字列の中の`//>`のように、書き直すとプログラムまで変わるものは、そのままにして失敗として伝えます。
- 失敗があれば、場所と最初に違う行を表示して、終了コード1で終わります。

## 対話実行

Javaを使わない`lunet`（[作り方](NATIVE.md#javaを使わずに作る)）をソースなしで動かすと、1行ずつ試せます。

```text
> val xs = [1, 2, 3]
> xs * 2
[2, 4, 6]
> fn sq(n: Int) = n * n
> sq(7)
49
```

- 値はそのまま見せます。文と宣言は覚えます。括弧が閉じていなければ、続きの行を待ちます（空の行で終わります）。
- 同じ名前を宣言し直すと、前のものと入れ替えます。
- `:list`は覚えているもの、`:undo`は最後の1つを忘れる、`:clear`はすべて忘れる、`:quit`は終わりです。
- 入力のたびに、覚えているものを初めから動かし直します。時間のかかる計算、乱数、時刻、ファイルへの書き込みを覚えさせると、毎回もう一度動きます。エラーになった入力は覚えません。
- 入力した行から標準入力は読めません。ファイルやほかのプログラムを使うときは、`lunet --allow-files --allow-run`で始めます。

## 整形

```powershell
.\bin\lunet.exe --format examples/numbers.ln
```

ファイルを書き換えて、変わったものの名前を出します。いくつでも渡せます。`--check`も付けると、書き換えずに、整っていないものの名前だけを出します（あれば終了コードは1）。

- 字下げ（4文字）、字の間の空白、続いた空の行をそろえます。行の分け方は変えません。
- `<`と`>`、`?`と`[`と`(`の前の空白は、意味に関わるので、書いてあるままにします。
- 引数や条件の続きの行は、もう1段深くても直しません。行末のコメントの下に並べたコメントも動かしません。
- 字句に誤りのあるファイルは整形しません。

## ファイルを分ける

```
// colors.ln
val names = ["red", "blue"]
private val secret = 5
fn colorName(i: Int): String = names[i]
record Color(name: String)
```

```
import "colors.ln" as colors
import "shapes.ln"

val c: colors.Color = colors.Color(colors.names[0])
print(colors.colorName(1))
```

- `as`を付けたファイルの名前は、`colors.`の後ろだけで使えます。同じ名前を持つファイルを、両方とも使えます。拡張関数はどちらの書き方でも、そのまま`値.名前()`と呼びます。
- `private`を付けた関数、型、`val`、`typealias`は、そのファイルの中だけで使えます。
- 2つのファイルに同じ名前の`val`があれば、使ったところで誤りになります。自分のファイルの`val`は、import先のものより優先です。
- 使われる`val`だけが、最初に1回計算されます。順番は、importされる側のファイルが先で、同じファイルの中では上からです。
- import先のほかの文（`print`など）は実行されません。
- `var`は、import先の関数や型からも、importした側からも使えません。最初に実行するファイルの変数は、import先からは使えません。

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
- メンバーは`name`か`this.name`で参照します。引数や中の変数に同じ名前があれば、そちらが優先です。
- フィールドとメソッドに`private`を付けると、その型の中だけで使えます。同じ型のほかの値のものは読めます（`o.x`）。継承したクラスや、外の拡張関数からは使えません。
- クラスの`{ }`の中にも`var count = 0`のようにフィールドを書けます。構築のときには渡せません。最初の値にほかのフィールドは使えず、型は数、文字列、真偽値のリテラルなら省略できます。
- `p.copy(y = 9)`は、一部のフィールドを変えたレコードを作ります（`with`と同じ結果）。
- `typealias Table<T> = Array<Array<T>>`で、型に別の名前を付けられます。元の型と区別はしません。
- 型パラメータには`out`、`in`、上限`T: A & B`を付けられます。上限が型パラメータなら（`<T: Named, U: T>`）、その上限のメンバーも使えます。
- `match`は列挙子をすべて書くか、`else`が必要です。`Result`は`Success(v)`と`Failure(e)`で分けます。値を使わなければ`Success =>`のように名前を省けます。
- 場合の中の値も、その場で分けられます（`Some(Circle(r)) => …`、`Node(Leaf(a), Node(_, Leaf(c))) => …`）。使わない値は`_`と書きます。同じ場合を分けて書いたときは、上から順に最初に合うものが選ばれ、網羅性は入れ子の場合も数えます。入れ子にできるのは`enum`の値だけで、`Result`の中は名前で受けてから別の`match`で分けます。結果の型が決まらない場合は`match s as Int { … }`と書きます。

### 演算子

次の名前のメソッドか拡張関数があると、自分の型に演算子を使えます。

| メソッド | 書き方 |
| --- | --- |
| `plus minus times div rem pow` | `a + b` `a - b` `a * b` `a / b` `a % b` `a ** b`（`a += b`なども） |
| `unaryMinus` | `-a` |
| `compareTo`（`Int`を返す） | `a < b` `a <= b` `a > b` `a >= b` |
| `contains` | `x in a` |
| `get` `set` | `a[i]` `a[i] = v` |
| `toArray` | `for x in a { }` |

```
record V(x: Int, y: Int) {
    fn plus(o: V) = V(x + o.x, y + o.y)
}
fn Int.times(v: V) = V(v.x * this, v.y * this)     // 2 * v
```

`Map`と`Set`もこれを使っているので、`counts["a"] = 1`、`"a" in counts`、`for (key, value) in counts { }`と書けます。`counts["a"]`は、なければ`null`です。

## エラー

文法の誤り、存在しない名前、型の誤りは、何も実行する前に行と列を付けて表示します。型の誤りと、型の定義どうしの誤り（未実装のメソッドなど）は、最大20件をまとめて表示します。定義の誤りがある間は、文の型は調べません。文法の誤りと存在しない名前は、ファイル直下の文（関数や型の定義は1つ全体）ごとに1件ずつ表示します。これらがある間は、型は調べません。文字列の閉じ忘れなど、字句の誤りは最初の1件です。

```
Lunet: main.ln:2:13: Right side of + must be Int, not Bool
```

先頭の「ファイル名:行:列」は、import先のファイルで見つかった誤りなら、そのファイルを指します。

型の検査はMPSの型規則とは別の実装です。静的に型が決まらない一部の箇所は通し、実行時の検査に任せます。このため、MPSで赤くなるコードがすべてここでエラーになるとは限りません。

ゼロ除算、整数の桁あふれ、配列の範囲外、ステップの上限超えは、実行中のエラーです。止まった場所を「ファイル名:行:列」で表示し、関数の中なら関数名も付けます。

```
Lunet: Division by zero
  at lib.ln:1:26 in half
```
