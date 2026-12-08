# Lunet 言語機能の実装状況

更新日: 2026-11-08（基礎調査: 2026-11-01）。元のMPSモデル、Javaソース、全テスト、Sandbox、モジュール定義、READMEを対象にした調査。生成物の存在を実装・検証成功の証拠にはしていない。

## ラムダ診断の部分再検査対策（2026-11-14）

ユーザー報告: phase2FunctionIncrement／phase2FunctionMapped／phase2FunctionMappedString／phase2SafeFunctionLambdaで「Cannot infer lambda parameter type; add annotations or explicit type arguments」が時々出る。入力完了後・Check Model後にも残るかは未確認。

Parameterの非型システム診断は、そのParameter単体のtypeofを直接検査していた。期待型を供給する包含ラムダ（引数の場合は親の呼出し式）のtypeofを先に問い合わせ、文脈の推論と依存関係を取得してから未確定判定するよう変更。推論規則・エラー条件・Parameterへの診断位置は維持し、Sandboxに注釈を足して回避していない。型推論順序が間欠的診断の原因か、MPS上で解消するかは未検証。

構造回帰には文脈問い合わせが診断より前に存在することと、診断を保持することを追加。元モデルのXML／参照監査も実施。Java Interpreterは変更なし。MPS Make／Check Modelと4例の編集後再検査はユーザー確認待ち。

## MPS報告に対する修正（2026-11-08）

SafeMethodCall未認識と早期return例のAny→Intエラーの報告を受け、元の型規則を確認。then／else末尾用のローカル宣言が同じ名前lastBranchStatementで同一スコープにあり、実際の生成Javaにも重複宣言があることを確認した。元モデルの宣言名をlastThenBranchStatement／lastElseBranchStatementへ変更し、IDと参照は保持。生成物は編集していない。

SafeMethodCallの元Concept ID、Expression継承、Sandbox registry、生成descriptorは一致している。重複宣言によるコンパイル失敗で言語が更新されていない可能性があるが、MPS内のロード状態は未確認。修正後のMake／Check Modelで両診断の解消を確認する必要がある。Sandboxへのcastや型注釈による回避は行っていない。

同一StatementList内のローカル名重複を検出する回帰チェックを追加した。過去のJava Interpreter／XMLチェック成功を、MPS生成Javaのコンパイル成功の根拠とはしない。

## 判定方法と検証の境界

Phase 1は2026-11-01時点でコード実装完了。Phase 2は部分実装（Any／限定Smart Cast／record／classフィールド・メソッド・関数値の安全アクセス／変数??=／SAM文脈推論／関数Genericsと型引数推論／具体型・名義型の上限境界／独立関数型とvariance）。現在の限定仕様と完了根拠は[進捗](DEVELOPMENT_PROGRESS.md)を参照する。今回のMPS Make／Check Model／UI診断は未実施。以前の追加分にはユーザーの確認済み報告があるが、全負例・全操作の検証成功とは扱わない。

「コード実装完了」は元Concept・Editor・型規則・必要なConstraints・Interpreter・テスト・資料が揃うことを示す。構造検査とJava実行はMPS型推論エンジンの検証ではない。Phase 2以降の高度な推論・補完・型拡張は別管理する。

## 構成調査

