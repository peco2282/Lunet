# Lunet 現行仕様

更新日: 2026-11-03。元モデルとJava Interpreterに基づく仕様。MPS実機検証状態は[進捗](DEVELOPMENT_PROGRESS.md)、機能別の不足は[機能一覧](LANGUAGE_FEATURE_STATUS.md)を参照。

## 基本思想と記法

四則演算のEditorは各BinaryExpressionを括弧で囲み、保存ASTの評価順序を表示します。括弧は表示セルであり、新しい式Conceptではありません。Parameterの既定値と等号はdefaultValueが存在するときだけ表示します。省略時の作成アクションは別途未実装です。

自然な宣言・制御構文、簡潔な関数・データ操作、静的型安全性を備える独立した汎用言語を目指す。実行方式はJava Interpreter。Javaの型体系やAPIをLunetの公開仕様にしない。

以下の構文はMPS Projectional Editorの表示相当で、テキストパーサーの入力仕様ではない（テキストの`.ln`は[TEXT_SYNTAX.md](TEXT_SYNTAX.md)）。保存済みpersistence v9モデルをCLIで実行する。宣言参照は名前ではなくノードidentityで表現する。

## 宣言・型・制御構文

Phase 1確定仕様（2026-11-01）: nullableの直接多重化T??は不正と診断し、実行時にも拒否する。Array<T?>とArray<T>?は有効。配列要素型は不変で、IntとInt?の暗黙結合やArray<Int>→Array<Int?>の昇格はしない。同じT?型の式が実行時に非null値とnullへ評価される配列は許可する。実行時はnullが保持する基底型と非null値を照合し、membershipでも同じ互換性を使用する。Interpreter単独は静的型注釈が消えた値を扱うため、静的型検査より広い組合せを受け入れる場合がある。

推論後もArrayLiteralの要素型が型変数のままなら、Array<T>注釈または型付き使用先を要求する診断を出す。多段別名や可変変数を経由する全ての型推論は保証しない。recordの通常フィールドアクセスは非nullableのRecordTypeまたはClassTypeを要求する。これらの診断は未完成ASTへの必須子欠損診断と分ける。

空配列のfor文脈型は、直接リテラルに加え、注釈なしvalの空配列初期値を直接参照する場合にも適用する。ループ変数注釈をその空配列の要素型に制約するため、同じvalを別の互換性のない文脈で使えば型制約は衝突する（利用箇所ごとの多相化ではない）。var・Parameter・明示注釈・非空初期値・多段別名にはこの特例を適用しない。関数経由の配列型は宣言済みreturnTypeから得る。

recordフィールドの参照・コピー更新の補完は、直接の構築型、変数／Parameterの注釈、関数戻り値のRecordTypeから宣言を確定できる場合、その宣言のフィールドだけを候補とする。注釈なし変数の初期値は1段だけ確認する。for変数の未使用初期値は対象外。型がこの方法で確定できない場合は既存の同File候補を維持するため、全推論型に対する絞り込みではない。候補もリンクも宣言identityを使い、独自のフィールドnameを表示する。

for変数注釈にも外側nullable昇格を適用する。`Int`要素を`Int?`変数へ束縛でき、変数の型は`Int?`を保持する。注釈なしは反復要素型を使用する。直接の空配列リテラルでは要素型を変数注釈から決める。この特例は要素数0に限定する。注釈なしvalの直接参照はPhase 1.4dで対応し、多段別名やvar経由は対象外。空配列をArray<T>?注釈・引数・戻り値で使う場合は、既存の配列型構築と方向付き互換性によってTへ制約する。MPS上の推論確定は確認待ち。

外側1層のnullable代入互換性: 期待型T?へ非nullableのTを渡せる。両方nullableなら全体を等置し、期待型が非nullableなら従来どおり等置する。基底型の暗黙変換やT?からTへの縮小はしない。val／varの型は注釈があれば注釈を保持し、なければ初期値から推論する。この検査を初期化・再代入・位置／名前付き／既定引数・return／式本体・record構築引数・record／classフィールド更新に適用する。名前付き引数は参照先Parameterの型と照合する。for変数注釈はPhase 1.4cで対応。配列要素間の昇格、多重nullableの正規化は含めない。

Elvis `left ?: right`の静的規則: leftがT?ならrightはT、leftが非nullableのTならrightもT。結果はrightの型。rightがnullable型なら診断する（実行時に非nullであっても静的にnullableなら対象）。未知型は確定を待ち、左右欠損はガードする。実行は左を先に評価し、nullのときだけ右を評価する。実行されない右辺の不正をInterpreterが必ず検出するわけではない。NullableTypeは基底型が入力済みなら自身を型とする。TからT?への静的昇格は上記の対応箇所で実装し、for注釈はPhase 1.4cで対応。参照経由の未知要素型などは残る。

RecordType.targetは同じ包含Fileか、そのFileがimportするFile直下のRecordDeclarationを参照する。importしていないFile・入れ子宣言へのリンクは静的診断する。型ノードがまだFileに属さない編集途中や未解決targetはこの規則では保留する。

recordフィールドの参照・コピー更新は、受け手の推論型がRecordTypeに確定した後、target宣言とフィールドの親宣言をidentityで照合する。同名フィールドでも別宣言なら不一致。未入力のreceiver・targetはガードする。コピー更新の受け手は非nullableのRecordTypeに限り、同じフィールドidentityへの重複更新を診断する。更新値型は既存方程式でフィールド型と一致させる。classフィールドアクセスは既存経路を保持し、今回のrecord所属検査から除外する。コピー更新は元の値を変更せず、更新0件も許可する。

