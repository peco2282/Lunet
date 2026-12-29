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

文法の誤りと、存在しない名前は、実行前に行と列を付けて表示します。型の誤りは実行前には分からず、その場所を実行したときにエラーになります（行番号は付きません）。実行できるのは10万ステップまでです。

## 未対応

配列、record、class、interface、enum、generics、ラムダ、nullable、`for`、`when`、import、引数の既定値と名前付き引数、静的な型検査。