| 対象 | 元ソースと調査結果 |
| --- | --- |
| Language / Concept | `languages/Lunet/models/Lunet.structure.mps`。Statement / Expression / Typeと宣言・式・型を定義。IValueDeclarationを介して宣言identityを参照する |
| 継承 | PipelineCallはFunctionCallを再利用。class / abstract class / interface / functional interface / recordとメソッドの定義あり。型宣言の実行時検査はObjectSupportに集約 |
| Editor | `Lunet.editor.mps`。既存機能のセル、参照セル、optional child表示条件あり。作成アクションと表示条件は別 |
| Constraints / Scoping | `Lunet.constraints.mps`。lexical scope、先行変数、shadowing、Parameter、関数、型・メンバー候補。メンバーのレシーバー型による絞り込み不足 |
| Behavior | `Lunet.behavior.mps`は空。独自behaviorは未実装 |
| Typesystem | `Lunet.typesystem.mps`。等式・方向付き互換性・推論後診断。Phase 1対象の空規則は解消 |
| Generator / TextGen | Generatorはmapping configurationの雛形。独自TextGenモデルは存在しない。実行に生成Javaを要求しない |
| Java Interpreter | `languages/Lunet.runtime/src/lunet/runtime/`のNode / Value / Environment / Interpreter / ObjectSupport / SavedModel / RuntimeError / Main |
| CLI | `languages/Lunet.runtime/run.py`がJavaを一時コンパイルしMainを起動。ユーザーによる独立したコンパイル操作は不要だがJDKは必要 |
| Sandbox | `languages/Lunet.sandbox/models/Lunet.sandbox.mps`。既存の配列・関数・nullable・OOP・非同期等の例を保持 |
| テスト | `tests/`。RuntimeTest.java、OopRuntimeTest.java。Pythonの保存XML／型規則限定評価テストは削除済み |
| ビルド | `.mpl` / `.msd`あり。runtimeのJavaソースはMPS Makeに未統合。製品MPSバージョン未固定、独立CLIビルド手順なし |
| 作業環境 | Python・javac・javaで検証可能。この作業ディレクトリではgit statusが「not a git repository」を返すため、Gitによる基準差分比較は不可 |

## 機能一覧

