
---
sessionId: session-261016-155740-1nxk
---

# 進め方

### 次は「変数参照」がおすすめです
`val x = 10` と `val expression = 10 * 500` の表示確認まで完了したので、次は **変数参照 → スコープ → 型推論 → 演算の型検査** の順に進めます。一度に全段階を実装せず、各段階でMPS上の動作を確認します。

次の到達目標：
```text
val x = 10
val expression = 10 * 500
val y = x + 20
```

今回は���順の提案のみです。既存AST・ノードIDを維持し、元の`.mps`を編集する方針を継続します。`source_gen`は直接編集しません。

### その後のフェーズ
型検査まで安定した後で、InterpreterかGeneratorかを選び、実行結果を確認する段階に進みます。現時点では実行方式を決めず、関数・制御構文・文字列連結・暗黙の型変換も後回しにします。

# 技術方針

### 現状
- `languages/Lunet/models/Lunet.structure.mps`：3種類のLiteralと`BinaryExpression`があり、演算子は`+ - * /`に制限済みです。
- `languages/Lunet/models/Lunet.editor.mps`：プロパティセル、子ノードセル、縦・横レイアウトの既存定義を参考にできます。
- `Lunet.constraints.mps`と`Lunet.typesystem.mps`：ルールは未定義です。
- Sandboxには既存の2宣言があります。GeneratorはMappingConfigurationのみで、実行処理はまだありません。

### 追加する定義
対象モデルは上記の`languages/Lunet/models/`配下です。Sandboxの変更先は`languages/Lunet.sandbox/models/Lunet.sandbox.mps`です。

1. **変数参照**：Structureに`VariableReference extends Expression`と必須参照`target: VariableDeclaration[1]`を追加。Editorでは参照先の`name`を表示します。名前文字列のコピーではなく、宣言ノードへの参照にします。`VariableDeclaration`は独自の`name`プロパティを持つため、参照表示・補完がそれを使うよう明示します。
2. **スコープ**：Constraintsで、同じ`File.statements`のうち現在の宣言より前にある変数だけを候補にします。自己参照・前方参照・別Fileへの参照を不可とし、同一File内の重複名は診断します。
3. **型推論**：Structureに抽象`Type`と`IntType`・`StringType`・`BoolType`を追加。Type SystemでLiteral、宣言の初期値、参照先宣言から型を伝播します。型注釈の入力構文はまだ追加しません。
4. **演算の型検査**：`BinaryExpression`の両辺を`IntType`に限定し、結果も`IntType`にします。`"Lunet" + 20`や`true * 2`は型エラーにします。整数除算の実行仕様・ゼロ除算は実行フェーズで扱います。

外部MPS言語のConcept ID・role・参照形式はイン��トール済みMPSの定義やサンプルで確認し、推測で作成しません。

# 検証

### 各段階での検証
- XMLの構文、ID重複、imports、追加した参照先、既存定義を静的検証します。
- Sandboxの既存2宣言を維持し、`y`の参照先が実際に`x`の宣言ノードであることを確認します。
- スコープと型検査の正例・負例を検証します。不正例を通常のSandboxに残さない方針です。
- MPSのMake・モデル検査を実行できる環境で確認します。実行できない項目は未検証として報告します。

### MPS上で人間が確認する項目
- `val y = x + 20`の表示と、`x`への参照移動・名前変更の追従。
- 補完に前方宣言・自分自身・別Fileの宣言が出ないこと。
- 型が適切に推論され、不正な演算に診断が出ること。
- 既存のLiteral・BinaryExpressionの表示と編集が壊れていないこと。

# Delivery Steps

###   Step 1: VariableReferenceとサンプルASTを追加
Sandboxで`val y = x + 20`を参照付きASTとして表現できるようにします。
- `Lunet.structure.mps`に必須の`target`参照を持つ`VariableReference`を追加します。
- `Lunet.editor.mps`に参照先の名前を表示するEditorを追加します。
- `Lunet.sandbox.mps`の既存2宣言を残し、`x`を参照する`y`を追加します。
- ID・参照整合性と既存Editorへの影響を検証します。

###   Step 2: 変数参照のスコープと重複名診断を実装
同じFileの先行宣言だけを安全に参照できるようにします。
- `Lunet.constraints.mps`で`target`の候補を先行する変数宣言に限定します。
- 自己参照・前方参照・別File参照を不正とし、重複名を診断します。
- 既存参照にも制約が適用されることを検証します。

###   Step 3: Literal・宣言・参照の型推論を実装
整数・文字列・真偽値の型が宣言と参照に伝播するようにします。
- `Lunet.structure.mps`に`Type`と3種類の具体型を追加します。
- `Lunet.typesystem.mps`にLiteral、VariableDeclaration、VariableReferenceの推論規則を追加します。
- 未設定・未解決参照でも型検査が例外で停止しない���とを確認します。

###   Step 4: BinaryExpressionの整数演算を型検査
四則演算は整数同士だけ許可され、結果は整数型になります。
- `Lunet.typesystem.mps`に両辺の型制約と結果型の規則を追加します。
- 既存の`10 * 500`と新しい`x + 20`が正常であることを検証します。
- 文字列・真偽値を含む演算の診断と、ネストした整数演算の型伝播を検証します。
