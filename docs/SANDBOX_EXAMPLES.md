# Sandboxサンプル索引

全サンプルは`Lunet.sandbox`の`main`に統合しています。機能別Fileはありません。既存の宣言・ノードIDを保持し、分割時に追加した固有の例だけをmainへ移しました。

## Phase 2.13: 安全メソッド・早期return・配列型境界

| 宣言 | Java Interpreterの結果 |
| --- | --- |
| phase2SafeMethodPresent | woof |
| phase2SafeMethodMissing | null |
| phase2EarlyReturnResult | 31 |
| phase2EarlyReturnFallback | 0 |
| phase2BoundedFirstResult | 17 |

`receiver?.method(args)`でメソッドを安全に呼び出す例、Anyの引数を`if !(value is Int) { return 0 }`の後でIntへ絞る例、`T : Array<Int>`をforで反復する例を追加。保存SandboxのJava実行は成功。MPS Make／Check Model・Editor表示と型推論は未検証。

## Phase 2.10b: classの安全フィールドアクセス

既存のDog／親Animalのnameフィールドを再利用する。`phase2SafeClassPresent`は`sampleDog?.name`でPochi、`phase2SafeClassMissing`はnullのDog受け手からnullを返す。既存ノード・mainを保持し、保存CLIとJavaテストで確認した。

MPSではMake／Check Model、`?.name`の表示・入力、祖先のnameフィールドの補完、参照移動・rename追従、結果のString?型を確認する。一時モデルで別classの同名field参照を拒否すること、superType欠損・循環で検査が止まらないことも確認する。今回のMPS実機検証は未実施。

## Phase 2.10a: nullable関数値の安全呼出し

統合main末尾に次の例を追加しました。Javaテストと保存モデルCLIで確認済み、MPS実機は未検証です。

| 変数 | 呼出し内容 | 期待値 |
| --- | --- | --- |
| phase2SafeFunctionPresent | 既存incrementを?(42) | 43 |
| phase2SafeFunctionMissing | nullの関数値を?(1 / 0) | null（引数を評価しない） |
| phase2SafeFunctionLambda | 高階関数へ引数型省略のラムダを渡す | 12 |

Make／Check Model後に、?の表示・入力、結果型がInt?であること、ラムダ引数の型推論、変数参照の補完・移動・rename追従を確認してください。一時モデルの負例は、非関数への安全呼出し、引数個数・型違い、nullable関数への通常呼出しです。

## Phase 2.7〜2.9: 推論・Smart Cast・関数値

統合mainの末尾に追加。既存ノードと参照を保持しています。CLI結果:

| 変数 | 期待値 |
| --- | --- |
| phase2InferredInt | 23 |
| phase2InferredString | inferred |
| phase2InferredArray | [2, 3] |
| phase2SmartElseResult | 9 |
| phase2SmartAndResult | 10 |
| phase2LocalEchoResult | local type |
| phase2FunctionResult | 42 |
| phase2ClosureResult | 40 |
| phase2FunctionMapped | 25 |
| phase2FunctionMappedString | function inference |
| phase2VarianceResult | 7 |

phase2MapValue<T,U>は(T)->Uを受け取り、FunctionValueCallで呼びます。型引数なしの通常FunctionCallに、引数型を省略したFunctionLambdaExpressionを渡す例です。phase2FunctionIncrementは変数のFunctionTypeから引数型を補い、phase2FunctionClosureは定義位置の変数を捕捉します。phase2FunctionVarianceは(Any)->Intを(Int)->Anyとして使う例です。

MPS確認は未実施です。Make／Check Model、型セルの入力・削除、型引数省略表示、ラムダの引数型と式結果型、参照補完・移動・rename追従を確認してください。一時モデルの負例は、型引数推論の矛盾、戻り値だけの未確定T、逆向きの関数型代入、引数個数・型違いです。

## Phase 2.6b: 具体型境界

既存main末尾へ3関数と3結果を追加した。保存モデルのJava実行結果は42、[2, 3]、null。MPS型推論の実機検証は未実施。

