# エディタで使う

`bin/lunet --language-server`は、エディタに補完や誤りを答える言語サーバーです。[Language Server Protocol](https://microsoft.github.io/language-server-protocol/)で、標準入出力を使って話します。Javaは要りません。先に[`bin/lunet`を作ります](NATIVE.md#javaを使わずに作る)。

## できること

| 機能 | 内容 |
| --- | --- |
| 誤りの表示 | 打つたびに、構文と型の誤りを示します。import先の誤りは、`import`の行に出ます |
| 補完 | 変数、関数、型、キーワード。`.`の後ろでは、フィールド、メソッド、拡張関数、組み込みの操作、`enum`の場合、`import … as`の中の名前 |
| 説明 | 名前の型か宣言と、`/** … */`のコメント |
| 定義へ移動 | import先とプレリュードにも移ります |
| 参照の検索 | 開いているファイルと、そこからimportするファイルの中 |
| 引数の案内 | `(`と`,`で、引数の名前と型 |
| 見出し | 関数、型、ファイル直下の変数 |
| 整形 | `--format`と同じ |

保存していない変更も、ほかのファイルからのimportに使われます。

## VS Code

1. `editors/vscode`フォルダを`%USERPROFILE%\.vscode\extensions\lunet-0.2.0`（Windows以外は`~/.vscode/extensions/lunet-0.2.0`）へコピーし、VS Codeを再起動します。
2. `bin`に`PATH`が通っていなければ、設定の`lunet.path`に`D:/Workspace/Lunet/bin/lunet.exe`のように書きます。

`bin/lunet`を作り直すときは、先にVS Codeを閉じます。Windowsでは、動いている実行ファイルを書き換えられません。サーバーがおかしいときは、コマンドの「Lunet: Restart Language Server」で起動し直します。記録は「出力」の「Lunet」にあります。

本物のVS Codeでの動作は未確認です。拡張は、VS Codeの代わりの模型（`tests/editor.js`）で確かめています。

## ほかのエディタ

言語サーバーを自分で設定できるエディタなら、次のように書きます。どれも未確認です。

- コマンド: `D:/Workspace/Lunet/bin/lunet.exe --language-server`
- 対象: `*.ln`（言語の名前は`lunet`）

IntelliJ IDEAなどのJetBrains製品では、プラグイン「LSP4IJ」で、上のコマンドを新しい言語サーバーとして登録します。

## まだできないこと

- 名前の変更と、書き忘れた`import`の追加
- `$"…"`の中の式の、説明と定義への移動（補完はできます）
- `import "…"`のファイル名の補完
- 開いていないファイルからの参照は、検索に出ません。
- 構文の誤りがある間は、型の誤りを出しません。