配列四則演算では、両辺が直接ArrayLiteralなら外側の要素数を比較し、不一致を静的診断する。空配列も長さ0として扱う。片側がスカラー、変数参照、関数呼び出しの場合にこの規則は長さを推測しない。動的な不一致はInterpreterが検出する。内側の形状推論・長さの定数伝播は未実装。RecordTypeはtargetがある場合に自身を型とする方程式を持ち、欠損時は保留する。これは参照先の所属検査の代替ではない。

```text
val numbers: Array<Int> = [1 2 3]
var counter: Int = 0
fn twice(value: Int): Int => value * 2
val second = numbers[1]
val scaled = (numbers + [4 5 6]) * 2
while counter < 3 { counter = counter + 1 }
for item in numbers { print(item) }
val maybeName: String? = null as String?
val name = maybeName ?: "guest"
```

- 基本スカラーはInt / String / Bool。Intは符号付き32bit、オーバーフローとゼロ除算を拒否し、除算は0方向へ切り捨てる。文字列連結は専用式として実装済み。暗黙の文字列変換はしない。
- valは再代入不可、varのみ代入可能。変数の型注釈は任意。通常のParameterと関数戻り値型は必須。明示SAM型のラムダ実装内では省略でき、契約から推論する。関数はBlock＋returnまたは単一式本体。
- 関数は同じFile直下とimport先File直下を、宣言順非依存で参照する。再帰、位置引数、名前付き引数、既定値に対応する。既定式は省略時だけ、同じ呼び出しの前の引数が見える環境で評価する（呼び出し元の変数は見えない）。通常の関数は呼び出し元のローカルを捕捉しない。
- File / Blockの先行変数、親の先行変数、包含関数の引数が可視。自己・前方変数・別File・子Blockへの参照を拒否し、内側が外側を遮蔽する。重複宣言は診断対象。
- if / else、if式、三項式、条件式を並べるwhen、while / do-while、配列または半開整数範囲を走査するfor、break / continueがある。条件はBool。式の分岐型は現在等置する。
- isは実行時の型判定、asは明示型変換。不変val／Parameterへのisのthen分岐ではSmart Castを行う。一般の暗黙アップキャストは未実装。Genericsは明示型引数付き関数の限定仕様に対応する。
- nullable、型付きnull、Elvisの実行とElvis左右整合規則は実装済み。nullable昇格は主要代入箇所で実装済み。配列要素間の昇格は未実装。

## 配列の型規則（Phase 1.1）

Array<T>は専用の型Concept。通常の配列は不変の列であり、Shapeや矩形性を持つndarrayではない。

| 対象 | 静的規則 | 実行 |
| --- | --- | --- |
| `[e1 e2 ...]` | 新しい型変数Tを作り、各typeof(ei)=T、typeof(literal)=Array<T> | 左から順に評価。同種要素を検査 |
| `[]` | Array<T>。注釈・引数・使用先などの制約からTを決める | 空のArrayValue |
| 明示`Array<T>` | elementTypeがあればtypeof(type)=type。入れ子を保持 | 注釈を値と再帰照合 |
| `a[i]` | typeof(a)=Array<typeof(access)>、typeof(i)=Int | 配列と添字を評価、0基準。負数・範囲外・非配列を拒否 |
| `Int op Int` | 左・右・結果Int | `+ - * /` |
| `-Int` | オペランド・結果Int | 単項マイナス。`-2147483648`の反転はオーバーフローエラー |
| `var x op= Int` | xはInt、結果なし | `+= -= *= /= %=`。xを読んでから右辺を評価する |
| `Array<Int> op Int` | 結果Array<Int> | 各要素と右スカラーで演算 |
| `Array<Int> op Array<Int>` | 結果Array<Int> | 同じ長さの要素同士で演算 |

`Int op Array<Int>`、String/Bool/nullable要素への配列四則演算、入れ子配列の四則演算は対象外。長さはArrayTypeに含めず、長さ不一致は実行時エラー。直接配列リテラル同士の長さ不一致には静的診断もある。

例: `[[1] [2 3]]`はArray<Array<Int>>として扱い、行長の違いを許す。`[[] [1] ["bad"]]`は同種要素の制約に違反する。`val empty: Array<String> = []`は注釈から型を定める。文脈のない空配列にInt/Anyを既定値として割り当てない。未解決のTの最終表示・診断はMPS確認待ち。

MPS規則は型方程式を使用し、未確定型を独自に再帰推論しない。四則演算は左型の外側が確定してから整数／配列を分岐する。欠損した添字・受け手・明示要素型には制約生成のガードを置く。必要な子の欠損自体を正当なプログラムと扱うものではない。

### 配列操作の入力型（Phase 1.2a）

- length: 受け手はArray<T>、結果Int。
- sum / min / max: 受け手はArray<Int>、結果Int。空配列のsumは0、min/maxは実行時エラー。sumのオーバーフローも実行時エラー。
- reversed / distinct: 受け手はArray<T>、結果も同じArray<T>。distinctは最初の出現順を保つ。Boolや入れ子配列も許す。
- sorted: 受け手はArray<Int>またはArray<String>、結果は同じ型。Intは数値順、Stringは既存のJava String.compareToによる順序。Bool・nullable・配列要素は診断対象。