| 機能                                                                               | 状態              | 静的検査・編集                                         | 実行と不足事項                                                                |
|----------------------------------------------------------------------------------|-----------------|-------------------------------------------------|------------------------------------------------------------------------|
| Int / String / Bool、val、参照、注釈省略                                                  | 完全実装（基本スカラー）    | 独自name、先行宣言scope、重複名、初期値→宣言→参照                  | identity束縛。32bit整数・オーバーフロー検査                                           |
| var / 代入 / while / do-while                                                      | 完全実装（基本スカラー）    | 可変性・型・Bool条件                                    | valを可変化しない。ステップ予算維持                                                    |
| 関数・前方／再帰呼び出し                                                                     | 完全実装（明示型）       | File直下、引数数・型、戻り値型                               | lexical環境。全経路returnの静的保証なし                                             |
| 名前付き引数・既定引数                                                                      | 部分実装            | 実参照・個数検査あり。既定値・名前付き値からParameter型への互換性検査             | 省略時のみ評価。メソッドの既定／名前付き引数は未対応                                             |
| if / else / 論理 / 比較 / if式 / 三項式                                                  | 完全実装（基本型）       | Bool条件・分岐型等置                                    | 短絡と非選択枝の非評価                                                            |
| when / is                                                                        | 部分実装            | when条件Bool、is結果Bool                             | 条件列と実行時型判定。限定Smart Castを追加、when網羅性なし                                            |
| nullable / 型付きnull / Elvis | Phase 1コード実装完了 | 外側昇格・左右整合・型付きnull・多重nullable診断 | 短絡、基底型照合、型構造検証。Smart Castは別 |
| Smart Cast / Any / 安全呼び出し / ??= | 部分実装 | 不変宣言の条件分岐・否定・短絡、Any互換性、record所属、??=型制約 | record／classフィールド・メソッド・関数値の安全アクセス・変数??=。詳細はPhase 2表 |
| Generics / 型境界 / variance | 部分実装 | 明示／推論型引数付き関数、Array／Nullable／FunctionType置換、identity／scope | generic class／record／method・依存境界・宣言側varianceは未実装 |
| 型推論（ラムダ・ジェネリック・関数型） | 部分実装 | SAMと独立関数型の期待型・式戻り値推論、値引数から型引数推論 | SAM型自体・戻り値だけからのgeneric推論は未実装 |
| 配列リテラル / 添字 / 長さ | Phase 1コード実装完了 | Array<T>構築、添字結果、入力配列、未確定型の注釈要求 | 境界・同種要素・nullable配列照合 |
| 配列四則演算 | Phase 1コード実装完了 | 左Array<Int>・右Int/Array<Int>、直接リテラル長検査 | 動的長さ検査。一般broadcastingは別 |
| for / 半開範囲 / in / break / continue | 部分実装 | IntRange型、for/inの入力・要素型制約、body限定scopeを実装。今回MPS未検証 | 配列／半開整数範囲。stepなし |
| sum / min / max / reverse / distinct / sorted | Phase 1コード実装完了 | 入力配列、Int集約、Int/Stringソート | 空min/maxはエラー |
| スライス・負数添字・多軸添字                                                                   | 未実装             | 対応Conceptなし                                     | 負数添字は現在エラー                                                             |
| Shape / Stride / View / 多次元演算                                                    | 未実装             | 専用モデルなし                                         | 入れ子ArrayValueを保持できることと多次元配列演算は別                                        |
| NumPy broadcasting / Boolean masking                                             | 未実装             | shape／要素型の基盤が必要                                 | スカラー右辺の一次元演算だけを既存機能として保持                                               |
| reshape / transpose / flatten / squeeze / expandDims                             | 未実装             | 対応Conceptなし                                     | ndarray設計後                                                             |
| concatenate / stack / split / repeat / tile                                      | 未実装             | 対応Conceptなし                                     | 通常の配列とndarrayの境界を先に決める                                                 |
| mean / argmin / argmax / variance / std / cumulativeSum / axis                   | 未実装             | 数値型・axis仕様が必要                                   | sum/min/maxの既存処理とは分離                                                   |
| lazy / filter / map / take / collectチェーン                                         | 未実装             | 遅延sequence型なし                                   | 既存collectブロックは即時評価                                                     |
| record・生成・フィールド参照・コピー更新 | Phase 1コード実装完了 | 自己型、個数・型・重複・所属・受け手、限定補完 | immutable field、identity所属。高度補完はPhase 11 |
| class / interface / abstract / SAMラムダ                                            | 部分実装            | 型・Editor・メソッド引数／戻り値規則あり                         | 継承、override、可変フィールド、捕捉、dispatch実装。循環・実装漏れ・SAM等は実行時検査中心                 |
| パイプライン                                                                           | 部分実装            | FunctionCall継承、関数参照／引数規則を再利用                    | `(21)                                                                  |> doubleNumber`。任意メソッド／ラムダ連鎖・エラー伝播は未対応 |
| パターンマッチ                                                                          | 部分実装            | Result専用matchの明示結果型                             | 一般的な値・範囲・型・record分解・guard・網羅性なし                                        |
| 拡張関数・分割代入・スコープ関数                                                                 | 未実装             | receiver・束縛・callable基盤が必要                       | let/run/apply/also/with/takeIf/takeUnlessなし                            |
| 関数参照（`::name`・`::receiver.method`） | 実装済み（Java検証、MPS未確認） | FunctionReference／MethodReference／FunctionType値 | `::Type.method`も対応。既定引数付きは未対応 |
| 可変長引数・合成・infix・文字列テンプレート・型alias・Spread                                      | 未実装             | 対応Conceptなし                                     | 既存の文字列連結は別Concept                                                      |
| Result                                                                           | 部分実装            | Success / Failure / ResultMatch、結果型のみ           | 型引数なし。`?`伝播、map/mapError/flatMap/unwrapOrなし                            |
| defer                                                                            | 部分実装            | Editorあり。配置・脱出制御の静的検査なし                         | LIFO、return／例外／break／continue、ネスト、残りのcleanup実行、suppressed保持。終了時環境で本体評価 |
| with / useリソース管理                                                                 | 未実装             | resource / close契約なし                            | recordのwithコピー更新とは別                                                    |
| 契約                                                                               | 部分実装            | assertのBool検査あり                                 | assertあり。require/check/事後条件/不変条件なし                                     |
| enum（データ付き列挙子を含む） | 実装済み（Java検証、MPS未確認） | EnumDeclaration／EnumMatch、網羅性の診断 | genericなenumも対応。入れ子パターンは未対応 |
| sealed / data class / union | 未実装             | 型体系拡張が必要                                        | recordをdata classとして重複追加しない                                            |
| property / getter / setter / operator overload / annotation / delegation / trait | 未実装             | 明示的なmember設計が必要                                 | 既存フィールド代入・メソッドとは区別                                                     |
| 実行時型情報 / Reflection                                                              | 部分実装            | is / asと宣言identityあり                            | 任意APIのReflection公開なし                                                   |
| async / await / cancel / taskScope                                               | 部分実装            | Task型・明示await型。結果型引数なし                          | 4ワーカー、最大32タスク、スナップショット、回収・失敗伝播。タスク内async禁止                             |
| Timeout / Channel / select / Flow / Actor / parallel                             | 未実装             | タスク型・終了管理の拡張が必要                                 | await・ホストコールバックの強制停止なし。Actorは別段階                                       |
| 標準出力・文字列・数値ユーティリティ                                                               | 部分実装            | 専用Conceptと型規則                                   | print（改行付き）、toString、trim/case/length/isBlank、検索・接頭辞接尾辞削除、abs/sign/%   |
| Math / Random / 日時 / 汎用collection / 型変換                                          | 未実装（上記例外あり）     | callable抽象は整備済み（`NativeFunctionDeclaration`）      | Math系は一部（max/min/clamp/pow/gcd/isqrt）。Random・日時・collectionは未実装                                              |
| JSON / CSV / regex / file / binary / serialization                               | 未実装             | 標準ライブラリ境界が必要                                    | Java APIの暗黙公開はしない                                                      |
| 環境変数 / 実行引数 / path / process / stdin / stderr                                    | 未実装（言語API）      | ホストCLI引数と区別                                     | CLIはモデルパス・File名を受けるのみ                                                  |
| HTTP / URL / Socket / 非同期HTTP                                                    | 未実装             | 許可API・timeout・資源管理が先                            | 外部依存未追加                                                                |
| Java相互運用                                                                         | 未実装             | overload / 型変換 / nullability / API許可リストが必要      | Reflection全面公開は対象外                                                     |
| 保存モデルCLI / トップレベル実行                                                              | 完全実装（ローカルv9モデル） | MPSモデルが入力                                       | mainは既定のFile名。main関数は不要。別モデル参照は拒否                                      |
| live SNode / Run Configuration / ノード位置対応                                         | 未実装             | 対応MPS版・公式APIの確認が先                               | read action中にidentity保持スナップショットを作る方針                                   |
| テキストREPL / .lunetパーサー                                                            | 未実装             | projectional editorと別設計                         | まずMPS式評価を優先する候補                                                        |
| debugger / Hot Reload / package manager                                          | 未実装             | ノード位置・モジュールidentity・中断モデルが必要                    | Fileのimportは実装済み（exportは未実装）                                                  |
| Live Evaluation / 型表示 / quick fix / extract / else作成                             | 未実装（独自支援）       | MPS標準機能と独自実装を区別して調査する                           | rename・参照移動はMPS動作要確認                                                   |
| 配列preview / call graph / 依存可視化                                                   | 未実装             | 型情報・実行snapshotが先                                | 専用UIなし                                                                 |
| 内包表記                                                                             | 部分実装            | collect / yield / for / ifを組み合わせ可能              | 型を明示する即時collect。Python風専用構文・yield配置診断なし                                |
| 単位付き数値 / DSLビルダー                                                                 | 未実装             | Generics・演算／receiver設計後                         | 今回未着手                                                                  |
| タイムトラベル・外部I/O巻戻し                                                                 | 対象外（今回）         | debugger・履歴上限の独立設計が必要                           | 無制限記録や完全なI/O巻戻しは目標にしない                                                 |

