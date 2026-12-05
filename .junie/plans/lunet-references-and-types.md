---
sessionId: session-261016-155740-1nxk
---

# 実装範囲（前段階の記録）

### 到達目標
確認済みの2宣言を維持し、次を扱えるようにします。
```text
val x = 10
val expression = 10 * 500
val y = x + 20
```
実装順は **変数参照 → スコープ → 型推論 → 整数演算の型検査** です。各段階を独立した確認ポイントにします。

- 同じFile内の先行宣言だけを参照可能にします。自己参照・前方参照・別File参照は禁止し、同一File内の重複名を診断します。
- 整数・文字列・真偽値の型を推論します。四則演算は整数同士だけ許可します。
- 元の`.mps`のみを編集し、既存ノードID・参照を維持します。`source_gen`は直接編集しません。
- Interpreter／Generatorによる実行、関数、制御構文、文字列連結、暗黙変換は今回の対象外です。

今回は計画専用セッションのため、ファイル変更は行いません。以下は実装依頼を受けた次の実装セッションで実施する手順です。

# 技術設計

### 現状と利用するパターン
`Lunet.structure.mps`には抽象`Expression`、3種類のLiteral、必須の`left/right`を持つ`BinaryExpression`があります。`Lunet.editor.mps`のプロパティセル・子ノードセル・横方向コレクションを踏襲します。`Lunet.constraints.mps`と`Lunet.typesystem.mps`にはまだルールがありません。

`VariableDeclaration.name`は独自プロパティであり、`INamedConcept.name`ではありません。既存Structureを不用意に移行せず、参照表示と候補名にこの独自プロパティを明示的に使用します。

### モデル契約
```text
VariableReference extends Expression
  target: VariableDeclaration[1]  // 参照リンク

abstract Type
IntType extends Type
StringType extends Type
BoolType extends Type
```
参照は名前文字列のコピーではなく宣言ノードへのリンクです。スコープは参照を含む宣言の位置を基準に、`File.statements`の先行要素だけから計算します。既存リンクが範囲外になった場合も検査対象とします。重複名は非型検査ルールで診断します。

型推論はLiteralから具体型を与え、宣言には初期値の型、参照には参照先宣言の型を伝播します。`BinaryExpression`は両辺を`IntType`に制約し、結果を`IntType`にします。未入力・未解決参照では例外を出���ず、循環参照でも検査が停止しないようにします。型ノードには診断で識別できる最小Editorを用意します。

### 変更ファイル
- `languages/Lunet/models/Lunet.structure.mps`：参照Conceptと型Conceptを追加。
- `languages/Lunet/models/Lunet.editor.mps`：宣言名を表示する参照Editorと型Editorを追加。
- `languages/Lunet/models/Lunet.constraints.mps`：参照候補のスコープと名前表示を定義。
- `languages/Lunet/models/Lunet.typesystem.mps`：推論・整数演算制約・重複名診断を追加。
- `languages/Lunet.sandbox/models/Lunet.sandbox.mps`：既存2宣言を残し、`x`への参照を持つ`y`を追加。

外部MPS言語のConcept ID・role・参照形式は、インストール済みMPSの定義や付属サンプルから確認します。不明なIDは推測せず、根拠が確認できない場合は実装を止めて報告します。

### 連携
StructureのConceptをEditorが表示し、Constraintsが参照範囲を制限し、Type SystemがASTの型を検査します。新しい実行基盤やモジュールは追加しません。
```mermaid
graph LR
  S[Structure] --> E[Editor]
  S --> C[Constraints]
  S --> T[Type System]
  B[Sandbox AST] --> E
  B --> C
  B --> T
```

# 検証

### 自動検証
- XML構文、ノードIDの重複、imports、参照先、既存ノードの維持を検証します。
- Sandboxの`y`が名前文字列でなく実際の`x`宣言を参照していることを確認します。
- スコープの正例と自己参照・前方参照・別File参照・重複名の負例を検証します。
- 3種類のLiteralと宣言・参照の型伝播、ネストした整数演算を確認します。
- `"Lunet" + 20`や`true * 2`の型エラー、未入力・未解決・循環参照で例外や無限再帰がないことを検証します。
- 利用可能なMPSビルド・検査手段でMake／モデル検査を実行します。実行環境がなければ静的検証と実行検証を区別して報告し、不正例は通常のSandboxに残しません。

### 引き渡し
変更ファイル・実装内容・検証結果を報告します。UI操作が必要な表示、補完、参照移動、宣言名編集後の表示追従は未実行項目として、人間向け確認リストに記載します。

# 完了済みの前段階

### ✓ Step 1: VariableReferenceと参照付きSandboxを実装
既存2宣言に加えて`val y = x + 20`を参照付きASTとして表現できます。
- `Lunet.structure.mps`に必須参照`target`を持つ`VariableReference`を追加します。
- `Lunet.editor.mps`に独自`name`プロパティを表示する参照Editorを追加します。
- `Lunet.sandbox.mps`に`x`宣言ノードを参照する`y`を追加します。
- XML・ID・参照整合性と既存ノードの維持を検証します。