受け手欠損時は方程式生成をガード。sortedは共通Tの外側が確定してから制約を確認する。`[].sorted()`はArray<T>のまま文脈から要素型を決め、Tが未確定なら判定を保留する。明示Array<Bool>の空配列をsortedへ渡すことは静的に拒否する。Interpreterは空配列に実要素がないため、このケースを実行時に必ず拒否するわけではない。

これらの型規則についてユーザーからエラーなしの報告があった。個別の負例診断まで確認済みとは扱わない。for / inの入力型とループ変数推論はPhase 1.2bで追加した（以下参照）。

## IntRangeとfor / in（Phase 1.2b）

`IntRange`は符号付き32bit整数の半開範囲型。`start..<end`の境界はInt、結果型はIntRange。既存RangeValueを使い、列を事前生成しない。start >= endなら反復0回、end自身は含めない。stepは未実装。

```text
val span: IntRange = 1..<4
fn bounds(): IntRange => span
val included = 2 in bounds()
```

IntRangeは変数・引数・戻り値の注釈、配列要素、is/as、nullable基底型として使える。IntやArray<Int>とは異なる型で、四則演算や配列lengthは提供しない。nullableの静的昇格は主要代入箇所で対応し、for注釈はPhase 1.4cで対応。参照経由の未知要素型などは残る。

forの入力はArray<T>またはIntRange。変数型はそれぞれTまたはIntで、任意の明示注釈も等置する。inは右Array<T>なら左T、右IntRangeなら左Intを要求し、結果Bool。変数や関数結果を経由しても推論型から判別する。

for.variableは既存VariableDeclarationを保持する。現在のEditorでは`val item = 0`のような初期値セルも表示されるが、forに含まれるこのvalueは実行時には評価せず、変数型推論にも使用しない。反復対象を親環境で1回評価し、各回の新しい環境へ実宣言identityで要素を束縛する。変数はbody内でのみ可視。既存のbreak/continue・予算管理を維持する。

反復対象・変数・境界・in左右の欠損にはガードを置き、未知の型は具象化を待つ。空反復でも静的に要素型や注釈を制約するため、実行時検査より厳しい場合がある。今回のMPS診断表示は未検証。

## 評価順序とエラー

通常の二項演算は左、右の順。関数の実引数は呼び出し元で評価する。`&&` / `||`は短絡し、if式・三項式・whenは選択した側だけを実行。Elvisは左がnullのときだけ右を評価する。

利用者向けエラーはRuntimeError。return等の内部制御signalとは区別する。全経路returnの静的保証はなく、値なしで関数を終えると実行時エラー。未到達コードの不正が必ず実行時検出されるとは限らない。

`defer { ... }`は到達時に包含Blockへ登録し、退出時に逆順で実行する。後始末は退出時の環境を参照する。例外でも残りの後始末を実行し、既存例外には後始末の例外をsuppressedとして保持。後始末の失敗はreturnより優先する。File直下やdeferから外へ抜ける制御は実行時に拒否する。配置の静的検査は未完成。

Resultは`Success(value)` / `Failure(reason)`と専用match。型引数、汎用パターン、`?`による伝播、例外の自動Result変換は未実装。

## オブジェクトと実行時値

recordはフィールド再代入不可。classはvarフィールドだけ更新可。classの単一継承、interface、abstract class、明示SAM型のラムダを扱い、その引数・戻り値注釈は契約から補える。型宣言・メンバーは実参照identityで解決し、名前文字列だけで契約を満たしたとは扱わない。メンバー所属・継承・override・SAMの多くは実行時検査で、静的検査と補完の絞り込みは未完成。

実行時値はInt / String / Bool / Array / Range / Record / Null / Result / Task / Object / Lambda。Environmentは宣言identityをキーに親環境を持つ。通常ラムダは外側の先行変数を捕捉する。

既定予算は100,000ステップ、評価深度128。設定可能な評価深度は10,000以下で、`.ln`の実行は10,000（保存済みモデルとMPSからの実行は128）。AST包含深度も128を上限とする。後始末も予算を消費する。

## 非同期処理

`async expression`はTaskを返す。4ワーカー、実行あたり最大32タスク、タスク内asyncは禁止。開始時の変数環境と可変オブジェクト／ラムダ捕捉環境をスナップショット化し、タスクから呼び出し元へ書込みを戻さない。Taskハンドルは共有する。

`await task as T`は結果を待ち、明示Tを実行時照合。Task<T>は未実装。`cancel task`は協調的停止要求で、次の評価ステップで観測する。defer中は停止要求を一時的に無視するが、実行予算は維持する。完了との競合、ホスト側待機の強制中断には対応しない。

taskScopeはyieldまたは退出時に子タスクを回収し、失敗時には残りへ停止要求。File終了時にも回収し、未観測失敗を報告する。開始順に待つため即時失敗検知は保証しない。出力は行単位で直列化し、タスク間の順序は保証しない。詳細はREADMEの非同期仕様を参照。

## 標準ライブラリ・モジュール・互換性