## 空の型規則とテストの限界

当初空だった規則の実装状況を以下に示す。名前が存在するだけのテストは、型検査の実装を証明しない。

当初指摘された7規則の空本体は解消しました。`check_ArrayOperation_shapes`は直接リテラル限定、`typeof_RecordType`は自己型のみです。各機能の完成を意味しません。`check_ForStatement_iterable`はPhase 1.2bでInferenceRuleとして実装しました。

`typeof_ArrayLiteral`、`typeof_ArrayAccess_element`、`typeof_ArrayType`、`typeof_BinaryExpression_array`はPhase 1.1で本体を実装。MPS上での型変数解決・診断表示は未検証。

配列・recordの実行成功とこれらの完成を混同しない。空規則を一度に埋めるより、型の構築・型変数・保留中の型への規則適用方法を確認し、関連する入力と結果の制約を一組ずつ追加する。

## 前回までの実装: 既定引数の型照合

`check_Parameter_default_type`を追加した。型注釈とdefaultValueの両方がある場合だけ、`typeof(defaultValue) = typeAnnotation`を生成する。既存のParameter推論規則は変更していない。関数が呼び出されるかどうかに依存せず宣言側で制約を出す。

```text
fn answer(value: Int = 42): Int => value
val result = answer()                 // 42
fn invalid(value: Int = "wrong"): Int => value  // 型不一致
```