```text
fn phase2BoundedIncrement<T: Int>(value: T): Int => value + 1
fn phase2BoundedArray<T: Array<Int>>(value: T): T => value
fn phase2BoundedOptional<T: Int?>(value: T): T => value
val phase2BoundIncrementResult = phase2BoundedIncrement<Int>(41)
val phase2BoundArrayResult = phase2BoundedArray<Array<Int>>([2, 3])
val phase2BoundOptionalResult = phase2BoundedOptional<Int?>(null as Int?)
```

MPS確認: 新しい部分型規則のMake／Check Model、既存の配列・nullable例と今回の3結果。負例は一時モデルでInt境界へのString／Int?、Array<Any>境界へのArray<Int>、依存境界T: U、欠損型を確認する。通常Sandboxには残さない。

## Phase 2.6a: nullable境界

既存main末尾に3関数と4結果を追加。Java保存モデル実行で確認済み、今回のMPS生成・型推論・UI操作は未検証。

```text
fn phase2AsAny<T: Any>(value: T): Any => value
fn phase2BoundForward<T: Any>(value: T): Any => phase2AsAny<T>(value)
fn phase2NullableBound<T: Any?>(value: T): T => value
val phase2BoundInt = phase2AsAny<Int>(11)
val phase2BoundString = phase2AsAny<String>("bounded")
val phase2BoundForwarded = phase2BoundForward<String>("forward")
val phase2BoundNullable = phase2NullableBound<Int?>(null as Int?)
```

結果は順に11、bounded、forward、null。Any境界の本体でTの値をAnyへ返すこと、境界付き転送、nullableを許す明示Any?境界を比較できる。

MPS確認: 境界の入力・削除・補完、省略時のコロン非表示と再入力、既存の無境界Tの表示。負例は一時モデルでphase2AsAny<Int?>(1)、無境界UからAny境界への転送、依存境界T: Uを診断すること。負例を通常Sandboxへ保存しない。

## Phase 2.5b: 複合型置換

既存main末尾に追加。Java保存モデル実行で確認済み、今回のMPS生成・型推論・UI操作は未検証。

```text
fn phase2ArrayEcho<T>(value: Array<T>): Array<T> => value
fn phase2ArrayForward<T>(value: Array<T>): Array<T> => phase2Identity<Array<T>>(value)
fn phase2MaybeEcho<T>(value: T?): T? => value
val phase2NestedArray = phase2ArrayEcho<Int>([4 5])
val phase2NestedForward = phase2ArrayForward<Int>([6])
val phase2NestedNullable = phase2MaybeEcho<Int>(null as Int?)
val phase2NestedNormalized = phase2MaybeEcho<Int?>(null as Int?)
```

結果は順に[4, 5]、[6]、null、null。最後の呼出し型はInt?で、Int??ではない。型の内側のTの補完・入力、宣言への参照移動とrename、上記正例の型推論をMPSで確認する。一時モデルの負例では要素型不一致、別関数のT、欠損型、直接書いたT??を検査し、通常Sandboxには保存しない。

## Phase 2.5a: 明示型引数付き関数（2026-11-03）

既存mainの末尾に追加した。Java保存モデル実行で確認済み、今回のMPS生成・型推論・UI操作は未検証。

```text
fn phase2Identity<T>(value: T): T => value
fn phase2Forward<U>(value: U): U => phase2Identity<U>(value)
val phase2GenericInt = phase2Identity<Int>(42)
val phase2GenericString = phase2Identity<String>("Lunet")
val phase2GenericForward = phase2Forward<String>("forward")
val phase2GenericArray = phase2Identity<Array<Int>>([2 3])
```

結果は順に42、Lunet、forward、[2, 3]。同じidentity宣言を異なる型で呼んでも型引数を共有しない。Array<Int>は閉じた実型引数であり、宣言中のArray<T>置換は上記2.5bの例を参照。型パラメータの宣言・各参照は保存モデル上の実IDで接続している。

MPS確認: 型パラメータ／型引数の追加・削除、空リストからの作成、補完・参照移動・rename追従、IntとStringの別呼出しが互いに型エラーを起こさないこと。負例は一時モデルで型不一致、個数不一致、別関数のT、重複名、型引数なし呼出し、依存境界など未対応機能の状態を確認する。

## Phase 2追加例（2026-11-01）

既存mainの末尾へ追加。コードと保存モデルCLIは検証済み、MPS Make／Check Model／編集操作は未検証。