print / assert、文字列加工、配列集約・reverse / distinct / sorted等は既存の組み込みConceptとInterpreter処理として実装されている。標準ライブラリ向けのcallable抽象は`NativeFunctionDeclaration`（`native fn max(a: Int, b: Int): Int = "math.max"`）で、実行側の`NativeLibrary`に明示登録した関数だけを呼べる（reflectionは使わない）。標準関数は`math.max／min／clamp／pow／gcd／isqrt`、`string.reverse／padStart／isDigits／toInt／count／words／lines`、`array.sum／max／min／mean／indexOf／take／drop／rangeOf`（`Array<Int>`）、`random.next／between／shuffle`（シード引数による決定的な関数）、`time.isLeapYear／daysInMonth／dayOfWeek／daysBetween`（暦計算のみ）。関数は`::name`で関数値として参照できる（genericと既定引数付きは不可）。メソッドは`::receiver.method`で、レシーバを一度評価して束縛した関数値にできる（仮想ディスパッチ、レシーバのクラス型引数を置換した署名、ラムダのレシーバも可。nullableレシーバと既定引数付きは不可）。genericメソッドは`::receiver.method<Int>`のように型引数を明示するか、期待する関数型から推論して参照する。`::Type.method`はレシーバを先頭の引数に取る関数値になる。`::receiver?.method`はnullなレシーバに対してnull（nullable関数型）になる。パッケージ配布基盤は未実装。今後の公開APIはLunet固有の型・関数として定義する。

モジュールの単位はFile。`import other`（Fileの先頭の文）で、同じモデル内の別Fileの直下の関数・record・class・interfaceを使える。importは推移せず、循環を許し、import先の文は実行しない。変数は公開しない。import先の宣言が使う定義元の直下の`val`だけは、最初に1回計算する（`var`は使えない）。見える名前の重複は診断する（詳細は[MODULES_DESIGN.md](MODULES_DESIGN.md)）。別モデルのimport、Package / Namespace、export / public / internal / private、定数の公開と初期化順序は未実装。MPSの物理モデルやJava packageをLunetのモジュールと同一視しない。Phase 10で宣言identity・可視性・初期化失敗の扱いを設計し、Phase 12のローダー・パッケージ基盤はそれを再利用する。

既存の単一File実行・Sandbox統合mainを維持する。SavedModelはローカル実参照を復元する限定ローダーで、live SNode Adapter / Run Configuration / テキストREPLは未実装。将来のMPS接続は管理されたread action内でidentityを維持したNodeスナップショットを作る。

Java/Kotlin相互運用・Java Reflectionの直接公開・JavaソースやJVMバイトコード生成・他言語ABI/FFIを現段階の目標にしない。内部実装でJava標準ライブラリを使うことは許容する。`.ln`を速く実行するための内部処理としてJVMのクラスを作るが（[命令列とVM](BYTECODE.md)）、Javaから使うための出力ではない。

## Phase 2で追加した現行仕様

### AnyとAny?

Anyは全ての非null値を受ける。Any?はnullも受ける。宣言、引数、戻り値など既存の方向付き代入互換性に適用し、AnyからIntなどへの暗黙縮小は認めない。使用前にisによるSmart Castまたは明示asが必要。Any自体には演算・メンバーを追加しない。

配列型は不変のまま。`val a: Any = 1`と`val b: Any = "text"`から作る`[a b]`はArray<Any>である。異種リテラルからの自動共通上位型探索や、Array<Int>からArray<Any>への暗黙変換は未実装。実行時のAny要素認識は変数注釈、既知の関数／メソッド戻り値、明示cast、field型、SAM引数型などの限定的な注釈由来を使う。

### Smart Castの範囲

`if value is Int { ... }`のthen内で、valueが不変valまたはParameterを指す場合、同じ宣言への参照型をIntへ絞る。内側のブロックでも有効で、最も近い適用可能な条件を優先する。同名でも宣言identityが異なれば適用しない。否定は真偽の事実を反転し、elseでは条件が偽の事実を使う。ANDが真なら両辺、ORが偽なら両辺の事実を利用する。&&右辺は左辺が真、||右辺は左辺が偽の文脈で検査する。同じBlockの先行ifについて、thenの最後の直接Statementがreturnなら条件が偽、elseの最後がreturnなら真の事実を後続へ伝播する。落下する枝・後続のifからは伝播しない。枝の終了判定は、末尾がreturnのほか、末尾のelse付きif／whenの全経路がreturnで終わる場合も含む。whenの枝の本体ではその条件が真、後続の枝とelseでは先行条件が偽となる。同じFile内で一度も代入されないvarもvalと同様に扱う。先行whenからの伝播、代入位置を考慮するvarのフロー解析は未実装。実行時の型引数推論も同じ条件事実を使う。

### 安全フィールドアクセス

`receiver?.field`はrecordとclassに対応する。receiverを一度評価し、nullならfield型を基底型とするnullを返す。非nullなら同一宣言に所属するfieldを読む。結果はfieldがTならT?、既にT?ならT?で、多重nullableにしない。受け手の基底RecordType／ClassTypeとfieldの所属identityを静的・実行時に検査する。classは祖先のfieldも認め、同名でも無関係な宣言のfieldを拒否する。静的検査と補完の継承走査は訪問済み宣言を記録し、循環時に停止する。型注釈・構築式・cast・型付きnull等からClassTypeが分かる場合は祖先を含むfield候補へ絞る。任意の式に対する型推論ベースの補完は未実装。関数値は後述のSafeFunctionValueCallで扱う。安全メソッド呼出しは次項のSafeMethodCallで扱う。

