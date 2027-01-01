# Lunet 入門

`.ln`の書き方を短くたどります。詳しい規則は[テキスト構文](TEXT_SYNTAX.md)にあります。

## 1. 実行する

JDK 17以降とPython 3を用意し、プロジェクトの直下で一度だけjarを作ります。

```powershell
python languages/Lunet.runtime/build_cli.py
```

`hello.ln`に`print("Hello")`と書いて実行します。

```powershell
.\languages\Lunet.runtime\dist\lunet.cmd hello.ln
```

Javaの代わりに、Cコンパイラで[`bin/lunet`を作る](NATIVE.md#javaを使わずに作る)こともできます。作った後はCコンパイラも要りません。ソースを書かずに動かすと、1行ずつ試せます（[対話実行](TEXT_SYNTAX.md#対話実行)）。

```powershell
.\bin\lunet.exe hello.ln
```

## 2. 値と型

```
val name = "Lunet"          // 変更できない
var count = 0               // 変更できる
count += 1
print($"${name}: ${count}")             // Lunet: 1

val ratio = count.toDouble() / 4.0      // Int と Double は自動で混ざらない
print(ratio)                            // 0.25
```

## 3. 関数と型の定義

```
record Item(name: String, price: Int)

fn total(items: Array<Item>): Int = items.map((item) => item.price).sum()

val cart = [Item("pen", 120), Item("note", 200)]
print(total(cart))                                      // 320
print(cart.sortedBy((item) => -item.price)[0].name)     // note
```

## 4. 失敗と「ない」こと

```
fn divide(a: Int, b: Int): Result<Int, String> =
    if b == 0 then Failure("zero") else Success(a / b)

print(match divide(6, 2) { Success(v) => v, Failure(e) => -1 })     // 3

val missing: Int? = null
print(missing ?: 10)                                                // 10

fn describe(text: String): String {
    if val n = text.toIntOrNull() { return $"number ${n}" }         // nullでなければ、nに入れて進む
    return "text"
}
print(describe("12"))                                               // number 12

fn half(a: Int): Result<Int, String> {
    val v = match divide(a, 2) { Success(x) => x, Failure(e) => return Failure(e) }
    return Success(v)                                               // 上の行は divide(a, 2)? とも書ける
}
print(half(8))                                                      // Success(4)
```

## 5. 配列でまとめて計算する

```
val x = [1.0, 2.0, 3.0, 4.0]
print(x * 2.0 + 1.0)                    // [3.0, 5.0, 7.0, 9.0]
print(x.select(x > x.mean()))           // [3.0, 4.0]
print(x ** 2)                           // [1.0, 4.0, 9.0, 16.0]
for i, v in x { print(i + v.toInt()) }  // iは0からの番号。1 3 5 7を1行ずつ
print(x.std().format(3))                // 1.118

val table = [[1.0, 10.0], [2.0, 20.0]]
print(table.column(1))                  // [10.0, 20.0]
print(table.sum(0))                     // [3.0, 30.0]
```

## 6. 短く書く

```
val (low, high) = [3, 9, 5, 12].partition((n) => n < 6)     // 2つに分けて、それぞれに名前を付ける
print(high)                                                 // [9, 12]

val size = if high.length > 1 { "many" } else { "few" }     // ifは値になる
print(size)                                                 // many

print(match high[0] { 7, 8, 9 => "near ten", else => "other" })     // near ten

fn Int.squared() = this * this                              // 既存の型にメンバーを足す
print(5.squared())                                          // 25

class Counter(var count: Int = 0) {
    fn add(by: Int = 1) { count += by }
}
val counter = Counter()
counter.add()
counter.add(by = 10)
print(counter.count)                                        // 11

print(high.map { it * 2 })                                  // 最後の引数のラムダは外に書ける。[18, 24]

record V(x: Int, y: Int) { fn plus(o: V) = V(x + o.x, y + o.y) }
print(V(1, 2) + V(3, 4))                                    // plusがあれば + を使える。V(4, 6)

var xs = [1, 2, 3]
xs[0] = 10                                                  // varなら要素を書き換えられる
xs[xs > 9] = 10                                             // 条件に合う要素をまとめて書き換える
for (x, name) in xs.zip(["a", "b", "c"]) { print($"${name}=${x}") }     // a=10 b=2 c=3を1行ずつ
```

## 7. ライブラリを使う

`import`は、書いているファイルからの相対パスです。次はプロジェクトの`examples`に置く場合です。

```
import "../stdlib/numeric.ln"

val x = [0.0, 1.0, 2.0]
val line = fitLine(x, x * 2.0 + 1.0)
print(line)                             // [2.0, 1.0]
```

自分で分けたファイルも同じように使えます。`import "shapes.ln" as shapes`なら、`shapes.area(…)`のように名前を付けて呼びます。外に見せない関数や`val`には`private`を付けます。

## 次に読むもの

- `examples/`の各ファイル
- [テキスト構文](TEXT_SYNTAX.md)
- [やることの一覧](BACKLOG.md)