| 保存モデルの名前 | 内容 | CLI結果 |
| --- | --- | --- |
| phase2AnyNumber / phase2AnyString | Any注釈のInt／String | 5 / text |
| phase2AnyValues | Any型の式を並べた配列 | [5, text] |
| phase2Smart / phase2SmartResult | Any引数をis Intのthen内で加算 | 6 |
| phase2SafePresent / phase2SafeMissing | Pointのxへ?.、nullの場合も照合 | 10 / null |
| phase2Coalesced | Int?のvarに??=8、続く??=(1/0)は非評価 | 8 |
| phase2InferredLambda / phase2InferredLambdaResult | IntPredicateを明示し、実装引数／戻り値注釈を省略 | true |

以下は意味を示す表記例。Projectional Editorの省略セル表示・入力操作は未検証。

```text
val phase2AnyNumber: Any = 5
fn phase2Smart(value: Any): Int {
    if value is Int { return value + 1 }
    return 0
}
val phase2SafePresent = point?.x
var phase2Coalesced: Int? = null as Int?
phase2Coalesced ??= 8
phase2Coalesced ??= (1 / 0)
// 既存IntPredicateの契約は test(value: Int): Bool。
// phase2InferredLambdaの実装は (inferredValue) => inferredValue > 0。
```

明示型引数付き関数Genericsは上記2.5aで追加。型引数推論・variance・独立FunctionTypeのサンプルは未実装のため追加していない。負例は通常Sandboxに残さず、一時モデルで確認する。

## 実行方法

```sh
python languages/Lunet.runtime/run.py languages/Lunet.sandbox/models/Lunet.sandbox.mps
```

## 注目する例

Phase 1最終例: `phase1NullableValues = [3, null]`、`phase1HasNullableValue = true`、`phase1HasNull = true`、`phase1NullableRows = [[1, 2], null]`、`phase1NullablePoints = [Point(10, 20), null]`。各要素は同じnullable型の式であり、異種型の暗黙結合ではない。MPSでこれらに診断がないことを確認する。単独で型の決まらない空配列、T??、非recordのfieldアクセスは一時モデルの負例とする。

Phase 1.4dの追加例: `phase14dEmpty = []`、`phase14dArgumentSource = []`、`phase14dEmptyLoopResult = -1`、`phase14dEmptyArgument = []`、`phase14dFunctionLoopResult = -2`。MPSでは注釈なしvalの空配列をnullableなfor変数で受ける推論、変数経由のArray<Int>?引数、戻り値型付き関数の空配列を反復する推論を確認する。通常Sandboxに負例は残さない。

Phase 1.3eの追加例: `phase13eTyped = Point(10, 20)`、`phase13eParameterValue = 10`、`phase13eReturnedField = 10`、`phase13eReturnedCopy = Point(55, 20)`。MPSでは型付き変数・Parameter・関数戻り値を受け手とするアクセス／コピー更新でPointのフィールドだけが補完されるか確認する。未解決の受け手では従来候補を維持。参照移動・フィールド名変更追従と不正リンク診断も別途確認する。

Phase 1.4cの追加例: `phase14cArrayItem = 4`、`phase14cRangeItem = 2`、`phase14cEmptyValue = []`、`phase14cEmptyArgument = []`、`phase14cEmptyReturn = []`、`phase14cEmptyLoop = -1`。MPSでnullableなfor変数の型保持、直接空配列の型推論、Array<Int>?への空配列の受渡しを確認する。異なる基底型のfor注釈は負例。実行成功だけで静的推論成功とはしない。

Phase 1.4bの追加例: `phase14bVal = 4`、`phase14bMutable = 2`、`phase14bPositional = 5`、`phase14bDefault = 6`、`phase14bNamed = 7`、`phase14bExpressionResult = 9`、`phase14bElvis = 2`。nullable注釈・再代入・各引数・return／式本体を組み合わせる。MPSではこれらの型診断がないことと、StringをInt?へ渡す負例、Int?をIntへ渡す負例を確認する。未実施のUI作成・補完操作とは分離する。