### null合体代入

`target ??= value`のtargetはmutableなnullable変数への参照。左側が非nullなら右辺を評価せず、nullのときだけ一度評価して代入する。右辺は非nullableの基底型に適合しなければならない。Any?では任意の非null値を許可する。val、非nullable変数、nullable右辺は不正。添字への??=は未実装。

classのvarフィールドには`receiver.field ??= value`（NullCoalescingFieldAssignment）を使う。receiverは非nullのclassで一度だけ評価し、フィールドは祖先を含めて宣言identityで所属を検査する。フィールドは可変かつnullableが必須。現在値が非nullなら右辺を評価せず、nullのときだけ非nullの値を一度評価して代入する。

### SAM文脈型推論

LambdaExpressionのInterfaceTypeは引き続き明示する。そのFunctionalInterfaceDeclarationの単一抽象メソッドから、実装Parameterの省略された型と省略された戻り値型を補う。実装の引数数を一致させ、明示した型は契約と等置する。既定引数は許可しない。省略戻り値型は式本体と最寄りラムダのBlock returnを検査し、nullable昇格とAnyの互換性を適用する。ネストした別関数のreturnを外側ラムダへ関連付けない。

構造上のtypeAnnotation／returnTypeは任意だが、通常の関数・メソッド・契約宣言では省略を診断する。既存型セルを使用するため、省略表示と作成UIの改善は別作業。実行時も契約の型を検査し、Parameter identityとlexical captureを維持する。独立FunctionTypeは後述の別Conceptで扱う。SAM型自体は引き続き明示する。Genericsの現行範囲は次節を参照。

## 明示型引数付き関数Generics（Phase 2.5a／2.5b）

```text
fn identity<T>(value: T): T => value
val number = identity<Int>(42)
val word = identity<String>("Lunet")
fn forward<U>(value: U): U => identity<U>(value)
```

TypeParameterは関数直下の独自nameを持つ宣言。TypeParameterTypeは宣言への必須実参照を持ち、最寄りの通常関数のtypeParametersがscopeに入る。LambdaBodyは型パラメータを宣言せず、包含する通常関数の型スコープを引き継ぐ。別関数の同名Tは別の型であり、名前文字列で照合しない。重複名・空名を診断する。関数はFile直下に限る。

GenericFunctionCallはFunctionDeclarationへの必須参照と、typeArguments／argumentsのリストを持つ。対象は同じFile直下に限り、前方参照・再帰を許す。型引数・値引数の個数を照合し、不一致時にリスト範囲外へアクセスしない。型引数を省略したGenericFunctionCallと通常FunctionCallは値引数から推論する。型引数を省略した通常のFunctionCallは名前付き引数に対応する。型引数の明示・省略のどちらでも名前付き引数と既定引数を使える。値の引数で決まらない型引数は、型注釈のある変数、return文、式本体の戻り型、代入先の型注釈、型引数を持たない関数の引数型から推論する。

静的な照合は、引数・戻り値のArray／Nullable／FunctionTypeの全子構造をたどり、葉がTypeParameterTypeなら、そのtargetの宣言位置に対応する実型引数を使用して外側の型構造を組み直す。それ以外の具体型は既存の方向付き互換性を使う。呼出し型は置換後の戻り値型。宣言のTや元モデルを呼出しごとに書き換えず、異なる呼出しを干渉させない。

実行時は型引数を呼出し元の型環境で解決し、宣言identityから具体型への新しい不変対応表を作る。位置引数を呼出し元で順に評価して検査・束縛し、関数の値環境はglobalsを親とする。型引数は式ではなく、副作用を評価しない。return／式本体の値を具体的な戻り値型で検査する。再帰・転送ごとに型対応表は独立し、既存のステップ・深度制限を維持する。

型境界のないTにはInt?やArray<Int>なども指定できる。従ってTは非nullとは限らず、TからAnyへの無条件昇格は拒否し、Any?への受入れを許す。演算やメンバーがTで使えると仮定しない。

Tは関数署名・明示型引数・ローカルval/var注釈・is/as・型付きnull・FunctionLambdaの型指定で使用でき、ArrayType／NullableType／FunctionTypeを組み合わせられる。generic class／record／methodと宣言側varianceは未実装。型パラメータは名前ではなく宣言identityで照合する。

```text
fn arrayEcho<T>(value: Array<T>): Array<T> => value
fn arrayForward<T>(value: Array<T>): Array<T> => identity<Array<T>>(value)
fn maybeEcho<T>(value: T?): T? => value
val values = arrayEcho<Int>([4 5])
val missing = maybeEcho<Int?>(null as Int?)
```

T?へInt?を代入した結果はInt?とする。置換時に追加されるnullableを正規化する規則であり、ソースに直接書いたInt??やT??を認めるものではない。Array<T?>、Array<T>?、Array<Array<T>>の構造・配列の不変性を維持する。

型引数の転送でも複合型を解決する。Runtimeは変更されたラッパーだけを不変ノードとして作り、元モデルやRecordType等の参照先identityを変えない。型置換の深度は128未満に制限し、欠損型・過剰な入れ子・未解決参照をRuntimeErrorとして拒否する。静的規則は包含構造に沿う反復処理であり、型推論の再帰呼出しを追加しない。

Editorは型パラメータ／型引数リストと宣言名参照を持つ。型パラメータが空の関数では山括弧を隠すが、空リストの編集セルは残す。実際の作成・編集・補完操作はMPS確認待ち。

