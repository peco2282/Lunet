# import とモジュールの設計

状態: 推奨案で実装した（2026-12-07、Javaで検証、MPS未確認）。段階1と2（関数と型のimport）まで。`ImportDeclaration`は`File.imports`ではなく、`File.statements`の先頭に置く文にした。

## 実装前の状態

- 実行の単位は`File`ルート1つ。`SavedModel.load`はモデル内の指定名の`File`を1つ読み、`Interpreter.executeFile`はその中だけを索引する。
- 関数呼出し・型・変数の参照は、同じ`File`に限る。`FunctionCall`のscopeと型規則、実行時の`functions`／`records`／`objectDeclarations`がこれを前提にしている。
- 参照はノードへの直接リンクで、名前解決はしない。`SavedModel`は別モデルへの参照（`to=`）を拒否する。

## 推奨案（最初の段階）

| 項目 | 推奨 |
| --- | --- |
| モジュールの単位 | `File` 1つが1モジュール |
| 構文 | `import other`（`File`への参照を持つ`ImportDeclaration`。`File`の先頭に置く） |
| 範囲 | 同じMPSモデル内の`File`だけ |
| 公開するもの | 直下の関数（native関数を含む）、record、class、interface |
| 公開しないもの | 直下の変数と実行文 |
| 推移性 | なし。使うモジュールは自分でimportする |
| 循環import | 許可（宣言しか取り込まないので初期化順がない） |
| 名前の衝突 | 自分の宣言とimportした宣言、import同士の同名は診断する |
| 実行 | 入口の`File`の文だけを実行する。importされた`File`の文は実行しない |

この案なら、初期化順序と可変状態の共有を後回しにできる。importされた関数は、定義元の`File`の関数だけを呼べる（定義元の直下の変数は参照できないので、関数本体がそれに依存する場合は診断する）。

## 変更箇所

1. **構造・Editor**: `ImportDeclaration`（参照`target`は`File`）、`File.imports`。
2. **scope（constraints）**: 関数呼出し・関数参照・型参照・生成・メソッド参照の候補に、importした`File`の公開宣言を足す。
3. **型規則**: 参照先が自分かimport先の公開宣言であることを検査する。import先の関数本体が定義元の直下の変数を使う場合を診断する。重複名・自己import・同じ`File`の二重importを診断する。
4. **Interpreter**: 入口から参照されるimport先を集めて索引する。所属の判定（同じ`File`か）を「宣言元の`File`と、その呼出し元がimportしているか」に変える。実行予算は全体で1つ。
5. **SavedModel／run.py**: 1モデル内の複数`File`を読み、入口の名前を指定する（今の引数のまま）。
6. **Sandbox**: ライブラリ用の`File`を1つ足し、`main`からimportする例を置く。

## 段階

1. 関数のimport（構造・scope・型規則・実行）
2. record・class・interfaceのimport（継承・実装・genericの所属検査を含む）
3. 検討: 定数（`val`）の公開と初期化順、`export`による非公開、別モデル

## 決定（推奨案を採用）

1. 直下の関数と型はすべて公開する（`export`はない）。
2. 変数は公開しない。import先の宣言が定義元の直下の変数を使う場合は診断する。
3. 対象は同じモデル内の`File`だけ。

## 未対応

- 別モデルの`File`、`val`定数の公開と初期化順、非公開の指定、選択import。
- MPS上の補完と表示は未確認。