### ✓ Step 2: 先行宣言スコープと重複名診断を実装
同じFileの先行宣言だけが有効な参照候補になります。
- `Lunet.constraints.mps`で参照元宣言より前の変数を候補にし、独自`name`を候補表示に使用します。
- 自己参照・前方参照・別File参照が既存リンクでも不正になることを確認します。
- `Lunet.typesystem.mps`の非型検査ルールで同一Fileの重複名を診断します。
- 正常な`y`とスコープ違反・重複名の負例を検証します。

### ✓ Step 3: Literal・宣言・参照の型推論を実装
���数・文字列・真偽値の型が宣言と参照へ伝播します。
- `Lunet.structure.mps`に抽象`Type`と3種類の具体型を追加します。
- `Lunet.editor.mps`に型を識別できる最小Editorを追加します。
- `Lunet.typesystem.mps`にLiteral・宣言・参照の推論規則を追加します。
- 未入力・未解決参照・循環参照で検査が異常停止しないことを検証します。

### ✓ Step 4: 整数四則演算の型制約を実装
四則演算が整数同士に限定され、結果も整数型になります。
- `Lunet.typesystem.mps`で`BinaryExpression`の両辺と結果型を制約します。
- `10 * 500`、`x + 20`、ネストした整数演算の成功を検証します。
- 文字列・真偽値を含む演算の診断を検証します。
- 利用可能ならMPSのMake・モデル検査を実行し、変更内容と未検証のUI確認項目を報告します。

# 次段階：Block・関数・条件分岐

ユーザー承認により前段階の対象外を拡張します。既存モデルとSandboxを維持し、元の`.mps`のみを編集します。README・AGENTSの仕様説明も更新します。FunctionCall・実行機能・全経路return検査は対象外です。

参照には変数とParameterの共通の抽象宣言を利用し、独自nameと既存IDを維持します。lexical scopeは内側から先行宣言を集め、外側の宣言とParameterを扱い、子Block・自己・前方・別Fileを除外します。同一スコープの重複名を診断し、内側スコープのshadowingを許可します。比較演算は整数同士、結果Boolに限定します。欠損ノードでは型方程式を必要に応じて抑制します。

# Delivery Steps

### ✓ Step 5: Block・型注釈
- BlockとEditor、変数の任意型注釈を追加し、既存推論を維持して初期値との一致を検査します。
- XML・ID・外部定義と既存ノードの整合性を確認します。

### ✓ Step 6: Parameter・Function・Return
- Parameter、FunctionDeclaration、ReturnStatementとEditorを追加します。
- VariableReferenceをParameterにも対応させ、注釈・戻り値の型規則を追加します。

### ✓ Step 7: lexical scope
- File・Blockの先行宣言、関数Parameter、親スコープを扱います。
- 同一スコープ重複診断、shadowing、既存リンク・不完全ASTの扱いを確認します。

### ✓ Step 8: 比較式・if
- ComparisonExpressionとIfStatement、Editor、整数比較・Bool条件の型規則を追加します。

### ✓ Step 9: Sandbox・検証・引き渡し
- 関数宣言・ifの正常例を既存Sandboxに追加します（FunctionCallは追加しません）。
- 静的整合性・正負例を検証し、利用可能なMake／Check Model手段を確認します。
- README・AGENTSを更新し、UI・MPS実行の未検証事項と壊れやすい箇所を報告します。

# 次段階：関数呼び出し・Interpreter

ユーザー承認によりFunctionCallと実行系を対象に追加します。既存ID・独自name・Sandboxを維持し、生成物は直接編集しません。外部MPS定義は実環境で確認します。MPS接続が大きい場合は独立Java Runtime APIまでとし、未接続を明記します。

### ✓ Step 10: FunctionCallの構造・Editor・スコープ
- FunctionDeclarationへの必須参照とExpressionの引数リストを持つExpressionを追加します。
- 独自関数名とカンマ区切り引数を表示し、同じFileの関数を前方・再帰も含め候補にします。
- XML・ID・参照と既存モデル維持、未解決・欠損ケースを検証します。

### ✓ Step 11: FunctionCallの型検査
- 引数個数、対応するParameterとの型一致、戻り値型の伝播を実装します。
- 正負例と未解決・入力途中の安全性を検証します。

### ✓ Step 12: else・論理演算
- optional else BlockとEditorを追加し、既存lexical scopeを維持します。
- Bool専用の論理二項式・否定式、Editor、型規則を追加します。
- 欠損ケースを含む整合性と正負例を検証します。

### ✓ Step 13: Java Interpreterと実行テスト
- Value、宣言identityベースのEnvironment、Interpreter、return伝播、RuntimeErrorを実装します。
- Literal、変数、整数演算、比較、論理短絡、関数呼出し、Block、if/elseを実行します。
- lexical scope・再帰・不完全AST・実行時エラーとresult=30を自動テストします。
- MPS接続APIを調査し、接続範囲と実行入口を明確にします。

### ✓ Step 14: Sandbox・ドキュメント・検証
- 既存例を維持し関数呼出しとif/elseの正常例を追加します。
- README・AGENTSに構成、検証済み手順、拡張時の注意を記載します。
- 全検証と利用可能なMake／Check Modelを確認し、未検証UI項目を報告します。