## generic record（段階1a、実行のみ）

`record Box<T>(value: T)`を`Box<Int>(1)`のように型引数を明示して構築する。型引数の個数と境界は値引数の評価前に検査する。`Box<Int>`と`Box<String>`は別の型で不変。型引数なしの`Box`は拒否する。メソッドとinterface実装を持つgeneric recordは未対応。MPSの型規則は未実装。

## generic class（段階2a、実行のみ）

`class Cell<T>(var current: T)`を`Cell<Int>(1)`で構築する。型引数は不変。 recordも`Box(1)`のように型引数を省略でき、コンストラクタ引数から推論する（継承するclassは明示）。

generic interface: `interface Source<E>`を`implements [Source<Int>]`や`implements [Source<X>]`で実装する。generic classもinterfaceを実装できる。契約の署名は型引数を置換して照合し、型引数は不変。同じinterfaceを異なる型引数で重ねて実装するとエラー。generic fun interface（`fun interface Mapper<T, R>`）はラムダ式の`type`に型引数を書いて使う（`Mapper<Int, Int>`）。ラムダは書かれた型引数を保持し、署名・引数型を置換して照合する。generic recordもメソッドとinterface実装を持てる（record値の型引数で置換して照合する）。MPSの型規則はinterfaceメソッドの呼出し／安全呼出しの型置換、classからinterfaceへの部分型、型引数の個数・境界の診断を扱う。recordを受け手にしたgeneric interfaceのメソッド呼出しの型置換と、`Source<Y>`を引数に取るgeneric関数のMPSでの型引数推論は未対応。

genericメソッド（実行のみ）: `fn pick<U>(other: U): U`を`receiver.pick(x)`または`receiver.pick<String>(x)`で呼ぶ。classの`T`と併用できる。abstract、override、interfaceの抽象メソッドはgenericにできない。MPSの型規則は型引数の推論・明示指定と個数の診断を扱い、境界は実行時に検査する。

宣言側variance（実行のみ）: `interface Source<out E>`、`class Sink<in C>`。outは出力位置（戻り値・不変フィールド・親型）、inは入力位置（引数）だけで使える。varフィールドの型と配列の要素は不変位置、関数型の引数位置では向きが反転し、入れ子のgeneric型は内側の型パラメータのvarianceに従う。`Box<Int>`は`Box<out T>`なら`Box<Any>`に代入でき、`in`なら逆向きになる。MPSの型規則は未対応で、MPS上では不変として扱われる。

継承（段階2d、実行のみ）: `extends Cell<Int>`のように型引数を固定するか、子の型引数を`extends Cell<V>`のように渡す。親の型引数の個数と境界を検査し、フィールド、メソッドの引数・戻り値、override署名は型引数を置換して照合する。親の型への代入・`is`・型引数推論は、置換後の型引数が一致する場合だけ認める（不変）。MPSの型規則も祖先の型引数を置換し、親の型への部分型を置換後の型で判定する（段階2e）。継承するgeneric classの構築引数は、MPSでは検査せず実行時に検査する。

## 文字列・配列の操作（repeat／split／join）

`"ab".repeat(3)`は`"ababab"`、`"a,b".split(",")`は`["a", "b"]`（区切りは空文字不可）、`["a", "b"].join("-")`は`"a-b"`（要素はString）。結果が100万文字を超えるとエラー。

## 配列の高階操作

`xs.map({ x => ... })`は各要素を変換した新しい配列、`xs.filter({ x => ... })`は条件がtrueの要素だけの新しい配列を返す。ラムダは引数1つで、型は要素型から推論する。filterの結果はBoolが必要。`xs.any(p)`／`xs.all(p)`はBool、`xs.find(p)`は最初に一致した要素か`null`（T?）を返し、結果が決まった時点で打ち切る。`xs.fold(初期値, f)`は`(累積値, 要素)`を受ける関数を順に適用し、結果は初期値の型。

## 文字列テンプレート

`$"Hello, ${name}!"`のように、文字部分と式を順に並べてStringを作る。式の値はprintと同じ表示形式へ変換する。エスケープ構文や書式指定はない。

## 型パラメータの上限境界（Phase 2.6a／2.6b）

```text
fn asAny<T: Any>(value: T): Any => value
fn increment<T: Int>(value: T): Int => value + 1
fn identity<T: Int?>(value: T): T => value
fn bounded<T: Base>(value: T): T => value
```

TypeParameter.upperBoundは任意のType子。省略時はAny?と同じ許容範囲を持つ。具体型、Array、nullable型、FunctionType、record／class／interfaceの閉じた型を指定できる。別の型パラメータを含む境界と複数境界は未対応。依存境界は診断し、部分型規則でも上位型として返さない。

実型引数を値の型ではなく宣言された型で判定する。T: AnyにInt?を指定して値1を渡しても不正。Array<Int?>は配列自体が非nullableなので適合する。T: Int?にはIntとInt?を許す。配列型引数は不変で、Array<Int>をArray<Any>境界へ適合させない。

classは自身・祖先class・実装interface、recordは自身・実装interfaceの境界へ適合する。classの祖先が実装するinterfaceも含む。名義型は宣言identityを照合する。型名の一致だけで適合とはしない。

