# デバッガとプロファイラ

`lunet`には、行ごとに止めて変数を見るデバッガと、どの行と関数に時間がかかったかを数えるプロファイラがあります。どちらも`lunet`が命令列を動かすときだけ使えます（`--compile`、`--native`、`.lnc`、`--test`とは組み合わせられません）。エディタからは使えず、コマンドラインで動かします。JetBrains製品から使う専用のプラグインは、今後の課題です。

## 仕組み

`--profile`か`--debug`を付けると、コンパイラが文の始まりごとに`MARK`命令を置きます（[命令列](BYTECODE.md#命令)）。ふつうの実行では`MARK`がないので、速さは変わりません。`--debug`では、文ごとにそこで見える変数（名前、種類、レジスタ）も命令列に書き出し、デバッガがそれを読んで値を表示します。

## プロファイラ

```powershell
.\bin\lunet.exe --profile examples/numbers.ln
```

プログラムの出力の後に、標準エラーへ2つの表を出します。

```
Profile: 0.412 s in all. The lines that took the most time, with how often they ran:
   seconds  share       times  line
     0.398  96.7%     1346269  fib.ln:2 in fib
     0.003   0.6%           1  fib.ln:11 in main
     ...

The functions that took the most time, including what they called:
   seconds  share       calls  function
     0.411  99.8%           1  main (fib.ln)
     0.398  96.7%     1346269  fib (fib.ln)
```

- 1つ目は行ごとです。`seconds`は、その行の文の始まりから、次の文の始まりまでにかかった時間の合計です。呼び出した関数の中の文が始まるまでの時間も含みます。`times`は、その行の文が始まった回数です。
- 2つ目は関数ごとで、呼び出した関数の中で使った時間も含みます。再帰では、いちばん外側の呼び出しだけを数えます。
- 行は30個、関数は20個まで出します。プログラムがエラーで終わったときも出します。
- `= 式`で書いた関数は、本体が1つの文として数えられます。ラムダの中の文も数えます。

## デバッガ

```powershell
.\bin\lunet.exe --debug tests/debug.ln
```

プログラムの最初の文の前で止まり、`(lunet) `の後に命令を待ちます。止まるたびに、`ファイル:行 in 関数`と、その行のソースを表示します。

| 命令 | 動作 |
| --- | --- |
| `c` / `continue` | 次のブレークポイントまで動かす |
| `s` / `step` | 次の文まで動かす。呼び出した関数の中にも入る |
| `n` / `next` | この関数の次の文まで動かす（呼び出しは飛び越える） |
| `f` / `finish` | この関数から戻るまで動かす |
| `b 12`、`b other.ln:5` | その行にブレークポイントを置く。`b`だけで一覧 |
| `d 1` | 番号のブレークポイントを消す |
| `p` | そこで見える変数をすべて表示する |
| `p name` | 1つの変数を表示する。関数の外の変数（グローバル）も探す |
| `bt` | 動いている関数を、内側から順に表示する |
| `l` | この行の前後のソースを表示する |
| `q` | プログラムを止める |
| `h` | 命令の一覧 |

空の行は、前の命令を繰り返します。

```
Lunet debugger. The program stops before its first statement; h lists the commands.

debug.ln:13 in main
>   13  val names = ["a", "b"]
(lunet) b 8
  Breakpoint 1 at 8
(lunet) c

debug.ln:8 in total
>    8          sum += doubled + i
(lunet) p
  doubled = 0
  x = 0
  i = 0
  sum = 0
  xs = [0, 1]
(lunet) bt
  #0 debug.ln:8 in total
  #1 debug.ln:16 in main
```

- 表示する値は`print`と同じ形で、文字列は引用符で囲みます。まだ値の入っていないグローバル変数は、そう表示します。
- ブレークポイントと`step`は、文の始まりで止まります。`= 式`で書いた関数は本体の式が1つの文で、ラムダの中の文でも止まります。`for`は、回すたびに止まりません。
- プログラムがエラーで終わるときは、その場所で止まり、`bt`で呼び出しの並びを見られます。そこでは変数は見られません。
- デバッガの命令は標準入力から読むので、プログラム自身が標準入力を読むときは混ざります。
- 表示は標準エラーへ、プログラムの出力は標準出力へ出ます。