Phase 1.4の追加例: `phase14Fallback = 42`、`phase14Present = 9`、`phase14ArrayFallback = [2, 3]`、`phase14NestedFallback = guest`。MPS確認対象はElvis左右の基底型不一致、nullable右辺、別File／入れ子record宣言への型参照の診断。構文は既存Conceptを使用する。

Phase 1.3の追加例: `phase13Copy = Point(77, 20)`、`phase13CopyField = 77`、`phase13OriginalField = 10`、`phase13EmptyCopy = Point(10, 20)`。MPS確認対象は別recordの同名フィールド参照・コピー更新、重複更新、非recordのコピー更新の診断。負例は一時編集で確認し、通常Sandboxには保存しない。

Phase 1.2cの追加例: `phase12cEqualLengths`は`[4, 6]`、`phase12cEmptyLengths`は`[]`、`phase12cScalar`は`[11, 12]`。MPSで長さ不一致の診断を確認する場合は一時的に片方の配列要素を増減し、確認後に元へ戻す。負例は通常Sandboxに保存しない。

`phase1Scaled`の保存ASTは`([1 2] + [3 4]) * 2`で、結果は`[8 12]`です。四則演算Editorの括弧表示を修正し、この入れ子が読み取れるようにしました。空配列の編集用セルや空文字列の`<no value>`はEditorのプレースホルダーで、実行時の要素・文字列内容ではありません。

| 機能 | main内の例・結果 |
| --- | --- |
| 既定引数 | answerFromDefault=42 / answerFromArgument=7 |
| 前方参照・再帰 | factorialOfFive=120 |
| 比較・論理 | compareEqual等6種類の比較、logicalOr=true |
| Result型注釈 | typedSuccess=Success(9) |
| キャンセル | cancelExampleTaskへのcancel。完了との競合があるため停止結果は固定しない |
| returnとdeferのLIFO | returnedBeforeCleanup=7 / cleanupLifoResult=21 |

## 全構文の対応表

型・補助ノードは包含する宣言や式の一部です。抽象Conceptとmarker interfaceは単独で作成しません。

| Concept | main内の包含宣言／文 |
| --- | --- |
| AbstractClassDeclaration | Animal |
| AbstractMethodDeclaration | Named |
| ArrayAccess | second |
| ArrayDistinct | cleanNumbers |
| ArrayLength | numberCount |
| ArrayLiteral | numbers |
| ArrayReduction | numberSum |
| ArrayReverse | reversedNumbers |
| ArraySorted | cleanNumbers |
| ArrayType | typedNumbers |
| AssertStatement | AssertStatement |
| AssignmentStatement | WhileStatement |
| AsyncExpression | backgroundTask |
| AwaitExpression | backgroundResult |
| BinaryExpression | expression |
| Block | add |
| BoolLiteral | enabled |
| BoolType | IntPredicate |
| BreakStatement | ForStatement |
| CancelStatement | CancelStatement |
| CheckedCastExpression | namedUser |
| ClassConstruction | sampleDog |
| ClassDeclaration | Dog |
| ClassType | Animal |
| CollectExpression | collectedSquares |
| ComparisonExpression | sameName |
| ConditionalExpression | pointKind |
| ContinueStatement | ForStatement |
| DeferStatement | Block |
| DoWhileStatement | DoWhileStatement |
| ElvisExpression | displayedName |
| FailureExpression | failedValue |
| FieldAssignment | Counter |
| File | main |
| ForStatement | ForStatement |
| FunctionCall | result |
| FunctionDeclaration | add |
| FunctionalInterfaceDeclaration | IntPredicate |
| IfExpression | ifLabel |
| IfStatement | IfStatement |
| InExpression | hasTwo |
| IntAbsolute | sampleAbs |
| IntLiteral | x |
| IntSign | sampleSign |
| IntType | add |
| InterfaceDeclaration | Named |
| InterfaceType | User |
| LambdaBody | aboveLimit |
| LambdaExpression | aboveLimit |
| LogicalBinaryExpression | ready |
| LogicalNotExpression | ready |
| MethodCall | userDisplayName |
| MethodDeclaration | User |
| MutableField | Counter |
| MutableVariableDeclaration | counter |
| NamedArgument | namedResult |
| NullLiteral | maybeName |
| NullableType | maybeName |
| Parameter | add |
| PipelineCall | pipedNumber |
| PrintStatement | PrintStatement |
| RangeExpression | ForStatement |
| RecordConstruction | point |
| RecordDeclaration | Point |
| RecordField | Point |
| RecordFieldAccess | pointX |
| RecordFieldUpdate | movedPoint |
| RecordType | point |
| RecordUpdateExpression | movedPoint |
| RemainderExpression | sampleRemainderExpression |
| ResultMatchExpression | successMessage |
| ResultType | typedSuccess |
| ReturnStatement | add |
| StringConcatenation | greeting |
| StringContains | sampleStringContains |
| StringEndsWith | sampleStringEndsWith |
| StringIsBlank | sampleIsblank |
| StringLength | sampleLength |
| StringLiteral | name |
| StringLowercase | sampleLowercase |
| StringRemovePrefix | sampleStringRemovePrefix |
| StringRemoveSuffix | sampleStringRemoveSuffix |
| StringStartsWith | sampleStringStartsWith |
| StringTrim | sampleTrim |
| StringType | welcome |
| StringUppercase | sampleUppercase |
| SuccessExpression | successfulValue |
| TaskScopeExpression | scopedSquares |
| TaskType | squareAsync |
| ThisExpression | User |
| ToStringExpression | sampleTostring |
| TypeTestExpression | pointIsPoint |
| VariableDeclaration | x |
| VariableReference | y |
| WhenBranch | WhenStatement |
| WhenStatement | WhenStatement |
| WhileStatement | WhileStatement |
| YieldStatement | collectedSquares |