型パラメータ自体のidentityを保持し、境界へ書き換えない。MPSの部分型規則でTから上限境界、classから親class／interface、recordからinterfaceを返す。スカラー加算等のInt制約、宣言初期値、関数の引数／戻り値の方向付き照合に部分型制約を用いる。型の構築とSAM署名の一致は等式を維持する。非nullable境界のTはAnyへの受渡しと??=の右辺で非nullと扱う。

別の型パラメータUを転送する場合、Uの境界が呼出し先の境界を保証する必要がある。たまたまその呼出しでIntに具体化された無境界Uを、T: Intへ渡すことは許可しない。Array<U>をAny境界へ渡す場合は要素Uのnullable性を制限しない。

Interpreterは実型引数と境界を検査してから値引数を評価する。境界違反時には値引数の副作用を実行しない。型関係はTypeRelations、型束縛はTypeArgumentsへ分離し、元ASTと宣言identityを保持する。欠損型・未解決型・不正な名義型参照・過剰な型の入れ子を拒否する。

nullableの内部では基底型の部分型関係を伝播する。T: IntのT?はInt?に適合する。型付きnullの基底型も同じ方向で検査する。配列境界Tの添字と、関数型境界Tの呼出しを扱う。record／class境界の受け手は、フィールド参照・コピー更新・安全フィールドアクセスの型規則とフィールド／メソッド補完で境界のメンバーを利用できる。依存境界・複数境界は未対応。境界への適合判定と、境界が保証する全操作の利用は区別する。

Editorは既存の境界Typeセルを再利用する。省略時のコロン非表示と空編集セルは維持。今回のMPS Make／Check Model・作成・削除・補完操作は未検証。

## 値引数からの型引数推論（Phase 2.7〜2.9）

```text
fn identity<T>(value: T): T => value
val number = identity(42)
val word = identity("Lunet")
fn mapValue<T, U>(value: T, transform: (T) -> U): U => transform(value)
val copied = mapValue(25, { (item) => item })
val mapped = mapValue(25, { (item) => "function inference" })
```

上記はProjectional Editorの構造を示す表記例であり、テキストパーサーは提供しない。
空の型引数リストは推論を意味し、一部だけの明示型引数指定は認めない。MPSは呼出しごとのfresh型変数を作る。Runtimeは値を評価する前に式の宣言型を走査し、型引数を独立したidentity対応表へ束縛する。Anyやnullableの注釈を、その時の実行値に応じて狭めない。

Array／Nullable／FunctionTypeを再帰的に照合する。同じTから異なる型が得られる場合は曖昧な共通上位型を自動選択せず、矛盾として拒否する。未確定の空配列や戻り値だけに現れるTからは推論できず、明示型引数を要求する。推論した型にも宣言上の境界検査を行う。

ラムダ以外の値引数から先に型制約を集める。入力型を省略した式ラムダは、既知になった入力型を期待型として補い、その式の結果型から残る型引数を決める。値引数の記述順で推論可否を変えず、実際の値評価は従来どおり左から一度ずつ行う。入力型が決まらない場合は注釈または明示型引数が必要。generic呼出しのBlockラムダには戻り値注釈を付ける。名前付き引数は型引数を省略した通常のFunctionCallで利用できる（その位置の型注釈省略ラムダは不可）。戻り値の期待型だけを使う推論、既定引数、共通上位型探索は未対応。

## 独立関数型・関数値（Phase 2.9）

FunctionTypeはparameterTypesのリストと必須returnTypeを持ち、`(Int, String) -> Bool`のように表示する。FunctionLambdaExpressionは任意のFunctionTypeと必須LambdaBody、FunctionValueCallは関数を表す式と位置引数を持つ。SAMラムダとは別のConceptで、既存のInterfaceTypeを置換しない。

```text
val increment: (Int) -> Int = { (x) => x + 1 }
val answer = increment(41)
val captured = 40
val closure = { () => captured }
val result = closure()
```

型の期待値は、明示lambda型、変数注釈、呼出しの引数型、return／式本体の宣言戻り値型から得る。省略されたlambda引数型を期待型から補う。注釈付き引数と式結果から独立した関数型も推論する。期待型も注釈もない引数は拒否する。Block本体の戻り値型は注釈か期待型が必要で、全経路returnを保証せず、戻らず終了したらRuntimeErrorとする。

関数型の入力は反変、出力は共変。`(Any) -> Int`は`(Int) -> Any`へ代入できる。逆方向は不正。引数個数は一致させる。Array<FunctionType>の要素型は従来どおり不変で、配列を関数型の部分型関係だけで共変化しない。generic宣言のin/out varianceは別の未実装項目。

呼出しは関数式を一度評価し、位置引数を左から一度ずつ評価する。呼出し側の宣言署名と実装署名の両方を照合し、戻り値も両方へ適合させる。関数値は定義位置の環境を捕捉し、呼出し元の同名変数を動的に捕捉しない。非同期用の環境snapshotでも関数値と捕捉環境のidentity関係を保つ。型推論は元ASTへ型注釈を書き戻さない。

今回のConcept／Editor／静的規則はコード追加済み。Javaテストと保存Sandbox実行を確認したが、MPS Make／Check ModelとEditor作成操作は未実施。

## nullable関数値の安全呼出し（Phase 2.10a）

`callback?(value)`はSafeFunctionValueCallを使用する。function子はFunctionTypeまたはそのnullable型、arguments子は位置引数のリスト。通常のFunctionValueCallはnullable受け手を引き続き拒否する。