新構文は追加していない。既存EditorのdefaultValueセルを使う。MPS上の実際の診断表示は未検証。現在はTからT?への外側昇格に対応する方向付き互換性を使用する。その他の暗黙変換は行わない。`String?`型付きnullは`String`には一致しない。高度な型の推論不足をこの規則だけで解決したとは扱わない。

Interpreterは既に、省略した引数の既定式だけを評価し型を照合するため変更不要。明示引数で上書きされた不正な既定式はCLIでは評価されないが、静的規則では制約対象となる。これは静的検査と実行時検査の意図的な違い。

Sandboxの`main`末尾に`defaultAnswer(value: Int = 42)`を追加した。`answerFromDefault = defaultAnswer()`は42、`answerFromArgument = defaultAnswer(7)`は7となり、省略と明示指定を比較できる。既存の`add(x)`例も保持している。保存モデル形式・Concept ID・既存ノードID・Interpreter APIに変更はない。不正な既定値が静的に制約される点だけが診断上の変更。

## 検証結果

RuntimeTest 412 assertions、OopRuntimeTest 35 assertions、Phase2RuntimeTest 40 assertions、GenericRuntimeTest 58 assertions、TypeBoundRuntimeTest 44 assertions、ArrayTypeRuleTest 48446構造チェック、Sandbox CLI、元モデル8ファイルの整合性検査が成功。今回のMPS型推論・診断表示は未検証。

## Phase 1の現行状態

| 機能 | Phase | 実装状態 | Concept / Editor | Typesystem / Constraints | Interpreter | テスト | ユーザー検証 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 配列リテラル・配列型 | 1.1 | コード実装完了 | 既存 | 共通TでArray<T>構築、未確定Tは注釈要求 | 同種要素・nullable基底型照合 | 構造・正負Java・Sandbox | 最終診断未検証 |
| 添字の結果型 | 1.1 | コード実装完了 | 既存 | Array<結果型>、添字Int | 境界・欠損検査 | Java・構造 | 以前の確認報告あり |
| 配列演算・操作 | 1.2 | コード実装完了 | 既存 | 入力型制約、直接リテラル長診断 | 動的長さ・演算制限 | Java・構造・Sandbox | 以前の確認報告あり |
| for / in | 1.2 / 1.4 | コード実装完了 | IntRange型／Editor追加 | 配列／範囲の要素型、nullable注釈、空配列文脈型 | body限定scope・予算・membership | Java・構造・Sandbox | 今回の実行修正未検証 |
| record型・所属 | 1.3 | コード実装完了 | 既存 | 自己型、個数・型、identity所属、重複・更新・受け手制約、限定補完 | identityで検査 | Java/OOP・構造 | 最終受け手診断未検証 |
| nullable / Elvis / null | 1.4 | コード実装完了 | 既存 | 外側昇格・左右整合、T??拒否 | 短絡・基底型・型構造検査 | Java・構造・Sandbox | 最終変更未検証 |

配列要素型は不変で暗黙の混在型結合はない。Array<Int?>はInt?型の式を要素として作る。多段の別名・varから型が決まらない空配列には注釈を要求する。これらは未実装の暗黙変換を成功扱いにするものではなく、Phase 1の明示された仕様上の制約である。

## Phase 2の項目（2026-11時点の記録。現状は下の残項目と開発進捗を参照）