## 検証と制限

統合mainのCLI実行とJavaテスト（254＋34 assertions）は成功しました。XML・ノードID・registry role・参照・現行の全具象Conceptの登場も一時チェックで確認しました。Pythonテストファイルは削除済みです。

構文の登場は全境界値・全分岐の保証ではありません。未実装のGenerics・Smart Cast・スライス等は含めません。静的検査の不足はLANGUAGE_FEATURE_STATUS.mdを参照してください。

MPS Make・Check Model・UI操作は未実施です。mainの表示・入力・補完・参照移動・名前変更追従・診断をMPSで確認してください。

## 配列要素型の一致検査の例

main末尾に以下を追加しています。表示相当の構文です。

```text
val arrayWithEmptyRows = [[] [1] [2]]
val arrayWithUnevenRows = [[1] [2 3]]
val nestedArrayWithEmptyRows = [[[]] [[1]] [[2]]]
```

空行を含む同種配列、行の長さが異なる同種配列、さらに入れ子にした空行の例です。CLI出力はそれぞれ `[[], [1], [2]]`、`[[1], [2, 3]]`、`[[[]], [[1]], [[2]]]` です。不正な混合型の例はJavaテストで検証し、通常Sandboxには含めません。追加後のRuntimeTestは271 assertions成功、Sandbox CLIも成功。MPS Make／Check Model／UI確認は未実施で、入れ子配列の静的型推論の完成を意味しません。

## Phase 1.1の型推論・演算サンプル

`Lunet.sandbox`モデルの既存`main`末尾に追加。`phase1`で始まる宣言を確認してください。通常の`.lunet`ファイルではなく、保存済みMPSモデルです。

```text
val phase1Names = ["a" "b"]
val phase1FirstName: String = phase1Names[0]
val phase1EmptyNames: Array<String> = []
val phase1NestedElement: Int = arrayWithUnevenRows[1][0]
val phase1Scaled: Array<Int> = ([1 2] + [3 4]) * 2
val phase1EmptyScaled: Array<Int> = [] + 1
fn phase1ArraySource(): Array<Int> => [3 4]
val phase1FromFunction: Int = phase1ArraySource()[1]
val phase1FirstFlag = [true false][0]
```

括弧は保存ASTの演算のまとまりを説明する表示相当です。上から順に変数の期待値は`[a, b]`、`a`、`[]`、`2`、`[8, 12]`、`[]`、`4`、`true`。既存`arrayWithUnevenRows`への参照は実ノードIDで接続し、先行宣言を再利用しています。

追加時のRuntimeTestは292 assertions、OopRuntimeTestは34 assertions成功。修正後、ユーザーから現時点でエラーなしとの報告がありました。個別の負例や全UI操作が確認されたとは扱いません。

