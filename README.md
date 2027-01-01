# Lunet

**型で安全に守りながら、汎用のプログラムも数値計算も書ける言語**を目指しています。

JetBrains MPSの試作として始まり、現在はMPSなしで書いて実行できるテキスト版（`.ln`）もあります。長期の目標は、単独で使えるプログラミング言語にすることです。

## コンセプト

汎用と数値計算のどちらかに寄せず、同じ言語で両方を書けるようにします。

1. **実行前に誤りを見つける**
   - 静的型付きで、`val`（変更不可）が基本です。
   - `null`は`T?`で区別し、確認すると型が絞り込まれます。
   - 失敗は例外ではなく、`Result<T, E>`と`?`で扱います。
   - `match`は場合分けの漏れを許しません。
   - 暗黙の型変換はしません。
2. **汎用のプログラムを書く**
   - record、class、interface、enum、generic、ラムダ、パイプを使えます。
   - `if`・`when`・`match`は値になり、`val (a, b) = …`で分解でき、既存の型にも`fn Int.twice() = this * 2`とメンバーを足せます。自分の型でも、`fn plus(o: V) = …`があれば`a + b`と書けます。
   - 別ファイルの`import "x.ln" as x`、`private`と、文字列・辞書・入出力の標準ライブラリがあります。
3. **配列をそのまま計算する**
   - NumPyのように、`x * 2.0 + y`や`x > 0`が配列の要素ごとに効きます。
   - `a[a < 0] = 0`や`m[.., 0]`のように、条件、範囲、軸に合う要素をまとめて読み書きできます。
   - 形の違う配列はNumPyと同じ規則で補います。
   - 配列は値です。`a[0] = 10`と書き換えても、ほかの変数が持つ配列は変わりません。
4. **安心して実行できる**
   - 整数の桁あふれやゼロ除算は、黙って進めずエラーにします。
   - 実行ステップと再帰の深さに上限があります。
   - ファイル操作は`--allow-files`を付けたときだけ動きます。

```
import "stdlib/map.ln"

// 汎用: 型と辞書で集計する
record Sale(item: String, price: Int)
val sales = [Sale("apple", 120), Sale("banana", 80), Sale("apple", 130)]

val totals = emptyMap<String, Int>()
for sale in sales {
    totals.update(sale.item, 0) { it + sale.price }
}
print(totals["apple"] ?: 0)                          // 250

// 数値計算: 配列をまとめて計算する
val prices = sales.map { it.price }.toDouble()
print(prices * 1.1)                                  // 要素ごと
print(prices.select(prices > prices.mean()))         // 平均より高い値
```

### まだ足りないもの

次は、コンセプトに対して現在不足している点です（予定であり、実装済みではありません）。