| 機能 | Phase | 実装状態 | Concept / Editor | Typesystem / Constraints | Interpreter | テスト | ユーザー検証 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Smart Cast | 2.7 | 部分実装 | 既存is／if／論理式 | immutable val／Parameter、then／else・否定・AND真／OR偽・短絡右辺・先行ifの直接return、宣言identity | 推論にも同じ分岐事実を使用 | 正負Java・構造・Sandbox | 今回未検証 |
| Any / Any? | 2 | 基本仕様実装済み | AnyType／Editor | 非null／nullableと方向付き制約 | 注釈・is/as | Java・構造・Sandbox | 今回未検証 |
| 安全呼び出し | 2.13 | 部分実装 | SafeFieldAccess／SafeFunctionValueCall／SafeMethodCall／Editor | record／classの所属・祖先フィールドscope、関数署名・引数、nullable結果、ラムダ期待型 | 受け手一度評価、null時引数非評価 | SafeFunction18／SafeClassField13／SafeMethod15・構造・Sandbox | 今回未検証 |
| ??= | 2 | 変数・classフィールド対象実装済み（添字は未実装） | NullCoalescingAssignment／NullCoalescingFieldAssignment／Editor | mutable nullable変数、非null RHS | 短絡・一度評価 | 正負・副作用 | 以前の確認報告あり |
| Generics | 2.7〜2.9 | 部分実装 | 既存宣言と呼出し、型引数省略表示 | Array／Nullable／FunctionType置換、ローカルT、ラムダ越しのscope | 独立型環境、再帰・転送、元AST保持 | Generic58＋Local17・構造・Sandbox | 今回未検証 |
| 型境界 | 2.6〜2.9 | 部分実装 | 既存upperBoundセル | 閉じた単一境界、nullable内部・配列添字・関数型呼出し | 宣言境界と部分型関係 | Bound44・Local・Function | 今回未検証 |
| 型引数推論 | 2.7〜2.9 | 値引数による推論を実装 | 通常／GenericFunctionCall | 呼出しごとのfresh変数、未確定型診断 | 宣言型から推論、値を再評価しない、ラムダを遅延制約 | Inferred36・Function・Sandbox | 未検証 |
| variance | 2.9 | 部分実装 | FunctionType／Editor | 関数入力反変・結果共変、配列不変 | 同じ部分型関係 | 正負Java・構造 | 未検証 |
| 関数型推論 | 2.9 | 基本実装 | FunctionType／FunctionValueCall／Editor | 署名構築・引数と結果・generic置換 | 関数値、lexical capture、呼出し | Function38・構造・Sandbox | 未検証 |
| ラムダ型推論 | 2.9 | 部分実装 | SAM＋FunctionLambdaExpression／Editor | 期待型・注釈・式結果から推論、generic呼出し文脈 | 宣言identity、期待型環境、snapshot | Function38・SAM既存テスト | 未検証 |

全回帰は774 assertions、構造検査90519チェック、Sandbox CLI成功。構造検査はMPS型推論の実行ではない。

## 残項目と依存関係

- 添字への`??=`: 配列が不変のため、仕様の決定が先。
- 推論型に基づくメソッド・フィールドの補完候補の絞り込み（MPSの編集支援）。
- 引数どうしの型が違うときの共通上位型の探索、generic呼出しへ渡す戻り値注釈なしのBlockラムダ。
- 期待型からの型引数推論は、型注釈のある変数、return、式本体が対象。代入、別の呼出しの引数は対象外。
- 7段以上の継承を持つclassの構築引数は、実行時にだけ検査する。
- Smart Castの対象外: `this`起点の経路と`var`フィールド、ループの継続条件を越える解析、`do-while`と`for`の条件。

再開手順は[開発進捗](DEVELOPMENT_PROGRESS.md)、現行の構文と制約は[言語仕様](LANGUAGE_SPEC.md)を参照。MPS未検証を理由に残実装の承認待ちにはしない。

MPS報告: generic関数へ渡す型注釈省略ラムダで未確定引数型診断が発生した。呼出し側の置換済み入力型をラムダParameterへ直接制約する修正を追加。修正後のMPS確認は未実施で、Java実行成功を解消確認とは扱わない。