## Phase 1.2a: 配列操作の入力型サンプル

統合mainへ以下の正常例を追加しました。追加後、ユーザーから現時点でエラーなしの報告がありました。

```text
val phase12Words = ["pear" "apple" "pear"]
val phase12SortedWords = phase12Words.distinct().sorted()
val phase12ReverseWords = phase12SortedWords.reversed()
val phase12WordCount = phase12ReverseWords.length
val phase12FunctionSum = phase1ArraySource().sum()
val phase12Minimum = [-3 2 1].min()
val phase12Maximum = [-3 2 1].max()
val phase12EmptySum = [].sum()
val phase12DistinctFlags = [true false true].distinct()
```

期待値は順に`[pear, apple, pear]`、`[apple, pear]`、`[pear, apple]`、`2`、`7`、`-3`、`2`、`0`、`[true, false]`。既存関数phase1ArraySourceと先行宣言への実参照を使います。

RuntimeTestは327 assertions、OopRuntimeTestは34 assertions成功。構造契約検査も成功。MPSでは表示・入力・補完・参照移動・名前変更追従と、Stringの連鎖操作／空配列sumの推論を確認してください。

負例は一時モデルで確認し、通常mainへ保存しないでください。非配列のlength/reversed/distinct/sorted、String/Bool配列のsum/min/max、Bool・入れ子・nullable要素のsortedは静的診断対象です。受け手未入力で検査が異常停止しないこと、文脈のない空sortedが勝手にIntにならないことも確認対象です。空配列min/maxとsumのオーバーフローは実行時診断です。

## Phase 1.2b: 範囲型・for / in

統合main末尾のphase12b宣言を開いてください。今回分のMPS検証は未実施です。

```text
val phase12bRange: IntRange = 1..<4
fn phase12bBounds(): IntRange => phase12bRange
fn phase12bRangeFirst(span: IntRange): Int {
    for val item = 0 in span { return item }
    return -1
}
fn phase12bFirstWord(): String {
    for val item = 0 in phase12Words { return item }
    return ""
}
fn phase12bFirstRow(): Array<Int> {
    for val item = 0 in arrayWithUnevenRows { return item }
    return []
}
val phase12bFirstRange = phase12bRangeFirst(phase12bBounds())
val phase12bRangeContains = 2 in phase12bRange
val phase12bRangeExcludesEnd = 4 in phase12bBounds()
val phase12bWord = phase12bFirstWord()
val phase12bRow = phase12bFirstRow()
val phase12bHasWord = "apple" in phase12Words
val phase12bEmptyRange = phase12bRangeFirst(3..<3)
val phase12bIsRange = phase12bRange is IntRange
```

現在のEditorのループ変数には通常のVariableDeclarationセルを使うため、valと初期値も含みます。forの`item = 0`の0は評価せず、itemの型は順にInt / String / Array<Int>となります。既存のvalue必須roleは変更していません。

9変数のCLI期待値は順に`1..<4`、`1`、`true`、`false`、`pear`、`[1]`、`true`、`-1`、`true`。保存モデルのJava実行とCLIで確認済みです。既存のphase12Words、arrayWithUnevenRowsを実参照で再利用しています。

MPS確認: IntRangeの表示・入力・補完、参照移動・rename追従、String/Array<Int>ループ変数の推論、範囲を返す関数のfor/in。負例は一時モデルで非配列・非範囲のiterable、文字列in範囲、型違いin配列、変数注釈不一致、iterableからの自己参照・ループ外参照を確認してください。欠損や循環参照で検査が異常停止しないことも確認対象です。

## Phase 2.14

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase2FieldNullAssigned | `phase2Profile.nickname ??= "guest"`の後の`??= "ignored"`は代入しない | guest |
| phase2BoundedSpeak | `T: Animal`の受け手への`animal?.speak()` | woof |

## Phase 2.15

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase2WhenSmart | whenの枝でAnyをIntへ絞る | 22 |
| phase2NestedExitSmart | 入れ子のif／elseが全経路returnする後の絞り込み | 32 |
| phase2VarSmart | 再代入しないvar phase2StableVarの絞り込み | 42 |