受け手を一度だけ評価する。nullなら引数式と関数本体を評価せず、宣言上の結果型を持つnullを返す。非nullなら左から順に引数を一度ずつ評価し、通常の関数値呼出しと同じ署名検査・lexical captureを使う。結果型はRならR?、R?ならR?で、多重nullableを作らない。非nullable関数値にも安全呼出しを許すが、静的な結果型は常にnullableとする。

静的にはnullになり得るかどうかにかかわらず、引数の個数・型を検査する。null受け手の実行では引数を走査・評価しないため、Interpreterだけで未実行引数の不正をすべて検出するとは保証しない。ラムダ引数の省略型は受け手の関数署名から補う。generic推論へ結果を渡す場合、実際に非nullが返っても宣言上のnullable結果型を維持する。

`?(`は関数値の安全呼出し専用の表記である。型位置の`T?`、安全フィールドアクセス`?.`、Elvis、将来のResultエラー伝播とはConceptで区別する。新しい名前付き関数やJava APIは公開しない。MPS Make／Check Model／Editor操作は未検証。

## 安全メソッド呼出しと配列型境界（Phase 2.13）

`receiver?.method(args)`はSafeMethodCallで表現する。受け手を一度だけ評価し、nullの場合は引数・メソッド本体を評価しない。戻り値型TはT?となり、既にnullableなら重ねない。classとその祖先、recordの実装interface、interface自身の契約メソッドを宣言identityで検査する。非nullの場合は既存のoverride dispatchを利用する。無関係な同名メソッドは拒否する。引数は位置対応で型検査し、構造的ラムダへ期待型を渡す。名前付き・既定メソッド引数は未対応。補完候補は、受け手の明示型（型パラメータは上限境界）が分かる場合にそのclass・record・interfaceと継承元のメソッドへ限定し、分からない場合は同Fileの候補を表示する。

`T : Array<Int>`など閉じた配列上限境界を持つ型パラメータは、配列の添字・length・集約・reverse・distinct・sorted・算術・for・inで上限の要素型を利用する。Int専用演算、sortedのInt/String制約、配列の不変性、実行時の境界／長さ検査は維持する。

依存境界と複数境界: 上限境界は`T: Cmp<T>`や`B: Array<A>`のように同じ宣言の型パラメータを含められる（型パラメータそのものは不可）。`T: A & B`は`A`と`B`の両方を満たす型引数だけを許す（部分はclass／record／interface型）。Editorでは境界の位置で`&`を入力して作る。

Smart Castの対象: 不変のval／Parameterと、ローカルのvarの条件事実（`is`、`!`、`&&`、`||`）が、if・when・while・短絡式の本体と、return／break／continueで抜ける先行if・whenの後続文に伝わる。varは、事実の有効範囲に代入やラムダ越えがある場合は絞り込まない。実行側（`.ln`と保存済みモデルの実行）は、確認してから使うまでに代入が挟まらないvarも絞り込む（[テキスト構文](TEXT_SYNTAX.md)の「文」）。

null検査: `x == null`／`x != null`はBoolを返す（オペランドはnullableか型パラメータ）。`x != null`が真、または`x == null`が偽の経路では、`x`はnullableを外した型として扱われる（Smart Castと同じ経路・制限）。

nullable同士の比較: `==`／`!=`は同じ型（Int／String／Bool）のnullable値も比較でき、両方nullなら等しい。順序比較は非nullのIntだけ。`a?.b != null`、`a?.b == リテラル`、`a?.b is T`（Tは非nullable）は、`?.`連鎖の先頭の変数を非nullに絞る。変数から始まる不変フィールドの経路（`a.b`）も同じ条件で絞り込む（`this`から始まる経路も同じ。`var`フィールドは対象外）。`==`／`!=`は同じrecord型の値をフィールドの値で、classのインスタンスを同一性で比較する。

## enumとmatch

`enum Name { A B }`はFile直下の列挙型。値は`Name.A`。`match subject as T { A => expr ... else => expr }`は値を返す式で、結果型を明示する。`else`がなければ全列挙子の分岐が必要。不足、重複、別のenumの列挙子は診断し、実行時も拒否する。列挙子は不変のフィールドを持てる（`Circle(radius: Int)`、値は`Shape.Circle(5)`）。`match`の分岐は`Circle(r: Int) => ...`のようにフィールド順の束縛で値を取り出し、束縛はその分岐内だけで有効。同じenumどうしの`==`／`!=`は列挙子とフィールドを比較し、順序比較はできない。enumは型パラメータを持てる（`enum Option<T> { Some(value: T) None() }`、値は`Option<Int>.Some(5)`）。型引数は明示し、不変で、束縛の型は置換後の型を書く。

## ResultとTry

`Result<T, E>`は値の型とエラーの型を持つ（引数なしの`Result`も使える）。`Success(x)`と`Failure(e)`は、決まらない側が`Nothing`のResultになる。`expr?`は成功なら値を取り出し、失敗なら包含する関数からそのResultを返す。`?`は戻り値がResultの関数の中でだけ使え、失敗の型は関数のエラー型に適合する必要がある。型引数のある`Result`には`map`／`mapError`／`flatMap`／`unwrapOr`があり、対象にならない側はそのまま通る。`unwrapOr`の代替値は失敗のときだけ評価する。