| 分野 | 不足している点 |
| --- | --- |
| 数値計算 | 配列は最大1,000万要素。ほかの候補は[一覧](docs/BACKLOG.md) |
| 両方 | Java版の既定の実行は構文木を直接たどる方式で、ループの多い計算は遅い（`--vm`、Javaを使わない[`bin/lunet`](docs/NATIVE.md#lunetで書いたコンパイラ)、ネイティブ出力なら速い） |
| 汎用 | JSONがない |

数値計算の機能は`.ln`が先行しています。MPS版の配列演算は、左が`Array<Int>`の四則だけです。

## 方針（2026-12-30決定）

| 項目 | 方針 |
| --- | --- |
| 本体 | テキスト版`.ln`。MPS版は凍結して`legacy/mps/`に残し、新機能は`.ln`だけに追加する |
| 開発の中心 | LunetとC（2027-01-01決定）。コンパイラと道具はLunetで書き、実行時の土台だけをCで書く。Java版は当面、結果を照合するために残す |
| 優先する用途 | 数値計算を先に実用にする。汎用の言語を目指すことは変えない |
| 実行方式 | 当面はインタプリタ。将来はインタプリタでもバイナリでも動くようにしたい（独自バイナリも検討対象。未着手・方式未定） |
| 利用者 | まず自分用。公開とライセンスは後で判断する |

## MPS版

現状で凍結しています。以下の説明と後半の記録は、その時点までの内容です。

言語の構造・表示・参照スコープ・型検査と、保存済みモデルを実行するJava Interpreterを実装しています。エディタからは「Run Lunet File」で実行できます（後述）。MPSのRun Configurationは未実装です。

## `.ln`を使う（MPS不要）

JDK 17以降とPython 3が必要です。

```powershell
python java/build_cli.py
```

```powershell
.\java\dist\lunet.cmd examples/tour.ln
```

初めての場合は[入門](docs/TUTORIAL.md)から読みます。書き方、実行指定、標準ライブラリは[テキスト構文](docs/TEXT_SYNTAX.md)、エディタでの補完や誤りの表示は[エディタで使う](docs/EDITOR.md)にあります。テストは次の1行で、JavaテストとExamplesの出力をまとめて確認します。

```powershell
python tests/run_tests.py
```

## 現状と進捗（2026-11-08）

Phase 1はコード実装完了、Phase 2は全体未完了です。今回は`object?.field`をclassへ拡張しました。親classのフィールドも所属identityを検査し、型が分かる受け手の補完に継承フィールドを含めます。nullならフィールド型に対応したnullを返し、受け手は一度だけ評価します。関数値の安全呼出し`callback?(value)`も維持しています。

generic class／record／interface／method、宣言側in/out variance、構築時の型引数推論は、設計段階0〜5をMPS（Rebuild・Check Model）とJavaテストで確認済みです。これに加えて段階6（generic fun interface、4段未満の継承の構築引数検査、推論呼出しの閉じた境界の診断）を実装しましたが、MPSでは未確認です。さらに段階7（generic recordのメソッド／interface実装、境界経由のメンバー解決、継承6段までの構築検査、推論呼出しの境界診断の拡張）も未確認です。段階8でSafeMethodCallのRecordType受け手も追加しました（未確認）。段階9で依存境界と複数境界（`T: A & B`）も追加しました（未確認）。残りは7段以上の継承（実行時のみ）です。関数型varianceと宣言側varianceは別物として扱います。既存Sandboxを保持し、新しい関数値・推論例を末尾に追加しています。

Java実行テストは16群・計789 assertions成功。90519構造チェック（2026-12-05再実行）とSandbox CLIも成功しています。MPS Make／Check Model／UI操作・MPS型推論エンジンでの検証は今回未実施です。

MPSで報告されたgeneric呼出しのラムダ引数型推論エラーに対し、期待型を引数へ直接伝える型規則を修正しました。修正後のMPS確認は未実施です。

[開発進捗](docs/DEVELOPMENT_PROGRESS.md)に残項目と再開順序、[言語仕様](docs/LANGUAGE_SPEC.md)に現行仕様、[機能一覧](docs/LANGUAGE_FEATURE_STATUS.md)に実装状態を記録しています。ユーザーからPhase 2全体の継続実装の許可を受領しており、再承認待ちは不要です。

## 既存機能（部分実装を含む）

インターフェース、関数型インターフェースと型付きラムダ、クラス・抽象クラス、メソッド呼び出しを追加しました。既存のrecordはフィールドを差し替えられないデータとして維持し、インターフェースとメソッドを持てます。classは単一クラス継承と複数インターフェースの実装に対応し、`var`フィールドだけ変更できます。クラスの継承は許可する設計で、Kotlinの`open`／`final`修飾子は導入していません。

以下は現在のEditor表示相当です。`override`直後は実装先メソッドへの参照、`fn`直後は実装メソッド自身の名前です。両者の名前とシグネチャを一致させます。

```text
interface Named {
    abstract fn displayName(): String
}
record User(name: String) implements [Named] {
    override displayName fn displayName(): String => (this as User).name
}
abstract class Animal(name: String) {
    abstract fn speak(): String
    fn introduction(): String => (this as Animal).name
}
class Dog() extends Animal {
    override speak fn speak(): String => "woof"
}
val sampleDog = Dog("Pochi")
val animalView = (sampleDog as Animal)
val dogVoice = animalView.speak()

fun interface IntPredicate {
    abstract fn test(value: Int): Bool
}
val predicateLimit = 5
val aboveLimit = IntPredicate { (value: Int): Bool => value > predicateLimit }
val predicateAccepted = aboveLimit.test(10)
```

ラムダは関数型インターフェースを明示し、その唯一の抽象メソッドと同じ引数・戻り値型を記述します。外側の先行変数を捕捉し、生成元の関数が終了した後も使用できます。通常実行では捕捉した`var`の後続更新も見えます。関数型インターフェース型の引数や戻り値を使って、ラムダを関数に渡したり返したりできます。呼び出しは`predicate.test(value)`のようにメソッド名を使います。インターフェースには本体を持つ既定メソッドも定義できます。

継承したメソッドからの呼び出しも実際のインスタンスに応じてoverride先へ振り分けます。対象は宣言ノードのidentityと明示的なoverride参照で決まり、同じ名前だけの別インターフェースを実装済みとは扱いません。同名オーバーロードや複数の無関係な同名契約の統合は未対応で、曖昧な宣言を拒否します。overrideでは引数・戻り値型が完全一致する必要があります。

クラスのコンストラクターは継承元から派生先への順で全フィールドの値を受け取ります。上のDogには自分のフィールドがなくてもAnimalのname用に1引数が必要です。任意のコンストラクター本体・super呼び出し・初期化ブロックは未実装です。recordはクラスを継承しません。recordの不変性はフィールドの再代入禁止であり、フィールドに保持したclassインスタンス内部まで不変にするものではありません。

`this as T`は現在のレシーバーを明示型付きで参照します。`(value as T)`は実行時検査付きの型変換です。classの祖先型と実装インターフェースに対する`is`も使えます。MPSの既存型規則は型の等置を中心にしているため、異なる宣言型へ渡すときは明示的な`as`を使用してください。暗黙アップキャスト・スマートキャスト・ジェネリクス・ラムダ引数型の推論は今回の実装に含みません。

非同期タスクへ渡すときは、捕捉環境に加えてclassインスタンスのフィールドとラムダの捕捉環境もコピーします。コピー内の共有参照・循環参照は維持し、呼び出し元とタスク間で可変フィールドを共有しません。Taskハンドルは従来どおり共有します。スナップショットの探索深度は128で制限します。

言語定義・Editor・型規則・同一File内の型／メンバー参照候補と保存モデル実行を追加しました。MPS型規則は生成式／ラムダ／this／asの結果型、メソッド呼び出しの引数数・型・戻り値型、フィールド代入の型等置を扱います。継承循環、抽象クラスの生成、実装漏れ、override整合、SAM制約、ラムダの契約との整合、フィールドの所属・可変性、継承フィールド込みのコンストラクター引数は実行時に検査します。補完候補は同じFileのメンバーを列挙する段階で、レシーバー型やoverride可能な継承元だけに絞る処理は未実装です。メソッドの名前付き引数・既定引数は実行時には使用できません。

Sandbox末尾にUser／Named、Animal／Dog、Counter、IntPredicate、ラムダを受け取るapplyPredicateの例を追加しました。保存モデル実行の結果は`userDisplayName = Lunet`、`dogVoice = woof`、`dogName = Pochi`、`incrementedCount = 1`、`predicateAccepted = true`、`predicateRejected = false`です。MPS Make／Check Modelと新しいUI操作は未実行です。表示、宣言・ラムダの作成と入力、補完、参照移動、名前変更追従、診断表示はMPS上で確認が必要です。

配列生成、パイプ、標準Result、recordコピー更新、タスクスコープを追加しました。元のSandbox例を保持し、`main`末尾に5機能の例を追加しています。以下はprojectional editorの表示構文で、テキストパーサーを追加したものではありません。

```text
val collectedSquares = collect as Array<Int> {
    for item in [1 2 3] {
        if item > 1 { yield item * item }
    }
}
fn doubleNumber(value: Int): Int => value * 2
val pipedNumber = (21) |> doubleNumber
val successfulValue = Success(7)
val failedValue = Failure("bad input")
val successMessage = match successfulValue as String {
    Success => fn onSuccess(value: Int): String => value.toString()
    Failure => fn onFailure(reason: String): String => reason
}
val movedPoint = point with { x = 99 }
val scopedSquares = taskScope as Int {
    val leftTask = async (12 * 12)
    val rightTask = async (7 * 7)
    yield (await leftTask as Int) + (await rightTask as Int)
}
```

- `collect as Array<T> { ... }`は到達した`yield`の値を順に集めます。既存のfor・if・break・continueを組み合わせられ、0件なら空配列です。入れ子のcollectは独立します。要素型Tは明示し、各値を実行時に照合します。
- `(値, 追加引数...) |> 関数名`は同じFile直下のユーザー関数へ位置引数を渡します。入れ子にして連鎖できます。既存FunctionCallを継承し、引数評価は1回です。0引数のパイプは実行時エラーです。任意のメソッドをパイプ先に解決する機能はありません。
- `Success(value)`／`Failure(reason)`は組み込みの`Result`値です。例外を自動変換する機能ではありません。`match`はResult専用で、選んだ側の型付きハンドラーだけを実行します。ハンドラーは1引数、外側の先行変数を参照でき、通常のreturnか式本体で値を返します。これらの内包関数は通常の関数呼び出し候補には含めません。
- `recordValue with { field = expression ... }`は指定フィールドだけ差し替えた不変コピーを返します。元の値は変わりません。更新式は元の環境で評価し、先の更新結果を後の式へ暗黙に渡しません。フィールドは宣言ノードへの実参照で、所属違い・重複・型違いを実行時に拒否します。
- `taskScope as T { ...; yield value }`は値を返す前に、そのスコープ中に開始したタスクを回収します。yieldはそのスコープ本体を終了し、未到達の文は実行しません。yieldなしの通常終了はエラーです。失敗やreturn等による退出では子タスクへ停止を要求して回収します。回収時に未観測の失敗を検出した場合も残りへ停止を要求します。タスクは開始順に待つため、失敗した瞬間の即時キャンセルは保証しません。ネストしたtaskScopeは可能ですが、既存のタスク数・実行予算・タスク内async禁止は維持します。

型規則はResult構築・match対象・明示結果型・record更新の型伝播とフィールド値の等置を扱います。Resultは型引数を保持せず、ペイロードとハンドラー引数の整合、ハンドラーの1引数制約、match結果との整合、yieldの要素型と配置、更新フィールドの所属・重複は実行時検査です。record更新の補完候補を受け手のフィールドだけへ絞る専用スコープは未実装です。一般的な分解パターンやスマートキャストを提供するものではありません。

保存済みSandboxの結果は`collectedSquares = [4, 9]`、`pipedNumber = 42`、`successMessage = 7`、`failureMessage = bad input`、`movedPoint = Point(99, 20)`、`scopedSquares = 193`です。元の`point`は`Point(10, 20)`のままです。Java実行・XML整合性・保存型規則の限定評価で検証しています。新規構文のMPS Make／Check ModelとUI操作は未実行です。MPSでは表示、ノード作成・入力、補完、参照移動、名前変更追従、欠損ノードや型違いの診断表示を確認してください。

Taskを返す関数として非同期処理をまとめるSandbox例を追加しました。新しい`async fn`修飾子ではなく、既存の関数宣言とasync式を組み合わせています。引数はタスク開始時にコピーされ、呼び出し元関数が終了した後もタスク内で参照できます。

```text
fn squareAsync(value: Int): Task => async (value * value)
val squareTaskA = squareAsync(12)
val squareTaskB = squareAsync(7)
val parallelSquares = (await squareTaskA as Int) + (await squareTaskB as Int)
```

結果は193です。通常の関数呼び出し・引数の型検査と、async／awaitの実行を組み合わせて確認しています。

新しい文法`do { ... } while 条件`は本体を最低1回実行します。条件はBool、continue後は条件評価、breakは条件を評価せず終了します。本体のローカル変数は条件式から参照できません。Editor、条件型規則、ループ外break／continue診断規則を追加しました。新しい文法の表示・入力・補完・参照移動・名前変更追従・診断表示、MPS Make／Check Modelは未確認です。

明示的な非同期実行を追加しました。

```text
val backgroundTask = async 42
val backgroundResult = await backgroundTask as Int
// cancel backgroundTask で協調的な停止を要求できます。
```

`async`は式を4ワーカーのプールへ投入し、Taskを返します。変数環境は開始時点のスナップショットで、タスク内のvar更新は呼び出し元へ戻りません。可変classインスタンスとラムダの捕捉環境は上記の規則でコピーし、Taskハンドルは共有します。ASTは読み取り専用で共有します。ホストから実行中にASTを変更しないでください。出力は一行ごとに直列化しますが、タスク間の出力順は未定です。

`await task as T`は完了を待ち、実際の値をTと照合します。MPSではasyncの結果をTask、await/cancelの引数をTask、awaitの結果を明示型に制約します。Taskは型引数を保持しないため、タスク結果とawait型の不一致は実行時診断です。1回の実行につき最大32タスク、各タスクに独立した実行ステップ・深度予算を適用します。ネストしたasyncは実行時エラーです。

`cancel task`は停止要求を出し、タスクの次の評価ステップで停止します。到達済みdeferは停止要求を一時的に無視して実行しますが、通常のステップ予算は消費します。開始前にキャンセルされた本体のdeferは登録されません。キャンセルしたタスクのawaitは停止を観測した場合にエラーになります。すでに完了していた値は取得できるため、完了とキャンセルの競合は許容します。awaitやホストの出力コールバックなどの待機を強制中断する機能はありません。

File終了時に全タスクを回収します。awaitで未観測の失敗も実行全体のエラーにしますが、明示的にキャンセルを要求したタスクの失敗は終了時の回収では再報告しません。呼び出し元の失敗時には残りに停止を要求して回収します。自動並列化・タイムアウト・タスク間の共有可変変数は未実装です。

Sandboxの`backgroundResult = 42`、変数のスナップショット、結果型違い、未回収の失敗、タスク失敗時のdeferを検証しました。新しい文法のMPS上での表示・入力・補完・参照移動・名前変更追従・診断表示とMake／Check Modelは未確認です。

`defer { ... }`で、包含するBlockの終了時に後始末を登録できます。登録順の逆順に実行し、通常終了・return・break・continue・RuntimeExceptionでBlockを抜ける場合に適用します。文に到達しなかったdeferは登録されません。File直下では使えません。

```text
fn example(): Int {
    defer { print("finished") }
    return 8
}
```

defer本体は終了時の環境を参照し、その本体から外へreturn／break／continueすることは実行時エラーです。本体内部のループのbreakは使用できます。後始末で例外が発生しても残りを実行し、既存の実行時例外があれば後始末の例外をsuppressedとして保持します。後始末の失敗はreturnやループ制御より優先します。通常と同じ実行予算を消費するため、予算切れ・プロセス終了・JVMの致命的障害での後始末完了は保証しません。OSシグナルを受け取るshellのtrapそのものではありません。

Sandboxにdefer内のassertを追加しました。逆順・return時・例外時・後始末の失敗・欠損本体を含むJava検証は通過しています。配置と制御文のMPS静的診断は未実装です。新しいEditorの表示・入力・参照補完・参照移動・名前変更追従とMPS Make／Check Modelは未確認です。

非同期タスクとawaitは上記の制限付きで実装しています。自動並列化は未実装です。

値を返す`if`式を追加しました。表示は`if 条件 then 真の場合 else 偽の場合`です。既存のBlockを実行するif文とは別の`IfExpression`で、変数初期値・関数引数・戻り値などExpressionを置く場所で使えます。条件はBool、両側と結果は同じ型に制約します。elseは必須で、実行時は選択された側だけを評価します。ブロック末尾の式を結果にする文法は含みません。

```text
val ifLabel = if pointIsPoint then "record" else "other"
```

Sandboxに上記を追加し、`ifLabel = record`を確認しました。当時のテストは通過しました。if式の表示・入力・ネスト・補完・参照移動・名前変更追従と、条件／分岐の型違いの診断、MPS Make／Check Modelは未確認です。

文字列の検索・加工と剰余演算を追加しました。以下はMPSの表示相当です。

| 表示例 | 結果 |
| --- | --- |
| `"Lunet.mps".startsWith("Lunet")` | true |
| `"Lunet.mps".endsWith(".mps")` | true |
| `"Lunet.mps".contains("net")` | true |
| `"Lunet.mps".removePrefix("Lunet")` | ".mps" |
| `"Lunet.mps".removeSuffix(".mps")` | "Lunet" |
| `17 % 5` | 2 |

文字列メソッドは大文字小文字を区別し、正規表現として解釈しません。削除は一致した端を一度だけ取り除き、不一致では元の文字列を返します。空文字の検索はtrue、空文字の削除は変化なしです。`%`はInt専用で結果の符号は左辺に従い、0での剰余は実行時エラーです。既存の四則演算Conceptとは別の`RemainderExpression`で定義しています。入力・結果型の規則、欠損ガード、Editor、Sandbox例を追加しました。

当時のテストは通過しました。これら6機能のMPS上の表示・入力・補完、参照移動・名前変更追従、誤った入力型の診断表示とMake／Check Modelは未確認です。

文字列・数値ユーティリティを追加しました。各ConceptにはEditorと型規則があり、入力欠損をガードします。

| 表示 | 入力 → 結果 | 仕様 |
| --- | --- | --- |
| `text.trim()` | String → String | Java `strip`の空白判定で両端を除去 |
| `text.lowercase()` | String → String | Locale.ROOTで小文字化 |
| `text.uppercase()` | String → String | Locale.ROOTで大文字化 |
| `text.length()` | String → Int | Unicodeコードポイント数。書記素クラスタ数ではない |
| `text.isBlank()` | String → Bool | 空文字またはJava `isBlank`で空白だけか判定 |
| `number.abs()` | Int → Int | 絶対値。最小Intの絶対値はオーバーフローエラー |
| `number.sign()` | Int → Int | 負数は-1、0は0、正数は1 |
| `value.toString()` | 任意の値 → String | printと同じ形式への明示的変換 |

Sandboxに`sampleTrim`から`sampleTostring`までの8例を追加しています。当時のテストは通過しました。Editorの表示・入力・連結式の編集、補完、参照移動、名前変更追従、型違いの診断表示はMPS上で未確認です。

現段階ではリリース可能とは判定していません。残る必須項目は、nullable基底型とElvis両辺の整合性、配列の入力型制約、recordフィールドの所属・補完、MPS Make／Check Modelと編集操作の確認です。保存モデル用ランチャーとMPS内の実行UIも別で、後者は未実装です。

- 配列の`distinct()`は重複を除去し、最初に現れた順序を保った新しい配列を返します。recordは同じ宣言と同じフィールド値、型付きnullは同じ基底型を重複とみなします。
- 配列の`sorted()`はIntの昇順、Stringの辞書順（JavaのUTF-16文字列比較）に並べた新しい配列を返します。Bool・recordなどの並べ替えは実行時エラーです。両操作は元の配列を変更せず、要素の処理・比較で実行予算を消費します。`distinct()`は最悪二乗時間です。
- 両操作のMPS型規則は受け手の型を結果に伝播します。受け手が配列であることと`sorted()`の要素型の制約は現在、Java実行時に検査します。

- 変数宣言：`val <name> = <value>`。任意の型注釈 `val x: Int = 10`。
- 整数・文字列・真偽値のLiteral。
- 変数・Parameter参照：lexical scopeで同じBlock／Fileの先行宣言、親スコープの先行宣言、包含関数の引数を参照可能。自己・前方・子Block・別File参照は対象外です。
- 内側の同名宣言によるshadowing。同じFile／Block内の重複変数名と、同じ関数の重複引数名を診断します（関数本体Blockの変数は引数を遮蔽できます）。
- `IntType`・`StringType`・`BoolType`の推論と、初期値から宣言・参照への型伝播。
- 整数同士の四則演算（`+ - * /`）。両辺と結果を整数型に制約します。
- `StringConcatenation`による文字列同士の`+`。整数演算とは別のConceptで、両辺と結果をString型に制約します。暗黙変換はありません。
- `print(<式>)`は値を表示し、`assert(<Bool式>)`は偽の場合に実行時エラーにします。`assert`の条件はMPS型規則でもBoolに制約します。
- `when { 条件 -> Block ... else Block }`は条件を上から評価し、最初に真になった枝だけを実行します。`else`は必須で、各枝は独立したBlockスコープです。条件はBool型に制約します。現在は値を持つsubject式を省いた形式です。
- `<式> is <型>`は実行時型判定を行い、Boolを返します。Int・String・Bool・`Array<T>`・recordに対応します。recordは宣言ノードのidentityで判定します。静的な絞り込みは、不変val／Parameterに対するisのthen分岐内に限定して対応しています。
- `条件 ? 真の場合 : 偽の場合`の三項演算子は式として使えます。条件をBoolに、両側と結果を同じ型に制約します。Java Interpreterは選ばれた側だけを評価します。
- `T?`、型付きの`null as T?`、`左 ?: 右`を追加しました。`?:`は左がnullのときだけ右を評価し、結果は右の型として推論します。Java Interpreterは右の値がnullでないことと、nullの基底型に合うことを検査します。MPS型規則で左側のnullable基底型と右側の型を一致させる検査、非nullの`T`から`T?`への代入互換性、および文脈から型を推論する裸の`null`は未実装です。
- `break`・`continue`で最も内側の`for`／`while`を制御できます。関数呼び出しを越えてループ制御は伝播しません。ループ外では実行時エラーです。MPSにもループ外診断規則を追加しましたが、MPS上での診断表示は未確認です。範囲`for`は要素を一括生成せず、実行予算を守りながら逐次処理します。
- `<式> in <配列または半開範囲>`は包含判定を行い、Boolを返します。配列では要素型を実行時に検査し、範囲では整数を要求します。MPS型規則は結果のBool型を定めていますが、左右の型の静的制約は未実装です。
- Block、型付きParameter、FunctionDeclaration、ReturnStatement、IfStatement。
- 整数同士の比較（`== != < <= > >=`）と、文字列／真偽値同士の等値比較（`== !=`）はBool型。if条件はBoolに制約します。
- 引数は必須型注釈から推論。変数の注釈と初期値、return式と最寄り包含関数の必須戻り値型を一致させます。関数外returnを診断します。
- `FunctionCall`：必須の関数参照と0個以上の式引数。同じFile直下と、importしたFile直下の関数が対象で、宣言順に依存せず前方・再帰呼び出しが可能です。入れ子関数と、importしていないFileの関数は対象外です。表示・補完は関数の独自nameを使い、既存リンクの所属も検査します。
- `NamedArgument.target`の候補は、その引数を含む呼び出しの参照先関数に属するParameterだけです。補完と既存リンクの所属検査に同じscope ruleを使います。
- 呼び出し結果の型を参照先の戻り値型と、各引数の型を位置対応するParameterの型注釈と等置します。既定値・名前付き引数を考慮して引数不足・過剰、重複指定、未知／別関数Parameter参照、型不一致を診断します。
- `IfStatement.elseBody`は任意のBlock。then／elseは独立した子スコープです。
- `LogicalBinaryExpression`は必須left／rightと`&&`／`||`、`LogicalNotExpression`は必須operandを持ちます。各オペランドと結果はBool型で、論理二項式と否定のoperandは括弧付きで表示します。
- Java Interpreterは一次元の不変配列、添字、長さ、`Array<Int>`のスカラー／同長配列との要素ごとの四則演算、`start..<end`範囲と配列／範囲の`for`を実行します。`MutableVariableDeclaration`、代入、`while`も実行でき、既存の`val`は不変のままです。String／Bool配列の算術演算、多次元配列、broadcastingは未実装です。
- `Array<Int>`の`sum()`・`min()`・`max()`を追加しました。結果はIntで、`sum()`の空配列は0、`min()`・`max()`の空配列は実行時エラーです。合計の32bitオーバーフローを検査し、各要素の処理は実行予算を消費します。MPS型規則は結果をIntに制約し、入力配列の要素型はJava実行時に検査します。
- 配列の`reversed()`は要素順を逆にした新しい不変配列を返します。MPS型規則は受け手の型を結果へ伝播し、Java Interpreterは配列以外の受け手を拒否します。
- `var`の初期値・任意の型注釈からの型伝播、代入先が`var`であることと代入値の型一致、`while`条件のBool制約をMPS型規則として定義しています。MPS上での診断表示は未確認です。
- Java Interpreterは単一式関数本体、Block関数本体、Parameter参照を持つ名前付き引数、既定値付きParameterを実行します。`body`と`expressionBody`、`defaultValue`はoptional childで、関数はどちらか一方の本体を持ちます。位置引数は名前付き引数より前に限り、重複・未知・必須引数不足をエラーにします。
- 追加した配列・範囲・`for`・名前付き引数・`Array<T>`を含む各ConceptのEditorと、文の縦方向表示。既定値と単一式本体も通常の宣言Editorから入力できます。
- 関数EditorはBlock本体と単一式本体のうち使用中の形式を表示します。引数0個の関数宣言・呼び出しは編集可能な空セルで`()`と表示します。
- `var`の任意の型注釈は、存在するときだけEditorに表示します。
- 不変の`record`を表すConceptとEditorを追加しました。`RecordDeclaration`は型付きフィールドを持ち、`RecordType`、位置引数の`RecordConstruction`、`RecordFieldAccess`で生成と参照を表します。Java Interpreterは構築時に個数・型を検査し、フィールド参照は宣言ノードへのリンクを使います。

recordのMPS型規則には構築式・フィールド宣言・フィールド参照の型伝播と、重複するrecord名・フィールド名の診断を追加しました。構築引数の個数不一致と位置ごとの型不一致も診断する規則を追加しました。フィールド参照先と受け手の所属のMPS診断・補完規則は未実装です。Java Interpreterでは実行時に検査します。

全経路のreturn保証、一般の暗黙変換、実行用Generatorは未実装です。Smart Castは不変宣言のis条件・否定・短絡・直接returnのある先行ifに対応しています。文字列／真偽値の比較は`==`／`!=`だけをサポートし、順序比較や異種型比較は許可しません。配列Literal／アクセス／長さ／`Array<T>`／配列演算と、既定値を考慮した呼び出し診断の保存モデル定義を追加しました。`VariableReference.target`のスコープ規則は`ForStatement`のbodyから親へ進む際にloop variableを候補へ加えます。iterable式やループ外には加えません。この規則のMPS上での動作は未確認です。欠損child／未解決referenceは型規則の適用条件で扱い、手動の再帰的型推論は行いません（MPS標準の必須要素診断とは別です）。optional childの表示条件は定義済みですが、MPS UI上の作成アクションは未実装です。

## Sandboxの例

全実装構文のサンプルは`Lunet.sandbox`の`main`にまとめています。機能別Fileは削除し、重複する宣言を増やさず固有の例を統合しました。[サンプル索引](docs/SANDBOX_EXAMPLES.md)で構文とmain内の宣言名を確認できます。

関数の前方・再帰呼び出しは`factorialOfFive = 120`、return時のdeferは`returnedBeforeCleanup = 7`、逆順の後始末は`cleanupLifoResult = 21`として確認できます。

`main`末尾には、既定引数の型照合を試せる次の正常例もあります。

```text
fn defaultAnswer(value: Int = 42): Int => value
val answerFromDefault = defaultAnswer()
val answerFromArgument = defaultAnswer(7)
```

保存モデルCLIの結果は順に42、7です。MPS上の表示・入力・診断は未確認です。型不一致の確認は別の一時モデルで既定値をStringに変更して行い、通常のSandboxには不正例を残さないでください。

`Lunet.sandbox`モデルの`main`には、次のASTがあります。

```text
val x = 10
val expression = 10 * 500
val y = x + 20
val name = "Lunet"
val enabled = true
val disabled = false
val nameCopy = name
val enabledCopy = enabled
val sameName = name == "Lunet"
val differentName = name != "Java"
val sameFlag = enabled == true
val differentFlag = enabled != false
val difference = y - x
val quotient = expression / x

fn add(a: Int, b: Int): Int {
    val result = a + b
    return result
}
val typedX: Int = x
if x > 5 {
    val message = "large"
    val localSum = x + y
}
```

既存の例を保持し、次の呼び出し・else・論理式の例を追加しました。

```text
val result = add(x, 20)
if result > 20 {
    val message = "large"
} else {
    val message = "small"
}
val ready = (enabled && !(result < 20))
val numbers = [1 2 3]
val scaled = numbers * 2
val second = numbers[1]
val numberCount = numbers.length
for i in 0..<3 { val currentIndex = i }
fn twice(value: Int): Int => value * 2
val twiceResult = twice(6)
val namedResult = add(6, b = 2)
val arraySum = numbers + [4 5 6]
fn rangeProbe(): Int {
    for i in 0..<3 { return 9 }
    return -1
}
val rangeResult = rangeProbe()
fn arrayProbe(): Int {
    for item in numbers { return 7 }
    return -1
}
val arrayLoopResult = arrayProbe()
val defaultResult = add(x, b = 2)
val typedNumbers: Array<Int> = [4 5]
val omittedDefaultResult = add(x)
var counter = 0
while counter < 3 { counter = counter + 1 }
val whileResult = counter
var sampleCounter: Int = 1
sampleCounter = sampleCounter + 2
fn sampleCounterValue(): Int { return sampleCounter }
val sampleCounterResult = sampleCounterValue()
record Point(x: Int, y: Int)
val point: Point = Point(10, 20)
val pointX = point.x
val numberSum = numbers.sum()
val numberMin = numbers.min()
val numberMax = numbers.max()
val reversedNumbers = numbers.reversed()
print(point)
print(numberSum)
assert(pointX == 10)
val greeting = "Hello, " + name
print(greeting)
fn welcome(person: String): String => "Hello, " + person
val welcomeMessage = welcome(name)
print(welcomeMessage)
val pointIsPoint = point is Point
val pointIsInt = point is Int
val numbersAreInts = numbers is Array<Int>
when {
    pointIsInt -> { print("int") }
    pointIsPoint -> { print("record") }
    else { print("other") }
}
val pointKind = pointIsPoint ? "record" : "other"
val selectedNumber = pointIsInt ? 0 : 42
val maybeName: String? = null as String?
val displayedName = maybeName ?: "guest"
val cleanNumbers = [3 1 3 2 1].distinct().sorted()
val hasTwo = 2 in numbers
val insideRange = 2 in 0..<3
for i in 0..<5 {
    if i == 1 { continue }
    if i == 3 { break }
    print(i)
}
```

実行結果は`result = 30`、`ready = true`、`sameName = true`、`differentName = true`、`sameFlag = true`、`differentFlag = true`、`numbers = [1, 2, 3]`、`scaled = [2, 4, 6]`、`second = 2`、`numberCount = 3`、`twiceResult = 12`、`namedResult = 8`に加え、`arraySum = [5, 7, 9]`、`rangeResult = 9`、`arrayLoopResult = 7`、`defaultResult = 12`、`typedNumbers = [4, 5]`、`omittedDefaultResult = 12`、`sampleCounterResult = 3`、`point = Point(10, 20)`、`pointX = 10`、`numberSum = 6`、`numberMin = 1`、`numberMax = 3`、`reversedNumbers = [3, 2, 1]`、`greeting = Hello, Lunet`、`welcomeMessage = Hello, Lunet`、`pointIsPoint = true`、`pointIsInt = false`、`numbersAreInts = true`、`pointKind = record`、`selectedNumber = 42`、`maybeName = null`、`displayedName = guest`、`hasTwo = true`、`insideRange = true`です。`print`の出力は順に`Point(10, 20)`、`6`、`Hello, Lunet`、`Hello, Lunet`、`record`、`0`、`2`です。最後の論理式の保存ASTは`enabled && !(result < 20)`、つまり否定のoperandが比較式です。テキスト構文の優先順位を定義する例ではありません。

これらはMPS上での表示相当の例で、projectional editorでASTを編集します。変数・関数参照は名前文字列ではなく宣言ノードへのリンクです。開発用CLIは保存済み`.mps`を読みますが、テキストで書いた`.ln`ファイルも実行できます（対応範囲は一部。[テキスト構文](docs/TEXT_SYNTAX.md)）。

## 構成

| パス | 役割 |
| --- | --- |
| `cli/` | `lunet`コマンドの入口（`lunet.ln`） |
| `compiler/` | Lunetで書いたコンパイラ。字句解析、構文解析、型検査、命令列、Cへの変換。自分自身をコンパイルでき、できた実行ファイルはJavaなしで動く（[使い方](docs/NATIVE.md#lunetで書いたコンパイラ)） |
| `tools/` | コンパイラを使う道具。言語サーバー、整形、対話実行、テスト実行 |
| `runtime/` | Cで書いた実行時の土台。`lunet.c`（ライブラリ）と`machine.c`（命令列の実行） |
| `stdlib/` | Lunetの標準ライブラリ |
| `bootstrap/` | Cコンパイラだけで`lunet`を作るためのCのソース（生成物）とスクリプト |
| `editors/` | エディタの拡張 |
| `CMakeLists.txt` | CLionなどでCを読み、デバッガで追うための設定（[使い方](docs/EDITOR.md#clion)）。ふだんのビルドには要らない |
| `tests/` | テスト。Javaのテストには、保存モデルの構造契約テスト（MPS型推論実行とは別）も含む |
| `java/` | 照合用のJava版。`src/`に処理系と保存モデルの読込、`run.py`に開発用ランチャー、`build_cli.py`にjarの作成 |

依存の向きは`cli` → `tools` → `compiler` → `stdlib`です。`compiler/`から`tools/`や`cli/`を`import`しません。`runtime/`は、Lunet版とJava版のどちらが作るCにも入ります。

次はMPS版です。開発からは外し、記録として`legacy/mps/`に残しています。

| パス | 役割 |
| --- | --- |
| `legacy/mps/languages/Lunet/Lunet.mpl` | 言語モジュール定義 |
| `legacy/mps/languages/Lunet/models/Lunet.structure.mps` | Concept・プロパティ・子要素・参照・型の定義 |
| `legacy/mps/languages/Lunet/models/Lunet.editor.mps` | 表示・編集セルの定義 |
| `legacy/mps/languages/Lunet/models/Lunet.constraints.mps` | 変数・関数スコープ、shadowing、独自参照候補名 |
| `legacy/mps/languages/Lunet/models/Lunet.typesystem.mps` | 型推論・注釈・return・呼び出し・算術／比較／論理演算・if条件・重複名診断 |
| `legacy/mps/languages/Lunet/generator/templates/` | Generatorの雛形（実行用変換は未実装） |
| `legacy/mps/languages/Lunet.runtime/` | MPSからJava版を使うためのモジュールと`build_jar.py` |
| `legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps` | サンプルAST |

## 式の入力

式の右端で`+ - * / % == != < <= > >= && ||`を打つと、その式を左辺にした式になります。式の空欄で数字（9桁まで）を打つと整数になります。左から順に打つと演算子の優先順位に合わせて式が組まれます（`10 - 2 - 3`は`(10 - 2) - 3`、`1 + 2 * 3`は`1 + (2 * 3)`）。優先順位の処理を使うには`build_jar.py`でjarを作り直してからRebuildします（MPSを起動中にjarを作り直した場合は再起動が必要です）。

補完候補は `val`・`var`・`for`・`class`・`arithmetic` などの短い呼び名で表示され、その名前を打つと入力できます。`true`・`false` はそのまま打てます。文字列は `"` を打つと作られます。

式の後ろで `.trim`・`.size`・`.startsWith` などのメソッド名、または `?:`・`in`・`..`・`[`・`is`・`as`・`concat` を打つと、その式を最初の項にした式になります（この後ろに打つ形と、二度目に追加した呼び名はMPS未確認）。

数の前のマイナスは、空欄で`-`を打ってから中身を入力します（`-5`、`-x`）。整数専用です（MPS未確認）。

`var`には`+= -= *= /= %=`が使えます（Int専用）。文の空欄で`+=`などを打ち、代入先と値を入力します（MPS未確認）。

`else`と型の注釈は後から追加できます。`if`の中でAlt+Enter →「Add Else Block」（または`if`の閉じ括弧の後ろで`else`）、変数宣言でAlt+Enter →「Add Type Annotation」を選び、現れた欄に型名を入力します（MPS未確認）。

## テキストの .ln を実行する

型検査まで済んだプログラムは、`lunet --build out.lnc main.ln`で独自形式の`.lnc`に書き出し、`lunet out.lnc`で実行できます（[テキスト構文](docs/TEXT_SYNTAX.md)）。中身は独自の命令列で、JVMの機械語に変換して実行します。保存せずに速く実行するには`lunet --vm main.ln`を使います。仕組みと測定結果は[命令列とVM](docs/BYTECODE.md)にあります。`lunet --native out main.ln`では、Cコンパイラを使って、Javaなしで動く実行ファイルを作れます（試作。[Cへの変換](docs/NATIVE.md)）。同じ変換をLunetで書いたコンパイラもあり、Javaを使わずに、Cコンパイラだけで作成・実行・テストができます（`bootstrap/build.cmd`で`bin/lunet.exe`を作る。[使い方](docs/NATIVE.md#lunetで書いたコンパイラ)）。

```powershell
python java/run.py examples/hello.ln
```

`java/build_cli.py`で作る`java/dist/lunet.cmd`を使うと、毎回のコンパイルなしで実行できます。

MPS版のSandboxで使っている文法は、すべてテキストで書けます（例: `examples/tour.ln`）。型は実行前に検査します。1行ずつの入力とコマンドライン引数も読めます（例: `examples/greet.ln`）。詳しくは[テキスト構文](docs/TEXT_SYNTAX.md)を参照してください。

## MPSから直接実行

エディタのFile内でAlt+Enterを押し、「Run Lunet File」を選ぶと、保存前の内容を含むモデルを実行して結果をダイアログに表示します。

実行中にエラーになると、停止した場所（`main > half > BinaryExpression`のような包含関係）も表示します。

初回とランタイムの変更後は、jarを作り直してからMPSでRebuildします（引数はMPSのインストール先）。jarはGitに含めません。

```powershell
python legacy/mps/languages/Lunet.runtime/build_jar.py "<MPSのインストール先>"
```

`Lunet.runtime`モジュールは`lib/lunet-runtime.jar`をライブラリとして参照します。インテンションを追加・更新した後に一覧へ出ない場合は、MPSを再起動してください。

## 保存済みモデルを実行する

JDK 17以降（`java`と`javac`をPATHに設定）とPython 3が必要です。プロジェクトルートで実行します。

```sh
python3 java/run.py legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
```

追加例を含むSandboxに対するCLI実行を確認済みです。任意の第2引数でFile名を指定でき、省略時は`main`です。`print`の出力後、`Main`はFile直下の変数を`name = value`形式で表示し、`RuntimeError`では終了コード1、引数誤りでは2を返します。

このランチャーは`javac --release 17`でJavaソースを一時コンパイルして実行します。独立したビルド設定はなく、`.msd`は変更していません。JavaソースはMPS Makeに統合されていません。

### ランタイムの構成と実行仕様

- `Node`はkind・property・children・targetを提供するAST用SPIです。同じ宣言への参照は同じNodeオブジェクトを指す必要があります。
- sealed `Value`は`IntValue`・`StringValue`・`BoolValue`・不変の`ArrayValue`・`RecordValue`・`NullValue`に加え、`ResultValue`・`TaskValue`・`ObjectValue`・`LambdaValue`を扱います。`RangeValue`は実行時の半開範囲を表します。`Environment`は宣言Nodeのidentityをキーとし、親Environmentをたどります。`val`は一度だけ初期化できます。
- `Interpreter`はLiteral、変数、整数演算・比較、Bool論理演算、配列、添字、長さ、`sum()`・`min()`・`max()`・`reversed()`、record、半開整数範囲、`for`、可変変数への代入、`while`、Block、関数呼び出し、return、if／else、`when`、`is`、三項演算子、型付きnull、Elvis演算子、`break`・`continue`・`in`、`print`、`assert`、文字列連結を実行します。`&&`／`||`は短絡評価です。
- 整数は符号付き32bitで、四則演算のオーバーフローとゼロ除算はエラーです。除算は0方向への切り捨て（例：`-7 / 2 = -3`）です。
- 関数は同じFile直下だけを事前登録し、前方・再帰呼び出しに対応します。単一式本体は`expressionBody`で表し、既存のBlock＋return形式も維持します。位置引数、Parameterへの参照を持つ`NamedArgument`、Parameterの`defaultValue`を扱います。引数式は呼び出し元で評価し、関数の環境はグローバル環境を親とします（呼び出し元のローカル変数は捕捉しません）。変数の可視性は宣言位置に従います。
- private `ReturnSignal`はBlock・ifを越えて値を戻す内部制御です。実行時の個数・型不一致、未解決／スコープ外参照、関数外return、戻り値なしの終了などは`RuntimeError`です。全経路returnの静的保証はありません。
- 既定上限は100,000実行ステップ、評価深度128です。`Interpreter(maxSteps, maxDepth)`で上限を変更できます。`Interpreter(Consumer<String>)`または`Interpreter(maxSteps, maxDepth, Consumer<String>)`で`print`の出力先を指定できます。上限は正の値かつ`maxDepth <= 10000`が必須です（`.ln`の実行は深さ10,000、ステップ5億を使います）。AST包含深度の上限128は固定です。
- `SavedModel`はpersistence v9のLunetモデルのregistryを読み、ローカルの実ノードID参照を復元します。`resolve`の名前で参照を代用しません。別モデル参照、DOCTYPE／外部エンティティを拒否します。汎用MPSローダーではありません。
- 保存時に省略されたBool値はMPSの既定値false、未設定のString値はこのローダーの規約として空文字にします。Int値の未設定・不正値は実行時エラーです。

ランタイムはMPS型検査の代替ではありません。未実行の分岐・関数本体や短絡評価で飛ばされた部分の不正が、必ず実行時に検出されるわけではありません。

live `SNode`アダプター、MPS Run Configurationは未実装です（テキストの`.ln`は別の入口で実行します）。調査したMPS APIでは管理されたread action内でのアクセスが必要です。将来の接続はその中でidentityを維持する`Node`スナップショットを作り、repositoryから切り離して実行する設計です（未実装）。

## MPSで開く・確認する

1. JetBrains MPSを用意し、`legacy/mps`フォルダをプロジェクトとして開きます（この場所へ移した後の動作は未確認。うまく開けないときは、移す前のタグ`mps-last`を使います）。
2. `Lunet`、`Lunet.runtime`、`Lunet.sandbox`の各モジュールが読み込まれていることを確認します。
3. プロジェクトのMakeとモデル検査を実行します。
4. `Lunet.sandbox`モデルの`main`を開き、表示・補完・参照移動を確認します。

対応するMPS本体のバージョンは、このドキュメントでは固定していません。モジュール内の`languageVersions`は言語ごとのバージョンであり、MPS製品のバージョンではありません。MPSの独立したコマンドラインビルド手順は未整備です。

## 検証状況と確認項目

`distinct()`・`sorted()`の追加では、Java実行テストの重複除去順・整数／文字列ソート・空配列・非対応型と、保存Sandboxの`cleanNumbers = [1, 2, 3]`を確認しました。当時のテストは通過しました。Editorの表示・入力・連結した呼び出しの編集、MPS Make／Check Modelは未確認です。

JavaテストはJDK 17以降で実行します。PowerShellでは次のようにコンパイルして実行できます。

```powershell
New-Item -ItemType Directory -Force .build/runtime-tests | Out-Null
$runtimeSources = Get-ChildItem java/src -Recurse -Filter *.java
javac -encoding UTF-8 --release 17 -d .build/runtime-tests $runtimeSources.FullName (Get-ChildItem tests -Filter *.java).FullName
java -cp .build/runtime-tests RuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests OopRuntimeTest
java -cp .build/runtime-tests ArrayTypeRuleTest
java -cp .build/runtime-tests Phase2RuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests GenericRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests TypeBoundRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests InferredGenericRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests GenericLocalTypeRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests FunctionValueRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests SafeFunctionRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests SafeClassFieldRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests NullCoalescingFieldRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests SafeMethodRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests SmartCastRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests BoundedMemberRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests GenericNamedArgumentRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
java -cp .build/runtime-tests GenericRecordRuntimeTest legacy/mps/languages/Lunet.sandbox/models/Lunet.sandbox.mps
```

まとめて実行するには`python tests/run_tests.py`を使います（`examples/`の出力を`tests/expected/`と比べます。出力を意図して変えた場合は`--update`）。以前のPythonの構造テストは削除しました。以前の保存型規則の限定評価テストは現在の構成にはありません。JavaテストはMPSのMake・型検査を代替しません。`run.py`は保存モデルを実行するランチャーとして保持しています。

Javaテストは実際にInterpreterと保存モデルCLIを実行し、演算・短絡・スコープ・関数・再帰・return・不正入力・実行上限を検証します。SandboxのCLI実行は成功し、`omittedDefaultResult = 12`、`whileResult = 3`、`point = Point(10, 20)`、`pointX = 10`、`numberSum = 6`、`numberMin = 1`、`numberMax = 3`、`reversedNumbers = [3, 2, 1]`を確認しました。配列集約の空配列・型違い・オーバーフロー、`reversed()`の空配列・非配列、`print`の出力、`assert`の失敗、文字列連結の型違い、三項演算子の非選択側の非評価、nullable型とElvis演算子、ループ制御と包含判定をテストしています。生成物数や存在だけを成功の根拠にはしません。

ユーザーから、`when`・`is`を含むSandboxがエラーなく表示できたとの報告がありました。今回追加した三項演算子・nullable型・型付きnull・Elvis演算子・break・continue・inのMPS上の表示・入力と、追加型規則のMPS Make／モデル検査は未確認です。生成済みファイルの存在だけでは、検証成功とは判断しません。

- `main`の表示、各Literalと演算子の編集。引数0個の関数宣言・呼び出しが`()`と表示され、空セルから引数を追加できること。Block本体の関数では`<no expressionBody>`が出ず、単一式本体の関数では`<no body>`が出ないこと。
- 参照先への移動、宣言名変更後の表示追従。
- 変数補完に自己・前方・別`File`の宣言が出ないことと、既存リンクのスコープ違反診断（関数の前方参照は許可）。
- 重複名と、`"Lunet" + 20`や`true * 2`の型エラー。
- 未入力・未解決参照・循環参照で検査が異常停止しないこと。
- 空／複数／ネストBlock、カンマ区切り引数、関数・return・比較式・ifの表示と入力。
- 引数・親Block・Fileの補完、shadowing、および遮蔽された宣言への既存リンクの診断。
- 引数重複、Block内重複、明示型不一致、return型不一致、関数外return、非Boolのif条件の診断。
- 配列・範囲・`for`・名前付き引数・`Array<T>`の表示、子要素入力、参照候補、既存リンク診断。特に`for`のbody内ではloop variableを参照でき、iterable式やループ外では参照できないこと。`NamedArgument.target`では呼び出し先のParameterだけが候補になり、別関数への既存リンクが診断されること。
- 関数の独自名表示・変更追従、前方／再帰呼び出しの補完と参照移動、別File／入れ子関数への既存リンクの診断。
- 呼び出しの引数過不足・型不一致、論理式の入力／入れ子表示・非Boolの診断、then／else間のスコープ隔離。
- `var`の型推論と明示型不一致、`var`への正常な代入、`val`・Parameterへの代入拒否、代入値の型不一致、非Boolの`while`条件の診断。欠損した代入先・値や未解決参照でも異常停止しないこと。
- `record`生成の引数過不足・位置ごとの型不一致を一時モデルで診断でき、未入力の型・未解決record参照・欠損引数で検査が異常停止しないこと。`RecordType`の補完・参照移動・record名変更追従も確認すること。
- `numbers.sum()`・`numbers.min()`・`numbers.max()`・`numbers.reversed()`の表示と入力、前3つのInt型推論と`reversed()`の配列型伝播を確認すること。空配列や非Int要素の実行時エラーはCLIで検証済みです。
- `print(point)`、`assert(pointX == 10)`、文字列同士の`+`、`welcome(name)`の表示・入力と、`assert`の非Bool条件および文字列連結の型違いが診断されること。
- `when`の枝の追加・並べ替えと`else`、各枝のBlockの表示・入力。最初に真の枝だけが実行されること、非Bool条件の診断、枝間で変数が漏れないこと。
- `is`の型セルとrecord参照の補完・参照移動・名前変更追従。Int・String・Bool・配列・recordの判定結果を確認すること。
- 三項演算子の条件・真側・偽側の入力と表示、非Bool条件・両側の型不一致の診断、選ばれない側の非評価を確認すること。
- `String?`、`null as String?`、`maybeName ?: "guest"`の表示と入力、型付きnullの型推論、非nullの左側では右側が評価されないことを確認すること。nullable基底型と右側の型の静的な一致検査は今後の実装項目です。
- `break`・`continue`・`in`の表示と入力、最も内側のループへの作用、配列・半開範囲の包含判定を確認すること。ループ外の制御文にはMPS診断規則を追加しました。`in`の左右の型違いは現時点では実行時検査です。

`var`・代入・`while`の診断は、通常のSandboxとは別の一時モデルで次のASTを作って確認します。以下はMPS上の表示相当で、テキストとして読み込む構文ではありません。

| 表示相当の例 | 期待する結果 |
| --- | --- |
| `var count: Int = 0` → `count = 1` → `while count < 3 { count = count + 1 }` | 型エラーなし |
| `var count: Int = "wrong"` | 初期値と注釈の型不一致 |
| `var count = 0` → `count = "wrong"` | 代入値の型不一致 |
| `val fixed = 0` → `fixed = 1` | `val`を代入先にしたエラー |
| `while 1 { }` | 条件がBoolでないエラー |

これらのMPS上の診断表示は未確認です。不正例は通常のSandboxに保存しません。

特に壊れやすい点は、共通marker interface `IValueDeclaration`への参照、種類別の独自name表示、階層スコープとshadowing、optional childのセルです。型注釈がない変数宣言とelseBodyがないifでは、それぞれ注釈セル・else集合セルを非表示にします。既定値と単一式本体の表示セルは確認できますが、optional childを作成する変換アクションとprojectional editor上の補完・参照移動は未検証です。保存ASTとしては実装済みです。

今回もMPSのMake／Check Modelは未実行です。独立CLIビルド定義がなく、インストール済みMPSの定義・サンプルは参照しましたが、型検査エンジンやUIでの動作を保証するものではありません。

不正例は通常のSandboxに残さず、一時的な検証モデルで確認してください。

## 開発方針

全体の方向は[方針](#方針2026-12-30決定)を参照してください。MPSモデルを変更する場合は、元の`.mps`モデルを変更し、`source_gen`などの生成物は直接編集しません。既存ノードIDと参照を維持し、外部Concept IDやroleを推測で追加しない方針です。AIエージェント向けの詳細は[AGENTS.md](AGENTS.md)を参照してください。

`while`は実行予算を消費し、可変変数は専用のslotを使って既存の`val`の意味を維持します。ユーザー定義型は不変のrecordから始めています。標準ライブラリは明示的なcallable抽象を設ける方針で、Java reflectionによる暗黙の公開は行いません。可変フィールド・メソッド・継承は上記の制限付きで実装しています。標準ライブラリのcallable抽象は`NativeFunctionDeclaration`と`NativeLibrary`で実装済み（MPSでは未確認）で、Math系・文字列系の標準関数を登録しています。関数は`::name`（File直下の関数）、メソッドは`::receiver.method`（レシーバを一度評価して束縛し、実行時クラスで仮想ディスパッチ。`?.`、genericメソッド、ラムダのレシーバにも対応。`::Type.method`はレシーバを引数に取る）で関数値になります（MPSでは未確認）。

### Phase 2.13の追加

`receiver?.method(args)`の安全メソッド呼出し、不変宣言の早期return後のSmart Cast、配列上限境界を持つTの配列演算／for／inを追加しました。受け手がnullならメソッド引数を評価しません。Sandboxの追加例と結果は[サンプル一覧](docs/SANDBOX_EXAMPLES.md)を参照してください。Phase 2全体は未完了です。MPSでの表示・型推論の確認はユーザーが後で実施します。