## Phase 2.16

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase2BoundedFieldResult | `T: Animal`の受け手のfield参照 | Pochi |
| phase2BoundedSafeFieldResult | `T: Animal?`の受け手の安全field参照 | Pochi |
| phase2BoundedMethodResult | `T: Animal`の受け手のメソッド呼出し | woof |

## Phase 2.17

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase2NamedGenericResult | generic関数へ順序を入れ替えた名前付き引数 | 7 |

## Sandbox追加例（2.15・2.17の表示確認用）

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase2WhenElseNarrowResult | whenのelseで絞り込み | 11 |
| phase2WhenLaterNarrowResult | whenの後続の枝で絞り込み | 21 |
| phase2NestedWhenExitResult | 入れ子whenが全経路returnする後の絞り込み | 31 |
| phase2MixedGenericResult | 位置引数と名前付き引数の併用 | 8 |

## generic型 段階1

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase3IntBoxValue | `Box<Int>(41).value + 1` | 42 |
| phase3StringBoxValue | `Box<String>("Lunet").value` | Lunet |
| phase3UpdatedBoxValue | `Box<Int>`を`with { value = 7 }`で更新して+1 | 8 |
| phase3SafeBoxValue | `Box<Int>?`の`?.value` | 41 |
| phase3NumberBoxValue | `NumberBox<N: Int>(5).amount + 1` | 6 |
| phase3Unboxed | `phase3Unbox<Int>(phase3IntBox)`（`Box<T>`を引数に取るgeneric関数） | 41 |
| phase3InferredUnbox | `phase3Unbox(phase3IntBox)`の型引数推論 | 41 |
| phase3InferredUnboxText | `phase3Unbox(phase3StringBox)` | Lunet |
| phase3InferredPlus | 明示と推論の結果の加算 | 82 |
| phase3CellResult | `Cell<Int>`のcurrentを5にして`get() + 1` | 6 |
| phase3CellText | `Cell<String>("Lunet").get()` | Lunet |
| phase3CellField | 同じCellのfield参照 | Lunet |
| phase3SafeCellField | `Cell<Int>?`の`?.current` | 5 |
| phase3SafeCellGet | `Cell<Int>?`の`?.get()` | 5 |
| phase3SlotItem | `Slot<Int>`の`item ??= 9` | 9 |

## 文字列テンプレート

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase4Greeting | `$"Hello, ${phase4Name}! 1 + 2 = ${1 + 2}"` | Hello, Lunet! 1 + 2 = 3 |

## 配列の高階操作

