# テキスト構文（.ln）

`.ln`ファイルは、MPSを使わずに実行できます。現在は言語の一部だけに対応しています。

```powershell
python languages/Lunet.runtime/run.py examples/hello.ln
```

出力されるのは`print`の内容だけです。文字コードはUTF-8です。

## 書き方

```
// 行コメント
val name = "Lunet"
var count: Int = 0

fn add(a: Int, b: Int): Int {
    return a + b
}

fn double(n: Int): Int = n * 2

while count < 3 {
    count += 1
}

if count == 3 {
    print("done: " concat name)
} else if count > 3 {
    print(add(count, 1))
} else {
    print(double(count))
}
```

- 文は改行か`;`で区切ります。`()`の中では式を複数行に分けられます。外では、演算子を行末に置いても次の行へは続きません。
- 型は`Int`、`String`、`Bool`です。引数と戻り値の型は必須、変数の型は任意です。
- 演算子は、弱い順に`||`、`&&`、`== !=`、`< <= > >=`、`+ - concat`、`* / %`、単項`- !`です。
- 文字列の連結は`+`ではなく`concat`です。文字列の中では`\n` `\t` `\"` `\\`が使えます。
- 関数はファイル直下にだけ書けます。後ろで定義した関数も呼べます。
- 変数は使う前に宣言します。`{}`の中の変数は外から見えません。内側の同名の変数は外側を隠します。

## エラー

文法の誤り、存在しない名前、型の誤りは、何も実行する前に行と列を付けて表示します。表示するのは最初の1件です。

```
Lunet: Line 2, column 13: Right side of + must be Int, not Bool
```

## 型の規則

- `+ - * / %`と単項`-`は`Int`、`concat`は`String`、`&& || !`は`Bool`だけを受け付けます。暗黙の型変換はありません。
- `< <= > >=`は`Int`どうし、`== !=`は同じ型どうしを比べます。
- `if`と`while`の条件は`Bool`です。
- 注釈のない変数の型は、初期値の型です。代入する値は同じ型にします。
- 引数の個数と型、戻り値の型を検査します。
- ブロックで書いた関数は、すべての経路で`return`する必要があります。`break`のない`while true`は、次の行に進まないものとして扱います。

ゼロ除算、整数の桁あふれ、10万ステップの上限超えは、実行中のエラーです（行番号は付きません）。

## 未対応

配列、record、class、interface、enum、generics、ラムダ、nullable、`for`、`when`、import、引数の既定値と名前付き引数。
