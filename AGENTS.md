# AIエージェント向け作業指針

このファイルはプロジェクト全体に適用します。プロジェクト概要は[README.md](README.md)、MPS版の現状・手動確認手順は[legacy/mps/README.md](legacy/mps/README.md)、現行仕様は[docs/LANGUAGE_SPEC.md](docs/LANGUAGE_SPEC.md)、残項目は[docs/DEVELOPMENT_PROGRESS.md](docs/DEVELOPMENT_PROGRESS.md)を参照してください。

## 方針（2026-12-30決定）

- **本体はテキスト版`.ln`です。** MPS版は凍結して`legacy/mps/`に残し、新機能は`.ln`だけに追加します。依頼がない限りMPSモデルへ機能を追加しません。以下のMPSに関する指針と仕様は、MPSモデルを扱うときに適用します。
- **開発の中心はLunetとCです（2027-01-01決定）。** コンパイラと道具はLunetで書き、C（`runtime/`）は実行時の土台だけにします。Java版（`java/`）は、Lunet版と結果を照合するために当面残します。
- **数値計算を先に実用にします。** 汎用の言語を目指す方針は変えません。
- **実行は当面インタプリタです。** 将来はインタプリタでもバイナリでも動くようにする構想で、独自の命令列とVMは`.ln`用に実装済みです（`--vm`と`--build`。[仕様](docs/BYTECODE.md)）。既定の実行は構文木のインタプリタのままです。`.ln`の構文や意味を変えたら`VmCompiler`も合わせ、`tests/VmRuntimeTest.java`に比較を加えます。命令や組み込みの操作を増やしたら、Cへの変換（`CTranslator`と`lunet.c`。[仕様](docs/NATIVE.md)）も合わせます。Lunetで書いたコンパイラ（`compiler/`）も同じ結果になるように直します（`tests/`の`Lexer`・`Parser`・`Checker`・`Compiler`・`SelfCompile`が比べます）。結果が変わったら`tests/conformance/`を`bin/lunet --test --update`で書き直し、差分を確かめます（[手順](docs/NATIVE.md#javaを使わずに確かめる)）。`bootstrap/lunet.c`は生成物で、`compiler/`、`tools/`、`cli/`が新しい文法を使うときだけ書き出し直します（[手順](docs/NATIVE.md#bootstraplunetcを新しくする)）。
- **まず自分用です。** 公開とライセンスは後で判断します。

## 作業の基本

- ユーザーへの説明・変更報告・ドキュメントは、特に指定がなければ日本語で記述します。
- 依頼に必要な最小限の変更に留め、既存の実装・Sandbox例を保持してください。
- モデル編集・型検査と保存済みモデル用Java Interpreterを実装しています。依頼なしに実行基盤の拡張、新モジュール、関数・制御構文の追加などを行わないでください。
- 既存のユーザー変更を上書き・巻き戻ししないでください。コミットは明示的な依頼がある場合のみ行います。

## 編集対象

- フォルダの役割は[README](README.md#構成)にあります。依存の向きは`cli` → `tools` → `compiler` → `stdlib`で、逆向きの`import`を加えません。
- 言語定義は`legacy/mps/languages/Lunet/models/`内の元の`.mps`を編集します。
- Sandboxは`legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps`です。
- Javaランタイムの元ソースは`java/src/lunet/runtime/`、開発用入口は`java/run.py`です。`.msd`は変更されておらず、このJavaソースはMPS Makeに統合されていません。
- モジュール設定は`.mpl`／`.msd`です。依存関係の変更が必要な場合だけ編集します。
- `source_gen`、`source_gen.caches`、`classes_gen`およびGenerator配下の同種の生成物は直接編集しません。修正は元モデルで行います。
- IDEの個人設定、キャッシュ、ログを作業対象に含めないでください。

## MPSモデルの安全性

- モデルは`persistence version="9"`のXMLです。XMLとして正しいだけではMPSモデルの正当性は保証されません。
- 既存のモデルID・ノードID・Concept ID・プロパティ／リンクIDを不要に変更しないでください。ファイル全体の再整形・再採番は避けます。
- 追加時は`languages`、`imports`、`registry`、参照先を整合させ、モデル内のノードID重複を防ぎます。registryの短縮indexは各モデルの定義に従います。
- 外部MPS言語のConcept ID・role・参照形式は、使用環境のMPS定義や付属サンプルから確認します。不明なIDを推測しないでください。確認できなければ作業を止め、必要な情報を報告します。
- projectional editorのUI操作と、保存されたモデルのテキスト編集は別です。実際に操作していないUI動作を確認済みと報告しないでください。

## 維持する言語仕様

- `VariableDeclaration.name`は独自プロパティです。`INamedConcept.name`への置換や継承変更を暗黙に行わないでください。参照表示と補完候補名も独自プロパティを使います。
- `VariableReference.target`は共通marker interface `IValueDeclaration`への必須参照で、`VariableDeclaration`と`Parameter`が実装します。両者の独自nameを使い、表示名や`resolve`文字列だけで参照を表現しないでください。
- lexical scopeはFile／Blockの先行変数、親スコープの先行変数、包含関数のParameterを扱います。自己・前方・子Block・別File参照を認めません。補完候補だけでなく既存リンクの妥当性も確認します。内側の同名宣言は外側を遮蔽します。
- 同じFile／Block内の重複変数名、同じ関数内の重複引数名を診断します。関数本体のBlockはParameterより内側のスコープです。
- 基本のLiteralは整数・文字列・真偽値で、配列Literalもあります。初期値から宣言へ、宣言から参照へ型を伝播します。
- `BinaryExpression`の`left`／`right`は必須です。演算子は`+ - * /`で、整数同士のほか左`Array<Int>`・右`Int`または`Array<Int>`の要素ごとの演算を扱います。文字列連結は別Concept `StringConcatenation`で、暗黙変換はありません。剰余は`RemainderExpression`（整数専用）です。
- `ComparisonExpression`は整数同士の`== != < <= > >=`と、文字列同士・真偽値同士の`== !=`を扱い、結果はBoolです。`IfStatement.condition`はBoolです。
- 変数の型注釈は任意、Parameterの型とFunctionDeclarationの戻り値型は必須です（期待型や式本体から推論するラムダは例外）。注釈と初期値、return式と最寄り関数の戻り値型を一致させます（nullableへの`T`→`T?`は許可）。
- `FunctionCall.target`は必須の`FunctionDeclaration`参照、`arguments`は0個以上のExpressionです。同じ包含File直下と、そのFileが`ImportDeclaration`で直接importしたFile直下の関数を宣言順非依存で候補とし、前方・再帰参照を認め、入れ子関数とimportしていないFileを除外します（型の参照も同じ範囲。変数はimportしません）。独自nameを表示・補完に使い、既存リンクの所属も検査します。
- 呼び出し型はtarget.returnType、位置対応する引数型はParameter.typeAnnotationと整合させ（genericは型置換後）、既定値・名前付き引数を考慮して過不足を診断します。target・注釈・引数欠損をガードし、個数差で範囲外アクセスを起こさないでください。
- `IfStatement.elseBody`は任意Blockで、then／elseの変数を互いに漏らしません。論理二項式の必須left／right、否定の必須operandと結果はBoolです。論理演算子は`&&`／`||`と`!`だけです。
- 任意の変数型注釈・elseがない場合はセルを非表示にします。注釈作成の変換アクションとelse作成アクションは未実装です。表示条件と作成UIを混同しないでください。
- 編集途中の欠損ノード・未解決参照を考慮し、型推論に無防備な再帰を追加しないでください。循環参照は不正ですが、検査の異常停止も避けます。

## ランタイムの境界

- `Node` SPIは宣言のobject identityを維持します。`Environment`はidentityキーと親環境で束縛を管理し、実行時の値はsealed `Value`で表します。名前文字列で実参照を代用しないでください。
- 関数はFile直下のみ登録し、引数は呼び出し元で評価、関数環境の親はグローバル環境です。呼び出し元のローカルスコープを動的に捕捉しないでください。private `ReturnSignal`と利用者向け`RuntimeError`を区別します。
- Intは64bit・オーバーフロー検査付き（2027-01-02に32bitから広げた。保存済みモデルの実行も同じ）、除算は0方向へ切り捨て、ゼロ除算はエラーです。Bool演算は短絡評価です。既定予算は100,000ステップ・評価深度128です。設定可能な評価深度は10,000以下で、`.ln`の実行入口だけが評価深度10,000と500,000,000ステップを使います（129以上ではInterpreterが大きいスタックのスレッドで実行します）。保存済みモデルとMPSからの実行は128のままです。AST包含深度は固定128です。
- 全経路returnの静的保証はなく、戻り値なしの関数終了は実行時エラーです。未実行の不正部分を必ず実行時検査するとは保証しません。
- `SavedModel`は保存済みpersistence v9のローカル実参照を読む限定ローダーです。live `SNode`アダプター、MPS Run Configurationは未実装です。テキストの`.ln`は`SourceParser`が限定構文を読みます（`docs/TEXT_SYNTAX.md`。`SourceBinder`が型で決まる名前を解決して実行前に型を検査し、MPSの型規則とは別実装です。`.ln`だけの機能をMPSへ反映する必要はありません。Interpreterは保存済みモデルの実行と共用なので、その挙動を壊さないでください。依頼を受けてMPS側の文法を増やした場合は、`.ln`と`tests/SandboxRoundTripTest.java`も合わせます）。将来のMPS接続は管理されたread action内でidentityを保つ`Node`スナップショットを作る設計を維持してください。
- `while`等のループも実行予算を消費し、`var`は専用slotで扱って既存`val`を可変化しないでください。ユーザー型（record・class・interface）は実装済みです。標準ライブラリの明示的callable抽象（`NativeFunction`／`NativeLibrary`と`NativeFunctionDeclaration`）を実装済みです。ホスト関数はレジストリへの明示登録だけで公開し、reflectionで暗黙公開しないでください。メソッド参照`::receiver.method`はレシーバを一度だけ評価して束縛し、実行時クラスの実装を呼びます（静的な宣言名だけで呼び先を固定しない）。

## 変更時の検証

ドキュメントだけの変更ではビルドは不要です。モデル変更時は、変更範囲に応じて次を確認してください。

1. XML構文、ノードID重複、registry・imports・参照先の整合性、既存ノードの維持。
2. Sandboxの参照が実際の先行宣言ノードにつながること。
3. スコープの正例と自己・前方・別`File`参照、重複名の負例。
4. 各Literal、宣言・参照の型伝播、ネストした整数演算、型の合わない演算の負例。
5. 未入力・未解決・循環参照の扱い。
6. 利用可能な環境でMPSのMake・モデル検査。不正例は通常のSandboxに残さないでください。
7. 関数の前方・再帰参照、別File／入れ子除外、呼び出し個数・型不一致、論理式のBool制約、elseのスコープ隔離。

JDK 17以降の`java`／`javac`とPython 3を用意し、プロジェクトルートで次を実行できます（PowerShell。Python 3のコマンド名は環境に合わせます）。`.ln`の変更は、まず`bin/lunet --allow-files --allow-run tests/run.ln`で確かめます。Javaテストと`examples/`の実行は`python tests/run_tests.py`でまとめて行えます（個別の手順は[MPS版の説明](legacy/mps/README.md)の「検証状況と確認項目」）。

```powershell
python java/run.py legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
```

これは追加例を含むSandboxで実行確認済みの開発用ランチャーで、Javaを一時コンパイルします。Sandboxを変更した場合は再確認してください。ランタイム変更では演算の境界・短絡・関数／return・スコープ・欠損／不正入力・実行上限の正負例も検証します。

独立したビルド設定やMPS CLIビルド手順はありません。静的なXML／保存ASTルール評価、実際のJava実行、MPSでの生成・型検査を明確に区別してください。直近の変更のMPS Make／Check Model・UI操作は未確認です（状況は開発進捗を参照）。未確認のコマンドを正式な手順にせず、生成物の存在・件数を成功の証拠にしないでください。

## 引き渡し

- 変更ファイル、実装内容、実際に行った検証と結果を簡潔に報告します。
- Make・モデル検査が未実行なら明記します。
- UI確認ができない場合は、表示・入力・補完・参照移動・名前変更追従・診断の確認項目を人間向けに列挙します。
- 仕様や構成を変更した場合はREADMEも更新し、実装済みと予定・未検証を混同しないでください。