| 宣言 | 内容 | 結果 |
| --- | --- | --- |
| phase4Mapped | 各要素を10倍 | [10, 20, 30, 40] |
| phase4Filtered | 2より大きい要素 | [3, 4] |
| phase4Chained | filterしてから2乗 | [9, 16] |
| phase4Labels | mapで文字列テンプレートへ変換 | [No.1, No.2, No.3, No.4] |
| phase4Any | 3より大きい要素があるか | true |
| phase4All | すべて1より大きいか | false |
| phase4Found | 2より大きい最初の要素 | 3 |
| phase4Sum | foldで合計 | 10 |
| phase7Mapper | generic fun interface `Mapper<Int, Int>`のラムダ | <Mapper lambda> |
| phase7Mapped | 上のラムダを`map(4)`で呼ぶ | 4 |
| phase8Cargo | generic record `Cargo<X>`（interface `Source<X>`を実装） | Cargo(6) |
| phase8CargoRead | `Cargo<Int>`の`read()` | 6 |
| phase9Sealed | `Marked`と`Source<Int>`を実装するclass | <Seal instance> |
| phase9BothResult | 複数境界`T: Marked & Source<Int>`のgeneric関数 | <Seal instance> |
| phase9FirstResult | 依存境界`B: Array<A>`のgeneric関数 | 5 |
| phase10Max | `native fn`で束縛した`math.max` | 9 |
| phase10Pad | `native fn`で束縛した`string.padStart` | 007 |
| phase10Sum | `native fn`で束縛した`array.sum`（`Array<Int>`） | 6 |
| phase10Leap | `native fn`で束縛した`time.isLeapYear` | true |
| phase11Roots | `[4, 9, 16].map(::nativeIsqrt)`（native関数の参照） | [2, 3, 4] |
| phase11Ref | `::nativeMax`（関数値） | <function> |
| phase11Applied | 関数値`phase11Ref(3, 9)`の呼出し | 9 |
| phase13Prefix | 先行`when`の`!(value is Int) -> return`の後で`value + 1` | 6 |
| phase13While | `while (value is Int)`の本体で`value + 1` | 7 |
| phase13Flow | 代入済みの`var current: Any`を`is Int`で絞って`current + 1` | 42 |
| phase14NullPresent | `value != null`で`Int?`を絞って`value + 1`（引数41） | 42 |
| phase15Bound | `::objectCounter.increment`（束縛メソッドの関数値） | <function> |
| phase15First | `phase15Bound()`の1回目（既存の`sampleCounter`が1回増やした後） | 2 |
| phase15Second | `phase15Bound()`の2回目（同じオブジェクトの状態を共有） | 3 |
| phase15Generic | `::phase3Pair.pick<Int>`（genericメソッドの参照） | <function> |
| phase15GenericCall | `phase15Generic(8)` | 8 |
| phase15SafeRef | `::phase3MaybePair?.pick<Int>`（nullableなレシーバの安全な参照） | <function> |
| phase15SafeCall | `phase15SafeRef?.(9)` | 9 |
| phase15Unbound | `::Counter.increment`（レシーバを引数に取る関数値） | <function> |
| phase15UnboundCall | `phase15Unbound(objectCounter)` | 4 |
| phase15Inferred | `val f: (Int) -> Int = ::phase3Pair.pick`（型引数を推論） | <function> |
| phase15InferredCall | `phase15Inferred(11)` | 11 |
| phase16Triple | `import mathLib`した`libTriple(14)` | 42 |
| phase16Point | importしたrecordの`LibPoint(7)` | LibPoint(7) |
| phase16X | `phase16Point.x` | 7 |
| phase17Kept | `pair?.kept == 7`で`Pair<Int>?`を絞って`pair.kept` | 7 |
| phase17BothAbsent | `(null as Int?) == (null as Int?)`相当 | true |
| phase17AbsentDiffers | nullの`Int?`と`1`の`!=` | true |
| phase18Narrowed | `box.value != null`で`Int?`フィールドを絞って`box.value + 1` | 42 |
| phase18RecordsEqual | 同じ値のrecordの`==` | true |
| phase18SameObject | 同じインスタンスの`==` | true |
| phase19Named | `phase19Pick<Int>(extra: 3, first: 40)` | 40 |
| phase19Default | `phase19Pick<Int>(41)`（既定引数を省略） | 41 |
| phase19Inferred | `phase19Pick(42)`（型引数を推論） | 42 |
| phase19EmptyInts | `val values: Array<Int> = phase19Empty()`（期待型から推論） | [] |
| phase20Code | 3つの列挙子を網羅する`match`で`Green` | 2 |
| phase20Label | `else`を持つ`match`で`Blue` | cool |
| phase20Same | `Phase20Color.Red == Phase20Color.Red` | true |
| phase20Chosen | `Phase20Color.Green` | Phase20Color.Green |
| phase21Circle | `Circle(r: Int) => r * r`で`Circle(5)` | 25 |
| phase21Rect | `Rect(w: Int, h: Int) => w * h`で`Rect(3, 4)` | 12 |
| phase21Value | データ付きの列挙子の値 | Phase21Shape.Circle(2) |
| phase22Some | `Phase22Option<Int>.Some(5)`を`match` | 5 |
| phase22None | `Phase22Option<Int>.None()`を`match` | 0 |
| phase22Text | `Phase22Option<String>.Some("x")` | Phase22Option.Some(x) |
| phase23Doubled | `?`で成功値を取り出して2倍 | Success(42) |
| phase23Rejected | `?`で失敗をそのまま返す | Failure(negative) |
| phase24Mapped | 成功値に`map` | Success(50) |
| phase24Flat | 関数参照を`flatMap` | Success(10) |
| phase24Error | 失敗のエラーに`mapError` | Failure(rejected) |
| phase24Fallback | 失敗に`unwrapOr(0)` | 0 |
| phase25Narrowed | nullチェック後の`this.held`を型引数推論に使う | 7 |
| phase25Expected | 引数の型から型引数を決める | 0 |
