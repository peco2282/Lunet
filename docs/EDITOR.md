# エディタで使う

`bin/lunet --language-server`は、エディタに補完や誤りを答える言語サーバーです。[Language Server Protocol](https://microsoft.github.io/language-server-protocol/)で、標準入出力を使って話します。Javaは要りません。先に[`bin/lunet`を作ります](NATIVE.md#javaを使わずに作る)。

## できること

| 機能 | 内容 |
| --- | --- |
| 誤りの表示 | 打つたびに、構文と型の誤りを示します。import先の誤りは、`import`の行に出ます |
| 補完 | 変数、関数、型、キーワード。`.`の後ろでは、フィールド、メソッド、拡張関数、組み込みの操作、`enum`の場合、`import … as`の中の名前。`import "…"`の中では、ファイルとフォルダの名前 |
| 説明 | 名前の型か宣言と、`/** … */`のコメント。`$"…"`の中の式でも使えます |
| 定義へ移動 | import先とプレリュードにも移ります |
| 参照の検索 | エディタで開いているフォルダの中の`.ln`すべて。開いていないファイルも探します |
| 名前の変更 | 変数、関数、型、フィールド、メソッド（上書きしたものも一緒に）など。参照の検索と同じ範囲を変えます |
| 書き忘れた`import`の追加 | 知らない名前の誤りで、その名前を持つファイルの`import`を足せます |
| 引数の案内 | `(`と`,`で、引数の名前と型 |
| 見出し | 関数、型、ファイル直下の変数 |
| 整形 | `--format`と同じ |

保存していない変更も、ほかのファイルからのimportに使われます。

名前の変更は、変えた後のプログラムをもう一度調べてから答えます。関係するファイルに誤りがあるとき、変えると誤りが出るとき、同じ名前のほかのものを指してしまうときは、理由を示して何も変えません。プレリュードの名前と、`import "…"`の中のファイル名は変えられません。

フォルダの中を探すのは、8段までの2,000ファイルまでです。名前が`.`で始まるフォルダと`node_modules`は見ません。フォルダを開いていなければ、開いているファイルと同じフォルダと、そのimport先のフォルダを探します。

## VS Code

1. `editors/vscode`フォルダを`%USERPROFILE%\.vscode\extensions\lunet-0.3.0`（Windows以外は`~/.vscode/extensions/lunet-0.3.0`）へコピーし、VS Codeを再起動します。
2. `bin`に`PATH`が通っていなければ、設定の`lunet.path`に`D:/Workspace/Lunet/bin/lunet.exe`のように書きます。

`bin/lunet`を作り直すときは、先にVS Codeを閉じます。Windowsでは、動いている実行ファイルを書き換えられません。サーバーがおかしいときは、コマンドの「Lunet: Restart Language Server」で起動し直します。記録は「出力」の「Lunet」にあります。

デバッガはエディタからは使えず、コマンドラインの`lunet --debug`です（[説明](DEBUG.md)）。JetBrains製品から使うプラグインは今後の課題です。

本物のVS Codeでの動作は未確認で、確認の予定もありません（JetBrains製品で確かめます）。拡張は、VS Codeの代わりの模型（`tests/editor.js`）で確かめています。`editors/vscode`の色分けの定義は、CLionでも使います。

## CLion

`.ln`とCの両方を見るならCLionが向いています。画面での動作は未確認です。

### `.ln`

1. 色分け: 設定の「Editor → TextMate Bundles」で`editors/vscode`フォルダを加えます。
2. 補完や誤り: プラグイン「LSP4IJ」を入れ、`D:/Workspace/Lunet/bin/lunet.exe --language-server`を、`*.ln`の言語サーバーとして登録します。

### C

ルートの`CMakeLists.txt`をCMakeプロジェクトとして読み込みます（フォルダとして開いていれば、`CMakeLists.txt`を右クリックして読み込む）。CLion付属のMinGW（gcc）のままでも、clangでも使えます。Visual Studioの`cl`では使えません。`bin/lunet`を作るだけなら、CMakeは要りません。

| ターゲット | 内容 |
| --- | --- |
| `runtime` | `runtime/lunet.c`だけをコンパイルし、警告を見る |
| `program` | 1つの`.ln`を実行ファイルにする。**`lunet.c`の中をデバッガで追うときは、これを使う** |
| `lunet` | 今のソースの`lunet`を、ビルド用のフォルダに作る。`bin/`は変えない |
| `bin` | `bootstrap/build`で`bin/lunet`を作り直す |
| `check` | `bin`の後、Javaを使わない確認（`tests/run.ln`）をすべて行う |

- `program`が使う`.ln`は、CMakeのオプション`-DLUNET_PROGRAM=examples/numbers.ln`で選びます。初めは`examples/hello.ln`です。
- `lunet`で`.ln`を動かすときは、実行構成の引数にファイル名を書き、作業フォルダをリポジトリのルートにします。プログラムは別のプロセスで動くので、ブレークポイントは`program`の方で使います。
- `runtime/machine.c`は、`lunet.c`や生成されたCとつながって初めてコンパイルできます。一度`lunet`をビルドすると、つながりが分かるようになる見込みです。
- gccで`runtime`をビルドすると、警告が4つ出ます。生成されたCに続きがある宣言についてのもので、問題ありません。
- `bin`は、`bin/lunet.exe`が言語サーバーとして動いている間は失敗します。先にLSP4IJの画面でサーバーを止めます。

## ほかのエディタ

言語サーバーを自分で設定できるエディタなら、次のように書きます。どれも未確認です。

- コマンド: `D:/Workspace/Lunet/bin/lunet.exe --language-server`
- 対象: `*.ln`（言語の名前は`lunet`）

IntelliJ IDEAなどのJetBrains製品では、プラグイン「LSP4IJ」で、上のコマンドを新しい言語サーバーとして登録します。

## まだできないこと

- `$"…"`の中では、引数の案内が出ません。
- 構文の誤りがある間は、型の誤りを出しません。
