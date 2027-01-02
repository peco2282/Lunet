# Lunet 継続開発の再開点

更新日: 2027-01-02。コード実装、Java検証、MPS実機確認を分離する。

## 実際のプログラムを流して見つけた不足（2027-01-02、`native-c`ブランチ）

- 銀行の帳簿、行列の計算、文章の処理、generic の木、ライフゲーム、JSONと日時の往復の6本を書いて流し、インタプリタと`--native`の出力が同じことを確かめたうえで、書けなかったところを直した。
- 行列とベクトルの`dot`: `m.dot(v)`（行ごとの内積）と`v.dot(m)`（列ごとの内積）がベクトルを返す。検査では引数の型を先に調べて形を決め、`node.operator`に`dot` `matmul` `matvec` `vecmat`のどれかを置く。Cの`site_matvec`／`site_vecmat`を加え、命令列の実行の表にも足した。引数が配列のリテラルなら、前は要素ごとの誤り（`Array element must be Int`）だったものが、`Argument of dot must be …`になる。
- 入れ子のパターンの中のフィールドのない場合: `Node(Leaf, _, Leaf)`の`Leaf`は束縛でなく場合になる。構文解析の前に`enum`の本体を見て、フィールドのない場合の名前を集め（import したファイルのものも）、その名前だけをこう読む。フィールドのある場合の名前は束縛のまま。`tests/conformance/patterns-1.ln`の`Some(Dot)`は、これまで何でも受ける束縛として通っていた。
- 期待する型が`fun interface`ならラムダをそのまま書ける（`xs.keep { it > 1 }`、`twice(() => "y")`、`val p: Pred<String> = { … }`）。検査の`functionLambda`で、期待する型（generic の推論が持つ期待も含む）が`fun interface`なら`LambdaExpression`に作り替えて`interfaceLambda`で調べる。`Pred<Int> { … }`と`function<…> { … }`の中は`{ it }`と`{ x => … }`でもよくなり、メソッドに引数がなく`it`を使わなければ引数なしの実装になる。
- `docs/LIBRARY.md`に`json.ln` `time.ln` `regex.ln`を加え、`private val`を載せず、メソッドとフィールドの引数の既定値を`= …`と出すようにした。
- 検証: `tests/conformance/shapes-1.ln` `patterns-2.ln` `lambdas-1.ln`を加え、文言の変わった3件を書き直して全件成功。3段目の自己コンパイルは同じ。Java版も同じように直した（下の項目の検証を参照）。

## `Int`を64ビットにして`Long`を廃止（2027-01-02、`native-c`ブランチ）

- `Int`は64ビットの符号つき整数になった。リテラルは9223372036854775807まで（16進は16桁で先頭7まで、2進は63桁まで）。桁あふれの検査はそのまま。`Long`型、`L`つきのリテラル、`toLong()`などはなくなり、`time.epochMillis()`は`Int`を返す。
- 実装: C実行時の`Int`は63ビットに収まればタグつきの即値、収まらなければ`Long`構造体に箱入り（`is_int`と`unbox`が両方を扱う）。`Array<Int>`は`int64_t[]`。命令列には32ビットに収まらない数のための`LCONST`（下位・上位の32ビット）を加え、Cへの変換は`int64_t`を使う。命令列の実行では`Int`のレジスタも64ビット。
- 作り直し: 古い`bin/lunet`（32ビット）で新しいコンパイラのソースをCにするとき、実行時は古い`runtime/lunet.c`を使い（`Int`の幅が違うため）、できた1段目で新しい実行時とつないで2段目を作った。`bootstrap/lunet.c`は新しくした。
- Java版も`IntValue`を`long`に、`Array<Int>`を`long[]`にした。保存済みMPSモデルの実行も64ビットになる。
- 検証: `tests/samples/wide.ln`（`long.ln`の代わり）と`tests/conformance/wide-1.ln`を加え、32ビットの上限を使っていた保存結果は64ビットの値に書き直した（2115件すべて成功）。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功。速さは`Int`のループが32ビットのときと同じで（2,000万回で約130ms）、箱入りだった`Long`の5倍速くなった。

## `Long`の配列のまとめた計算（2027-01-02、`native-c`ブランチ）

- `Array<Long>`で、要素ごとの`+ - * / %`と比較、単項の`-`、`sum` `min` `max` `product` `cumsum` `argmax` `argmin`、`toDouble()`、`abs()`ができるようにした。形の違う配列の補完も`Int`と同じ。`mean`などの統計、軸の指定、`**`は`Int`と`Double`だけのまま。
- 実装: `Long`の配列は箱に入った値の配列のままで、実行時の`scalar_operation`（要素ごと）、`aggregate`／`site_product`／`site_cumsum`／`site_number`に`Long`の分岐を加え、`sum min max`は`rt_longsSum`などの関数にした。Java版も同じ。速さは`Int`の配列より落ちる（`long[]`で持つのは後の課題）。
- 検証: `tests/samples/long.ln`に18件足し、Lunet版・Java版（構文木、命令列）・Cへの変換で同じ結果。誤りの文言「needs an array of Int, Long or Double」に合わせて保存結果14件とJavaのテストを直した。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功。

## 日付と時刻、正規表現（2027-01-02、`native-c`ブランチ）

- `stdlib/time.ln`: `DateTime`（年月日、時分秒、ミリ秒、UTCからのずれ）。`now()` `utcNow()` `fromMillis` `dateTimeOf` `parseDateTime`、`plus…`、`format`、`toString`（ISO 8601）など（[使い方](TEXT_SYNTAX.md#日付と時刻)）。暦の計算はLunetで書き、`native fn`は`time.epochMillis(): Long`と`time.zoneOffset(): Int`の2つだけ（C、Java版に加えた）。
- `stdlib/regex.ln`: 後戻りの正規表現をLunetで書いた（[使い方](TEXT_SYNTAX.md#正規表現)）。どの実行方式でも同じ結果になり、Cにも Java にも別の実装は要らない。速さは要るようになったら考える。
- 検証: `tests/samples/time.ln`（決まった瞬間の変換と書式。`now()`は年だけ）、`tests/samples/regex.ln`（40件ほど）。どちらもLunet版とJava版（構文木、命令列）で同じ出力。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功（壊したソースで、場合の重複と引数の数の誤りの順がJava版と違ったので、Java版をそろえて流し直した）。

## `match`の入れ子のパターン（2027-01-02、`native-c`ブランチ）

- 場合の中の値をその場で分けられるようにした: `Some(Circle(r)) => …`、`Node(Leaf(a), Node(_, Leaf(c))) => …`。`_`は使わない値。generic な enum の入れ子（`Some(Some(n))`）も同じ。
- 同じ場合を分けて書けるので、「Duplicate case」は、すべての値を受ける場合（名前と`_`だけ）の後に同じ場合を書いたときだけになった。実行は上から順に、最初に合うものを選ぶ。
- 網羅性は、行列を先頭の列の場合ごとに分けて調べる（入れ子の場合を展開し、名前と`_`はすべて受ける）。足りない場合の名前を伝える。入れ子にできるのは enum の値だけで、`Result`の中の入れ子は断る。
- 実装: 構文木では場合の`Bindings`に`Parameter`のほか`EnumCase`が入る。命令列では、場合の`TAG`を調べた後、入れ子の値の`TAG`も調べて、合わなければ次の場合へ飛ぶ。Java版（構文木、命令列）も同じ。
- 検証: `tests/conformance/patterns-1.ln`（9件）がLunet版とJava版で一致。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功（保存済みモデルの実行では、入れ子のない`match`の網羅性を実行時に調べる振る舞いを残した）。

## 64ビットの整数 `Long`（2027-01-02、`native-c`ブランチ）

- 型`Long`と、`5_000_000_000L`のリテラル（10進だけ。16進・2進は不可）を加えた。`Long`どうしの`+ - * / %`、比較、単項の`-`ができ、桁あふれとゼロ除算はエラー。`**`と配列のまとめた計算は使えない。
- `Long`を求めているところの整数のリテラル（`val n: Long = 7`、`a + 1`、`a > 1`、引数、`+=`）は`Long`になる。ほかの変換は明示する: `n.toLong()`（`Int`と`Double`から）、`toInt()`（収まらなければエラー）、`toDouble()`、`abs()`、`sign()`、`"…".toLong()`と`toLongOrNull()`。
- 実装: 命令列では`Long`は箱に入った値（レジスタの種類`R`）で、計算は`rt_combine`／`rt_elementwise`が`T_LONG`どうしのときに64ビットで行う。リテラルは`rt_longOf(文字列)`で作る。新しい命令はない。実行時の関数`longOf longToInt longToDouble longAbs longSign intToLong doubleToLong`と、組み込みの操作`toLong` `toLongOrNull`を加えた（命令列の版が変わる）。辞書のキー、並べ替え、等値比較、`is Long`、JSONの`long()`／`jsonLong`に対応。
- Java版も同じ規則にした（`LongValue`）。`tests/samples/long.ln`と`tests/conformance/long-1.ln`が、Lunet版・Java版（構文木、命令列、JVM）・Cへの変換で同じ結果になる。
- 検証: `tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功（Java側の比較のテストには、Longのリテラルの例を足した）。

## デバッガとプロファイラ（2027-01-02、`native-c`ブランチ）

- `lunet --profile a.ln`は、実行の後に、行ごとの時間と回数、関数ごとの時間と呼び出し回数の表を標準エラーに出す。`lunet --debug a.ln`は、最初の文の前で止まり、`b 行`、`c`、`s`、`n`、`f`、`p [変数]`、`bt`、`l`、`q`の命令で動かす（[説明](DEBUG.md)）。
- 仕組み: 命令`MARK 行`を加え、`--profile`と`--debug`のときだけコンパイラが文の始まりに置く。ふつうの実行の命令列は変わらない。`--debug`では、文ごとに見える変数（名前、種類、レジスタ、セルか）を`Code.marks`に記録し、命令列のファイルに書く。`machine.c`が`MARK`で時間を数えるか、止まって標準入力から命令を読む。関数の名前とファイルも命令列に入れた（命令列の版が変わる）。
- `File`のノードに`path`（読んだ場所）を持たせ、`Code.path`を通して命令列に書く。誤りの表示に使う名前（`Code.file`、`File.value`）はこれまで通り。
- `tests/CompilerRuntimeTest.java`は、Java版にない`MARK`を比較の対象から外す。Java版には付けない。
- 検証: `tests/debug.ln`でデバッガの一連の命令の答えを`tests/expected/debug.txt`と比べ、プロファイラの表が出ることを`tests/run.ln`で確かめる。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功。

## 括弧のないラムダ（2027-01-02、`native-c`ブランチ）

- 引数が1つのラムダは`x => x * 2`と括弧なしで書ける（`xs.map(x => x * 2)`、`val g: (Int) -> Int = n => n + 1`、本体は`{ … }`でもよい）。`{ it * 2 }`と`{ x => … }`は、呼び出しの括弧の外だけでなく、引数や値としても書ける（`apply({ it * 2 }, 1)`、`val h: (Int) -> Int = { it + 1 }`）。
- 構文木は`(x) => …`と同じなので、型検査から後は変わらない。`if`や`for`の頭の`{`はこれまで通りブロックで、ラムダは括弧の中に書く。
- 検証: `tests/conformance/programs-2.ln`に正例と誤り（期待する型がない、`it`と名前の混在、引数の数、本体の型）を8件加え、Lunet版とJava版で一致。保存結果では、`{ … }`がラムダと読めるようになった3件の誤りの文言が変わった（`$"${ {a} }"`は「Unknown variable: a」、`c ? i : { continue }`は「continue is only allowed inside a loop」、`fn g(x: Int) = { 1 }`は2つ目の誤りが消える）。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功（`ConformanceTest`は保存結果を直して流し直した）。

## 再帰の深さ（2027-01-02、`native-c`ブランチ）

- 実行時のスレッドに予約するスタックを、512MBから4GB（32ビットでは256MB）にした。予約はアドレスだけで、メモリーは使った分だけ消費する。予約できない環境では半分ずつ減らし、64MBまで試す。タスクのスレッドも同じ。
- 単純な再帰（`fn down(n) = if n == 0 then 0 else 1 + down(n - 1)`）の深さは、`lunet`（命令列の実行）で約50万段から約500万段に、実行ファイルで約1,000万段から約5,000万段になった。500万段で5.7秒、実行ファイルの1,000万段で1.3秒。
- 命令列の実行では1回の呼び出しに約800バイトのCのスタックを使う。これを減らすのは、`steps`の大きな関数の作りを変える必要があり、今回はしていない。
- 検証（Windows、clang 22）: 上の深さを測り、`async`のタスクが動くことを確かめた。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功。Linuxの`pthread`での4GBの予約は未確認（失敗すれば小さい予約に下がる）。

## JSON（2027-01-02、`native-c`ブランチ）

- `stdlib/json.ln`を加えた（[使い方](TEXT_SYNTAX.md#json)）。言語サーバーが使っていた`tools/json.ln`を移して広げたもので、`parseJson`は`Result<Json, String>`になり、読めない理由と行・列を返す。数の文法（先頭の0、`1.`、`+`）と文字列の中の制御文字を調べ、`\/`を読む。`prettyJson`、`get`、`at("items.0.name")`、`has`、`size`、`keys`、`entries`、`set`、`without`、`textOrNull`などの`OrNull`、`ints`・`doubles`・`strings`、`jsonInt`・`jsonDouble`・`jsonString`・`jsonBool`・`jsonInts`・`jsonDoubles`・`jsonStrings`を加えた。
- 検証: `tests/samples/json.ln`（読む、たどる、作る、書く、11通りの誤り）がLunet版とJava版で同じ出力。`examples/json.ln`の結果を`tests/expected/json.txt`に置いた。`tests/run.ln`はすべて成功、`tests/run_tests.py`は78個すべて成功（`ParserRuntimeTest`は、手本の複数行の出力を1行ずつに直して流し直した）。

## genericな宣言の中の型推論（2027-01-02、`native-c`ブランチ）

- genericな宣言の中で、型引数`K`をそのまま渡す`emptyMap<K, V>()`や`setOf([this.k])`の結果の型が「分からない」とされ、`val m: Map<K, V> = …`と書く必要があった。型引数は閉じていなくてもよいことにし、結果の型が分かるようになった。`stdlib/set.ln`の回避の注釈を外した。
- genericな宣言の中では推論の失敗を「分からない」として通していたが、境界に合わない型引数（`label<K>(…)`で`K`に境界がない、`Need<K>`と書く）と食い違う推論は、genericの中でも誤りにした。
- 境界のない型引数`T`には`null`も入るので、`T`の値を`Any`として使うこと（`fn f<T>(x: T): Any = x`）と、`T`を`Any`が境界の型引数に渡すこと（`Box<T: Any>`に`Box<U>`）を誤りにした。`T: Any`と書けば通る。`Any?`にはどの値も入る。Java版だけにあった「Forwarded type parameter does not guarantee the required bound」は同じ誤りなので、メッセージを揃えた（保存済みモデルの実行で使う）。genericな宣言の中の`Pair(p.b, p.a)`のように、型引数が残る構築の型も両方の版で決まるようにした。
- 検証（Windows、clang 22）: 保存結果のうち、この規則で誤りになった4件は`T: Any`を足し、誤りを調べる2件は新しい誤りの行を受け入れた。新しい4件と`tests/samples/generic-inside.ln`を加えた。`tests/run.ln`はすべて成功、`tests/run_tests.py`は75/75（最後の1つはJavaのテストに埋め込んだ例に`T: Any`を足して流し直した）。

## genericな宣言の中の型検査（2027-01-02、`native-c`ブランチ）

- genericなclass・record・関数の中で、型引数`T`が絡む型の比較を飛ばしていた。`fn add(k: K)`に`"x"`を渡す、`Array<K>`のフィールドに`["x"]`を代入する、`K`を返す関数が`"x"`を返すなどが通り、実行すると`Array<Int>`に文字列が入っていた。
- 今は`T`には`T`そのものと`Nothing`（`null`や空の配列）だけが入り、`T`は`T?`と`Any`と境界の型として使える。今まで通っていたgenericなコードが誤りになることがある（`compiler/`、`tools/`、`stdlib/`、`examples/`、`tests/`では出なかった）。
- 継承したフィールドの型は、親に渡した型引数で置き換えるようにした。`class Two<K, V>() extends Base<Pair<K, V>>`の構築引数が`Array<A>`のまま比べられ、上の修正で断られていた。
- 検証（Windows、clang 22）: 保存結果2,063件は変わらず、新しい11件を加えた。`tests/run.ln`はすべて成功、`tests/run_tests.py`は75/75。

## 辞書と集合の削除（2027-01-02、`native-c`ブランチ）

- `Map`と`Set`の`remove`が、件数にほとんど依存しなくなった。追加順は保つ。消した組に印を付けておき、残りより多くなったら詰める。
- **`map.keys`は`map.keys()`へ、`set.items`は`set.items()`へ変わった。** `Map(キー, 値)`と`Set(配列)`で作る形はなくし、`mapOf`と`setOf`を使う。
- フィールドの配列への追記`this.xs = this.xs.append(v)`の次に`this.xs[i] = w`と書くと、毎回配列全体を写していたのを直した（C、命令列、JVMのすべて）。新しいキーと上書きが混ざる辞書が速くなった。
- genericな型の中の`this.keys().zip(…)`が「型が分からない」と誤って断られていたのを直した。継承したメソッドでも型が分かる。
- 速さ（実行ファイル）。辞書の登録と検索は変わらず、集合は内部に値の配列も持つため、作る処理が遅くなった。

| 処理 | 前 | 後 |
| --- | --- | --- |
| 2万件の2/3を1つずつ消す | 210 ms | 1.8 ms |
| 1万件で、先頭を消して末尾に足すのを1万回 | 604 ms | 2.2 ms |
| 100万件の2/3を1つずつ消す | 測っていない | 154 ms |
| 100万回の登録と検索 | 151 ms | 137 ms |
| 文字列で100万回数える | 53 ms | 71 ms |
| 20万件の集合を2つ作り、和・積・差 | 43 ms | 77 ms |

検証（Windows、clang 22）: `tests/run.ln`はすべて成功。`tests/run_tests.py`は74/75で、新しいテストがJava版のステップの上限を超えたため小さくし、関係する6つのJavaテストを流し直して成功した。

## タスクの数、一覧、READMEの整理（2027-01-01、`native-c`ブランチ）

- 同時に動くタスクの数を、4からCPUの数（4から32）にした。環境変数`LUNET_TASKS`で選べる。Java版は4のまま。`fib(36)`を16個、`async`で動かす時間は、1つずつで2.4秒、4つで0.73秒、既定（この機械）で0.23秒。
- [組み込みのメンバーと標準ライブラリの一覧](LIBRARY.md)を、ソースのコメントから作る`bootstrap/library.ln`を加えた。標準ライブラリのすべての関数に説明を書き、エディタの説明と補完にも出るようにした。一覧が古いと`tests/run.ln`が失敗する。
- `numeric.ln`、`plot.ln`、`system.ln`の中だけで使う関数（`frame`、`escape`、`capture`など）を`private`にした。importしたファイルで、同じ名前を自由に使える。
- READMEの、MPS版の説明と2026-11の記録を`legacy/mps/README.md`へ移した。
- 検証（Windows、clang 22）: `tests/run.ln`はすべて成功。`tests/run_tests.py`は74/75で、壊した拡張関数の誤りの列がJava版だけ違っていた。Java版を直し、2つの版を比べるテストをすべて流し直して一致した。

## 言語サーバーの続き（2027-01-01、`native-c`ブランチ）

- 名前の変更、`import "…"`の中の補完、書き忘れた`import`の追加を加えた。参照の検索は、開いていないファイルも探す（[できること](EDITOR.md#できること)）。
- 名前の変更は、変えた後のプログラムを調べ直して、誤りが出るときや、別のものを指すときは断る。
- `$"…"`の中の式に、本当の行と列を付けた。誤りの場所も、テンプレートの始まりではなく、式の中を指す。Java版も同じ。
- `stdlib/files.ln`に`directoryExists`を加えた。
- VS Codeの拡張も対応し、0.3.0にした。本物のVS Codeでは未確認。
- 検証（Windows）: `tests/run_tests.py`は75/75。壊したソース約4,000個分の要求で、サーバーは落ちなかった。コンパイラの宣言の参照の検索は約1.2秒、名前の変更は約2.8秒。

## 型検査の穴と、軸の指定（2027-01-01、`native-c`ブランチ）

- 型検査を通るのに、動かすと落ちたり、型と違う値が出たりした書き方を、実行前の誤りにした。
  - 関数の外の`?`、結果の型の分からないラムダの中の`?`、失敗の型の違う`?`と`flatMap`
  - `with`と`copy`での同じフィールドの重複
  - 書いた型の型引数の数と境界（`Pair<Int>`、`C<Int>(1)`、`Result`だけ）
  - `map`や`filter`などに渡す関数の値と参照の型
  - 関数型インターフェースのラムダに書いた結果の型、関数どうしの比較、`[] ?: 1`
- 書いたラムダをその場で呼べる（`((x: Int) => x + 1)(1)`）。`Int??`は`Int?`と同じ。誤りの説明の、nullableな関数型の書き方と、逆だった引数の型も直した。
- `cumsum`、`product`、`argmax`、`argmin`に軸を指定できる。
- `--test --update`は、結果のない例にも出力を書く（名前が`_test.ln`で終わるファイルは除く）。
- `tests/conformance/`は2,013個と45個になった。構文木のインタプリタだけが違う3個は`beyond-tree-1.ln`に分け、`ConformanceTest.java`では調べない。

## Java版からの移行（2027-01-01、`native-c`ブランチ）

- Java版だけにあった仕事を、Lunetへ移した。Java版は照合用に残している。

| 仕事 | 前 | 今 |
| --- | --- | --- |
| 期待する結果の作成 | `ConformanceTest --update`（Java） | `lunet --test --update` |
| `.lnc`、命令列の表示、時間の表示 | Java版の`--build`、`--list`、`--time` | `bin/lunet`の同じ指定（`.lnc`の形式は別） |
| テストの中だけにあったケース | `LexerRuntimeTest`などのJavaの文字列 | `tests/conformance/`（917個から2,011個に） |
| 誤りの説明がすべて現れるかの検査 | `complete`（Java） | `tests/messages.ln` |
| 壊したソースのテスト | 2つの実装の比較 | `tests/broken.ln`（落ちないこと、命令列とCが合うこと） |
| プレリュードの写し | `bootstrap/prelude.py` | `bootstrap/prelude.ln` |

- 正しい結果の元を`tests/conformance/`にした。`ConformanceTest.java`は、Java版がそのとおりに動くかを調べる。
- `outputs`は、出力の長すぎるプログラムで全体が失敗していた。そのプログラムだけを止めて、終了コード`-3`で返すようにした。
- 説明書の手順を、`bin/lunet`を使うものにした。
- `--max-steps`と保存済みMPSモデルの実行は、移していない。
- 検証（Windows、clang 22）: `tests/run.ln`はすべて成功（conformance 1966と45、samples 29）。`tests/run_tests.py`は75/75（プレリュードの検査を`tests/run.ln`へ移したので、1つ減った）。壊したソースは、種を変えて1,500個でも成功。
- 未確認: LinuxとmacOS。

## CLion用の設定（2027-01-01、`native-c`ブランチ）

- `CMakeLists.txt`を加え、CLionで`runtime/`のCを読み、ビルドし、デバッガで追えるようにした（[使い方](EDITOR.md#clion)）。ふだんのビルドは`bootstrap/build`のまま。
- 検証（Windows）: CLion 2026.3付属のCMake、Ninja、gcc 15.2と、clang 22の両方で、Debugビルドが成功。できた`lunet`で`tests/samples`が29/29。付属のGDBで`lunet.c`の行に止まり、`machine.c`にもブレークポイントを置けた。`check`ターゲットもすべて成功。
- 未確認: CLionの画面での読み込み、補完、デバッグ。LinuxとmacOS。

## フォルダの整理（2027-01-01、`native-c`ブランチ）

- 開発の中心をLunetとCに移す方針に合わせ、役割ごとにフォルダを分けた（[構成](../README.md#構成)）。機能は変えていない。これより下の記録にあるパスは、当時のもの。

| 前 | 今 |
| --- | --- |
| `languages/Lunet.runtime/src/`、`run.py`、`build_cli.py`、`dist/` | `java/` |
| `languages/Lunet.runtime/src/lunet/runtime/lunet.c`、`compiler/machine.c` | `runtime/` |
| `compiler/`の`server`、`analysis`、`builtin`、`json`、`format`、`repl`、`testing` | `tools/` |
| `compiler/lunet.ln` | `cli/lunet.ln` |
| `.mps/`、`languages/`、`tests/mps/` | `legacy/mps/` |

- MPS版は、`.mps`と`languages/`の位置関係を変えずに移したので、`legacy/mps`をプロジェクトとして開ける見込み。MPSでの確認は未実施。モデルの中身は変えていない。
- 移す前の状態には、タグ`mps-last`を付けた。
- `build_jar.py`は、`java/src`を読むように直した。
- 検証（Windows、clang 22）: `tests/run_tests.py`は76/76、`tests/run.ln`はすべて成功。`build_jar.py`は写しの上で動かし、できたjarで`legacy/mps/tests/`の2つも成功。

## 言語サーバー（2027-01-01、`native-c`ブランチ）

- `bin/lunet --language-server`が、エディタに誤り、補完、説明、定義の場所、参照、引数の案内、見出し、整形を答える（[使い方](EDITOR.md)）。Javaは使わない。
- VS Codeの拡張（`editors/vscode`）を、色分けだけのものから、言語サーバーにつなぐものにした。追加のパッケージは使わない。
- 仕組み: `compiler/analysis.ln`が型検査の後の構文木をたどって、名前と宣言を結び付ける。補完では、カーソルに仮の名前（`__cursor__`）を入れて調べる。書きかけで読めなければ、括弧を閉じて試す。変わっていないimport先は、前の結果をそのまま使う。
- `enum`への拡張関数を使えるようにした。これまでは、宣言はできても呼べなかった。
- 組み込み関数`io.readText`（決まったバイト数の入力）を加えた。
- `bootstrap/lunet.c`を書き出し直した。
- 検証（Windows、clang 22）: `tests/run_tests.py`は76/76、`tests/run.ln`はすべて成功（conformance 917、samples 29）。Java版とLunet版の比較もすべて一致。わざと壊したソースで数千回尋ねても、サーバーは止まらなかった（最も遅い答えは約3秒）。
- 未確認: 本物のVS CodeとJetBrains製品での動作（このPCにVS Codeが入っていない）、LinuxとmacOSでの実行。

## 3次元以上の配列（2027-01-01、`native-c`ブランチ）

- `.ln`の軸の指定を、何次元の配列にも使えるようにした（[書き方](TEXT_SYNTAX.md#多次元の配列)）。
  - `sum`、`mean`、`min`、`max`、`variance`、`std`、`median`に、どの軸でも、いくつでも渡せる。
  - `reshape`に大きさをいくつでも渡せる。1つは`-1`でよい。
  - `transpose(0, 2, 1)`と軸の順を書ける。
  - `t[1, .., 0 ..< 2]`と、軸ごとの位置で読み書きできる。
- 変わった動作: 3次元以上の`transpose()`は、初めの2つの軸の入れ替えから、NumPyと同じ、すべての軸を逆にする動作になった。
- 直した誤り: `bin/lunet`のそのままの実行が、とても長い関数のあるプログラムで`String is too long`になっていた。
- 新しい命令はない。実行時の関数`site_axes`、`site_permute`、`site_putAxes`を加えた。Java版の処理は`ArrayShapes.java`。
- 検証（Windows、clang 22）: `tests/run_tests.py`は76/76。`tests/run.ln`は適合テスト917件とサンプル28件が、そのままの実行とCの両方で通った。別に書いたPythonの参照実装とも、2〜5次元の乱数の例1,600件で一致した。
- 未確認: NumPyとの直接の比較、LinuxとmacOSでの実行、MPS。

## Cコンパイラなしの実行、対話実行、整形（2027-01-01、`native-c`ブランチ）

- Javaを使わない`bin/lunet`が、Cコンパイラなしで`.ln`を動かすようになった。命令列を自分で解釈する（`compiler/machine.c`と`machine.ln`。[仕組みと速さ](NATIVE.md#cコンパイラを使わずに動かす)）。既定がこれになり、今までのようにCにしてから動かすのは`--compile`。`--test`も同じ。
- ソースなしで動かすと[対話実行](TEXT_SYNTAX.md#対話実行)、`--format`で[整形](TEXT_SYNTAX.md#整形)になる（どちらも`bin/lunet`だけ）。
- 式の`match`で、値を使わない`Success =>`と`Failure =>`の名前を省けるようにした。組み込み関数`io.write`（改行なしの出力）を加えた。
- `bootstrap/lunet.c`を新しくした。
- 検証（Windows、clang 22）: `tests/run_tests.py`が76/76。`tests/run.ln`で、conformance 910個とサンプル27個が、命令列のままでもCにしても期待どおり。ごみ集めを頻繁に起こす版でもサンプル（この時点の26個）が成功。壊したソースの比較も、型検査2,488件、Cの出力1,456件、構文解析1,074件で一致。整形は、`.ln`全ファイルの写しで、字句が変わらず、2回目に何も変わらないことを確かめた。
- 未確認: LinuxとmacOSでの実行、MPS。

## ライブラリ以外の残りの文法（2027-01-01、`native-c`ブランチ）

- `.ln`に次の書き方を加えた。Java版とLunet版の両方で使え、書き方は[テキスト構文](TEXT_SYNTAX.md)に書いた。
  - 後ろのラムダ`xs.map { it * 2 }`、型の中での`this.`の省略、`i++`、`"""`の文字列、16進・2進の数、`$"$name"`
  - 範囲・条件・番号の配列での読み書き`a[a > 2] = 0`
  - 自分の型の演算子（`plus`、`get`など）、`p.copy(x = 1)`、`typealias`、クラス本体のフィールド
  - ラベル付きの`break`と`continue`、`tailrec fn`
  - `import "x.ln" as x`、`private`、import先の`val`の直接の参照
- `tailrec`は構文解析の直後に`while true`へ書き換える（Java版は`SourceParser.looped`、Lunet版は`compiler/tail.ln`）。命令は増やしていない。
- ラベルは、構文解析で「いくつ外側のループか」の数（`rank`）に直す。実行する側は名前を見ない。
- importした順に調べる順番を、読み込んだ順の逆から、依存の順（import先が先）に変えた。
- `compiler/`が`private`を使うので、`bootstrap/lunet.c`を書き出し直した。
- サンプルは`tests/samples/`の`shorthand`、`selections`、`operators`、`containers`、`loops`、`imports`。
- 検証（Windows、clang 22）: `tests/run_tests.py`は、古い仕様を確かめていた`ImportedConstantRuntimeTest`だけが失敗（75/76）。このテストを新しい仕様に直して単独で成功させた。Javaを使わない`tests/run.ln`はすべて成功。 壊したソースを増やした比較は、型検査2,484件、Cの出力1,448件、構文解析1,070件、字句解析691件で一致した。新しい`bootstrap/lunet.c`から作った`bin/lunet`が、同じ`bootstrap/lunet.c`を書き出すことも確かめた。
- 未確認: LinuxとmacOSでの実行、MPS（文法は`.ln`だけに加えた。`Interpreter`は共用だが、保存済みモデルの結果は`SandboxRoundTripTest`などで変わっていない）。

## 短く書くための文法、プレリュード、速い辞書（2027-01-01、`native-c`ブランチ）

- `.ln`に次の書き方を加えた。Java版とLunet版の両方で使え、書き方は[テキスト構文](TEXT_SYNTAX.md)に書いた。
  - 配列の要素への代入`a[i] = v`、`m[i][j] += 1`（配列は値のまま。見えないところで直接書き換える）
  - 値になる`if`・`when`と、数や文字列で分ける`match`
  - 分割代入`val (a, b) = …`、`for (a, b) in …`
  - フィールドとメソッドの引数の既定値、構築とメソッドの名前付き引数
  - 拡張関数`fn Int.twice() = this * 2`
  - 右側もnullになれる`a ?: b`。左がnullになれない呼び出しや計算なら誤りとして伝える
  - `[1, 2].forEach(…)`のように、名前以外で始まる呼び出しの文
- `import`なしで使えるメンバーと`Pair`を、Lunetで書いた`stdlib/prelude.ln`に置いた。使ったファイルにだけ読み込まれる。写しは`bootstrap/prelude.py`が作る。
- `stdlib/map.ln`と`stdlib/set.ln`を書き直し、`update`、`getOrPut`、`entries`、`removeWhere`、`union`などを加えた。配列の`contains`と`indexOf`は専用の命令`contains`と`position`になった。
- 速さ（`Map<Int, Int>`で100万回、1回ずつの計測なので目安）: VMは追加0.39秒→0.23秒、参照0.40秒→0.07秒。ネイティブは追加0.11〜0.16秒→0.08〜0.10秒、参照は約0.04秒で変わらない。
- 直した誤り:
  - VMで、総称クラスの中の`Array<Int>`などを`this.held[i] = v`と書き換えるたびに、配列全体を写していた。
  - `bootstrap/build`が、`bin/`に残った古い`lunet.c`を使ってコンパイラを作ろうとしていた。
- `compiler/`が新しい文法を使うので、`bootstrap/lunet.c`を書き出し直した。
- 検証（Windows、clang 22）: `tests/run_tests.py`が76/76、Javaを使わない`tests/run.ln`もすべて成功（conformance 834個、サンプル21個）。壊したソースを増やした比較は、型検査2,325件、Cの出力1,439件、構文解析1,013件で一致した（最後にLunet版の型検査の書き方を1か所だけ整理する前に実行）。新しい`bootstrap/lunet.c`から作った`bin/lunet`が、同じ`bootstrap/lunet.c`を書き出すことも確かめた。
- 未確認: LinuxとmacOSでの実行（`build.sh`の順番の直しも含む）、MPS（文法は`.ln`だけに加えた）。

## 刻み幅と番号のある`for`、べき乗、結果の型の省略（2027-01-01、`native-c`ブランチ）

- `.ln`に4つの書き方を加えた。Java版とLunet版の両方で使え、書き方は[テキスト構文](TEXT_SYNTAX.md#繰り返しの刻み幅と番号)に書いた。
  - `for i in a ..< b step s`（負の刻み幅で減っていく）と`for i, x in xs`。型検査が、回数を0から数える今までの`for`に直す。
  - べき乗`a ** b`。数と配列に使える。`Double`の`Int`乗だけは、指数をひとりでに`Double`へ変換する。
  - `fn f(x: Int) = x + 1`のように、本体が値の関数とメソッドの結果の型の省略。再帰、関数から抜ける`return`と`?`、`override`では書く必要がある。
- 命令は増やしていない。実行時の関数`powInt`（`Int`のべき乗）と、配列の演算の種類`**`が増えた。
- サンプルは`tests/samples/counting.ln`。`tests/conformance/`は737個になった。
- 検証（Windows、clang 22）: `tests/run_tests.py`が75/75、Javaを使わない`tests/run.ln`もすべて成功。壊したソースを増やした比較は、型検査2,353件、Cの出力1,315件、構文解析1,295件で一致した（構文解析だけは、型検査の最後の直しの前に実行）。以前からのconformanceのプログラムの結果は、エラーでなくなった`fn f() = 1`のほかは変わっていない。
- 未確認: LinuxとmacOSでの実行、MPS（文法は`.ln`だけに加えた。`Interpreter`は共用だが、変えたのは`**`の追加だけ）。

## Javaなしで作成・実行・テストする（2026-12-31、`native-c`ブランチ）

- `bootstrap/build.cmd`（Linux・macOSは`build.sh`）で、Cコンパイラだけから`bin/lunet`を作れる。元になる`bootstrap/lunet.c`は、コンパイラを自分自身でCにしたもの（約2.3MB）。
- Lunet版の`lunet main.ln`は、エラーを調べるだけでなく実行するようになった。以前の`--run`はなくした。調べるだけなら`--check`。
- `lunet --test`を加えた。期待する出力とエラーをソースに`//>`と`//!`で書く（[書き方](TEXT_SYNTAX.md#テスト)）。
- `tests/conformance/`に、Javaのテストのプログラム693個と結果を保存した。`tests/run.ln`が、これと`examples/`、`tests/samples/`、自分自身のコンパイルを、Javaを使わずに確かめる。
- 加えた関数: `output`、`outputs`、`createDirectory`、`deleteDirectory`、`temporaryDirectory`、`printError`。直した誤り: Windowsの実行ファイルの`run`が、`bin/x.exe`のように`/`で書いた相対パスのプログラムを始められなかった。
- Java版はそのまま残している。残る役目は[道筋](NATIVE.md#javaから離れるまでの道筋)に書いた。
- 検証（Windows、clang 22）: `tests/run_tests.py`が75/75成功。`tests/run.ln`もすべて成功（約1分）。
- 未確認: LinuxとmacOSでの実行（`build.sh`も含む。`bootstrap/lunet.c`が`zig cc`でx86-64とARM64のLinux、ARM64のmacOS向けにコンパイルできることだけを確認）、`clang`以外での`build.cmd`、MPS。

## コンパイラを書いて見つけた不便の残り（2026-12-31、`native-c`ブランチ）

- [残項目](BACKLOG.md)の「コンパイラを書いて見つけたこと」に残っていた16項目を直した。Java版とLunet版の両方で、書き方は[テキスト構文](TEXT_SYNTAX.md)に書いた。
  - 書き方: `if val x = …`、値の代わりの`return`・`break`・`continue`、行頭の`&&`・`||`・`?:`、`()`、`1e300`、ファイル直下の`defer`、`f()?.name`と`f()?[0]`。
  - 型: 代入の直後の絞り込み、重ねた`is`、上限の上限、期待する型からの型引数の推論（引数、条件式、`match`、`fun interface`のラムダ）、ブロックのラムダの結果の推論。
  - メンバー: 配列や文字列への`?.`、型パラメータの値の`toString()`、`toIntOrNull()`と`toDoubleOrNull()`。
  - importしていないファイルの型が、推論だけで現れてもエラーにならない。
- 命令は増やしていない。型検査が今までの構文木に直すので、変わったのは型検査までと、`LetExpression`（値を1度だけ読んで名前を付ける式）の変換だけ。
- その後、作業中に見つけた3点も直した。`Success`と`Failure`を合わせた型（条件式、式の`match`、`return`する値、配列）、`match`のケースの`{ … }`での`yield`、最後が`/`のファイル名と`NUL`のような装置名での`fileExists`の結果。ケースの`{ … }`は`taskScope`と違ってタスクを待たず、後始末の準備もしないので速い。サンプルは`tests/samples/blocks.ln`。
- 直した誤り: `Result`の`match`のケースの中の`return`と`?`が、関数でなくケースから抜けるものとして扱われていた。Windowsの実行ファイルが、Java版では使えないファイル名（末尾の空白や`a:b`）を受け付けていた。
- 新しい間違いの例とサンプル（`tests/samples/shortcuts.ln`、`inference.ln`、`leaving.ln`）を加えた。
- 検証: `tests/run_tests.py`が74/74成功（Windows、clang 22）。壊したソースを増やした比較でも、型検査は5,059件、Cの出力は2,065件、構文解析は3,489件で一致した（`Success`と`Failure`を合わせた型などの3点を加える前の版。加えた後は、型検査2,575件、Cの出力1,366件、構文解析1,392件）。コンパイラは引き続き自分自身をコンパイルできる。
- 未確認: LinuxとmacOSでの実行、MPS。保存済みモデルの実行と共用の`Interpreter`と`TypeInference`も変えたが、Sandboxと保存済みモデルのテストは通っている。

## Lunetで書いたコンパイラ: 自分自身のコンパイル（2026-12-31、`native-c`ブランチ）

- 命令列（`compiler/instructions.ln`）、Cの出力（`compiler/c.ln`）、コマンド（`compiler/lunet.ln`）を書き、Lunetのコンパイラが自分自身をコンパイルできるようになった。Java版が作るCと、できた実行ファイルが作るCは1バイトも違わない。できた実行ファイルに必要なのはCコンパイラだけ（[使い方](NATIVE.md#lunetで書いたコンパイラ)）。既定の`lunet`はJava版のまま。
- 加えた関数: `stdlib/system.ln`（`run`、`env`、`programPath`、`exit`）と`deleteFile`。`run`と`env`には新しい指定`--allow-run`が必要。
- `.ln`に加えたこと: 文字列の`+=`。
- `.ln`で変えたこと: `a .. b`は`b`を含む（以前は`a ..< b`と同じ）。型検査が`a ..< b + 1`に直すので、命令列より後は変わらない。保存済みモデルとMPSの範囲は変えていない。以前に作った`.lnc`は、作り直すまで元の意味のまま動く。
- 比べて見つけたJava版の誤りを直した: 数の配列の要素に空の配列を入れるプログラムが、型検査を通って例外で落ちていた（今は型エラー）。Cの出力の一部が、Javaの実行ごとに変わりうる順序に頼っていた。
- 実行ファイルの型検査が`--vm`より遅かった原因は、GCの印付けだった（実行時間の約半分）。先読み、割り算の除去、GCの回数の削減、同じかどうかの判定の近道で、約780KBのソースの型検査と結果の表示が約2.0秒から約1.1秒になった。GCの回数を減らしたぶん、メモリーは以前より多く使う。
- 検証（Windows、clang 22）: `tests/run_tests.py`が74/74成功。`tests/CompilerRuntimeTest.java`は、壊したソースを3,000件に増やした3,852件でも一致した（GCの変更と文字列の`+=`を加える前の版。その後は通常の件数で確認）。GCの変更後、型検査とCの出力は、GCを絶えず動かす設定でも同じ結果になった。
- 未確認: LinuxとmacOSでの実行（`zig cc`で、コンパイラ自身のCがLinuxのx86-64とARM64、macOSのARM64向けにコンパイルできることだけを確認）、MPS。

## Lunetで書いたコンパイラ: 型検査（2026-12-31、`native-c`ブランチ）

- `compiler/checker.ln`などに、Java版と同じ型とエラーを返す型検査を書いた（約3,200行）。確認用の表示は`compiler/check.ln`。`lunet`はまだJava版を使う。次は命令列（[道筋](NATIVE.md)）。
- `.ln`に加えたこと: 条件式（`c ? a : b`、`if c then a else b`）の中での絞り込み、`if f()? { … }`、片方が`T`でもう片方が`T?`の条件式の型を`T?`にすること。絞り込みと条件式の型は、保存済みモデルの実行と共用の`TypeInference`でも変わる（受け付ける範囲が広がるだけ）。MPSの型規則は変えていない。
- 移す途中で見つけたJava版の誤りを直した。
  - genericな`fun interface`のメソッドの結果を、genericな関数へ渡すとエラーになっていた（`id(f.run(1))`）。
  - `id(xs.map(::f))`のように、`map`に関数の参照を渡した結果の型を推論できなかった。
  - 型の分からない値を推論に使うと、例外で落ちることがあった。
  - 継承の誤りが複数あるとき、どれを先に伝えるかが実行ごとに変わることがあった。
  - 代入の多いプログラムで、絞り込みを調べる処理が遅かった（6,000回の代入で約5秒→約0.5秒）。
- 検証: `tests/run_tests.py`が72/72成功（Windows、clang 22）。`tests/CheckerRuntimeTest.java`は、語を置き換えたソースを合わせて約7,500件試しても一致した。間違いの例とリポジトリの`.ln`は、GCを絶えず動かす設定と未定義動作の検査でも一致した。
- 型検査を1か所ずつ壊した約1,460通りのうち、約85%を検出した。残る225通りは一覧に目を通し、例を作れそうなものを加えた。多くは結果が同じになる書き換えか、`.ln`からは出ない検査と見ているが、1つずつ証明はしていない。Windows以外とMPSは未確認。

## Lunetで書いたコンパイラ: 構文解析（2026-12-31、`native-c`ブランチ）

- `compiler/parser.ln`に、Java版と同じ構文木と同じエラーを返す構文解析を書いた。importをたどり、変数・型・関数の名前を宣言につなぐところまで。構文木は`compiler/node.ln`、確認用の表示は`compiler/tree.ln`。`lunet`はまだJava版を使う。次は型検査（[道筋](NATIVE.md)）。
- 比べる途中で見つけたJava版の誤りを直した。
  - `f(")")`や`c ? "+" : "-"`のように、記号と同じ文字列を書くと構文エラーになっていた。
  - `if c then f()? else 2`や`c ? f()? : 2`の、失敗を伝える`?`が、条件式の始まりと読まれていた。
  - `$"${nope}"`のように、テンプレートの中に誤りがあると例外で落ちることがあった。中の字句の誤りは、位置も違っていた。
  - 余分な`}`の後に宣言があるときと、importのファイル名に使えない文字があるときに、例外で落ちていた。
- `fileExists`は、ファイル名に使えない文字があれば`false`を返す（以前はエラー。Cの実行ファイルは元から`false`）。
- `tests/samples/`に、期待する出力を手で決めたサンプルを8本加えた。書き間違い23種類の、エラーの行と列も確かめる。
- 検証: `tests/run_tests.py`が71/71成功（Windows、clang 22）。`tests/ParserRuntimeTest.java`は壊したソースを3,000件に増やしても一致し（サンプルなどを加える前の版）、GCを絶えず動かす設定と未定義動作の検査でも一致した。構文解析を1か所ずつ壊した330通りのうち、検出できなかった33通りを1つずつ見てソースを加えた。結果が変わらないと判断した書き換えだけが残る。Windows以外は未確認。

## コンパイラを書くための文法（2026-12-31、`native-c`ブランチ）

- `.ln`に、文字の番号のリテラル`'a'`、文としての`match`、import先のファイル直下の`val`、代入する`var`のnull・型による絞り込みを加えた。`compiler/`の字句解析もこの書き方に直した。
- ラムダや関数が代入する`var`は絞り込まない。以前は、呼び出しの間にnullに変わる場合を見逃していた。
- 型検査で代入を探す処理が、ソースの長さの2乗の時間を使っていた。一覧を作って直した（約13,000行で15秒→1.4秒）。
- 検証: `tests/run_tests.py`が70/70成功（Windows、clang 22）。import先の定数は`tests/ImportedConstantRuntimeTest.java`、ほかは`VmRuntimeTest`と`SourceParserRuntimeTest`。MPSの文法は変えていない。Windows以外は未確認。

## Lunetで書いたコンパイラ: 字句解析（2026-12-31、`native-c`ブランチ）

- `compiler/lexer.ln`に、Java版と同じ結果を返す字句解析を書いた。文字の表は`compiler/letters.ln`、確認用の表示は`compiler/tokens.ln`。`lunet`はまだJava版を使う。続きは[Cへの変換](NATIVE.md)の道筋。
- 文字を番号で扱う`string.codes`と`string.fromCodes`を標準関数に加えた（宣言は`stdlib/text.ln`）。
- Java版の字句解析の誤りを2つ直した。テンプレートの`\`の直後で改行すると行番号がずれた点と、使えない文字が絵文字などのときにエラー文で化けた点。
- 検証: `tests/run_tests.py`が69/69成功（Windows、clang 22）。`tests/LexerRuntimeTest.java`は壊したソースを5,000件に増やしても一致し、GCを絶えず動かす設定と未定義動作の検査でも一致した。Windows以外は未確認。

## 残っていた変換（2026-12-31、`native-c`ブランチ）

- 型引数の実行時検査（`x is Box<Int>`、`x as T`、`x is (Int) -> Int`など）を、VM、JVM変換、Cで動くようにした。調べるところがあるプログラムだけ、型引数の組ごとに関数と型を作る。仕組みは[命令列とVM](BYTECODE.md)の「型引数」。
- 他の引数を使う既定値を直した。構文木の実行では呼び出し元の変数を見に行き、エラーか誤った値になっていた。今はどの実行方法でも、同じ呼び出しの前の引数を見る。
- 構文木の実行の不具合も直した。generic関数の中の`await t as T`とResultの`match`が、型引数を置き換えずに検査していた。`is`で関数型、`Result`、`Task`、`Nothing`も調べられるようにした。
- 残る変換できないものは、型引数が呼び出すたびに大きくなる再帰だけ。
- 検証: `tests/run_tests.py`が68/68成功（Windows、clang 22）。追加した33個を含む196個を4通りで比べた。`examples/`の命令列は前と同じ。Linux・macOS、Java 17、MPSは未確認。

## asyncの変換（2026-12-31、`native-c`ブランチ）

- `async`／`await`／`cancel`／`taskScope`を、命令列（`--vm`、`--build`）とC（`--native`）で実行できるようにした。Java側は`VmTasks.java`、C側は`lunet.c`のタスクの節。
- 命令は増やしていない。実行時関数が増えたので、以前の`.lnc`は作り直しが必要。
- 検証: `tests/run_tests.py`が68/68成功（Windows、clang 22）。タスクのプログラム37個を、構文木、VM、JVM変換、Cで比べた。時間で結果が変わる取り消しの2個は、期待する出力と比べた。Linux・macOS向けはコンパイルだけを確認し、実行は未確認。

## Cへの変換の試作（2026-12-31、`native-c`ブランチ）

- 命令列をCに変換し、Cコンパイラで単体の実行ファイルを作る。`--native`、`--emit-c`、`--portable`を追加。実行時ライブラリは`lunet.c`。仕様・測定・Javaから離れる道筋は[Cへの変換](NATIVE.md)。
- 変換できないものは命令列と同じ。構文木に切り替えず、理由を表示して止まる。
- 検証: `tests/run_tests.py`が68/68成功（Windows、clang 22）。加えて、`SourceParserRuntimeTest`のプログラム、GCを絶えず動かす設定、未定義動作の検査でも比較した。Windows以外での実行は未確認。

## 命令列とVM（2026-12-31、`bytecode-vm`ブランチ）

- `.ln`を独自の命令列に変換して実行する。`--vm`、`--vm-interpret`、`--list`を追加。`--build`は命令列を保存する。仕様と測定は[命令列とVM](BYTECODE.md)。
- 既定の実行（指定なし）と保存済みモデルは、今までどおり構文木のまま。
- 変換できないものがあるプログラムは、構文木の実行に切り替わる。
- `tests/VmRuntimeTest.java`を追加。構文木、VM、JVM変換の結果を、保存した`.lnc`を通して比べる。`SourceParserRuntimeTest`のプログラムも同じ比較に通す。
- 検証: `tests/run_tests.py`が67/67成功（Windows、OpenJDK 21）。Java 17、Windows以外、MPSは未確認。

## 配列の内部表現と辞書（2026-12-31）

- `Int`と`Double`の配列を`int[]`／`double[]`で持つ。配列どうしの計算、集計、行列積はまとめて回す。言語から見える意味（不変）は変わらない。
- `append`は後ろの空きに書くので、1要素ずつ増やしても毎回の複写がない。`updated`は今も全体を複写する。
- 型を確かめた結果と検索の索引を配列に付けた。`contains`／`indexOf`／`in`は繰り返し使うと索引を使う。
- 配列の上限を10万から1,000万要素へ。
- `stdlib/map.ln`の`put`／`get`／`has`は件数にほとんど依存しない。**`values`はフィールドから`values()`へ変わった。**
- 測定（このPC）: `put` 2万回（キー5,000種）が178秒から約1秒。9万要素の配列演算200回が約0.15秒。
- `tests/ArrayStorageTest.java`を追加。`tests/run_tests.py`は並列で動く。

## 配列のメンバー、数値計算とグラフのライブラリ（2026-12-31）

- 追加（`.ln`だけ）: `cumsum`などの配列のメンバー、範囲を配列として使う、`pow`、`format`、`for`で文字列、`/* */`、`1_000_000`、`object.field += …`、`--time`。
- 文字列の`indexOf`／`reversed`／`toInt`／`toDouble`、行列の`columns(範囲)`。入門の[TUTORIAL](TUTORIAL.md)。
- `stdlib/numeric.ln`、`stdlib/plot.ln`、`stdlib/set.ln`。`numeric.ln`はLunet自身で書いている。
- 型検査の穴を修正: 順序のない要素の`sorted()`は実行前にエラー。
- 一覧と残りは[BACKLOG](BACKLOG.md)。確認はこのPCのWindowsだけ。

## 数値計算の集計と .lnc（2026-12-31）

- `.ln`に行列の`column(i)`、`variance()`／`std()`／`median()`（軸指定可）を追加。CSVの形のデータを集計する`examples/stats.ln`。
- `.ln`の実行ステップの既定の上限を10万から5億へ。終わらないループは約52秒で停止（このPC）。`Interpreter`の既定と保存済みモデルは10万のまま。
- 独自形式`.lnc`（`--build`で作成）。型検査済みの構文木を保存する。
- 測定: 6万4千要素の配列演算100回と300万回のループで約2.7秒。配列の内部表現は変えていない。
- 残る制限: 配列は最大10万要素。3次元以上の軸指定はない。辞書は線形探索。

## .ln に辞書、配列の追加、ファイル操作（2026-12-29）

- `.ln`だけの配列操作`append`、`concat`、`updated`と、呼び出しだけの文を追加。MPSの構造にはない。
- `stdlib/map.ln`の`Map<K, V>`（配列2本で線形探索）、`stdlib/files.ln`（`--allow-files`が必要）。
- 文法の誤りと未定義の名前を、ファイル直下の文ごとにまとめて表示する。
- 修正: genericなclass／record内で`this`の`Array<K>`型フィールドを使えなかった。`collect as Array<T>`の型パラメータが実行時に解決されなかった。
- `.ln`だけの機能を追加: `Double`型、戻り値のない関数（`Unit`）と値なしの`return`、文字列の大小比較、配列の`slice`と`indexOf`、`Array<Double>`の`sum`／`min`／`max`。MPSの構造と型規則にはない。
- `.ln`の配列演算をNumPy風に拡張: `Int`／`Double`配列の要素ごとの`+ - * / %`と単項`-`（多次元可、値はどちら側でもよい）、`toDouble`、`mean`、`dot`。`concat`に変数を渡すと失敗する不具合も修正。
- 形の違う配列どうしのNumPy式の補完、`transpose`、`stdlib/array.ln`（`zeros`／`ones`／`identity`など）を追加。
- 配列の要素ごとの比較（`== != < <= > >=`。配列の`==`が実行時に失敗していたのも解消）、`select`、`flatten`、`reshape`、軸を指定した`sum`／`mean`／`min`／`max`を追加。
- 範囲による切り出し、`&`／`|`／`!`の要素ごとの論理、配列への数学関数、`Double`の`exp`／`log`／`sin`／`cos`、文字列の添字と`chars()`を追加。
- 残る制限: 列の直接の切り出し、3次元以上の軸指定はない。辞書は線形探索。MPS側は未確認。

## .ln を単独の言語として一通り揃える（2026-12-29）

- 定義の誤り（未実装のメソッドなど）もまとめて表示する。
- 実行指定`--check`、`--max-steps`、`--version`、`--help`を追加。版は0.1.0。
- ホスト関数`string.substring`、`string.indexOf`、`string.replace`を追加。宣言をまとめた`stdlib/std.ln`と`stdlib/io.ln`を追加。MPSでは宣言すれば呼べるが未確認。
- `tests/run_tests.py`、`examples/stdlib.ln`、VS Codeの色分け（`editors/vscode`。JSONの読込のみ確認し、VS Code上の表示は未確認）。
- `.ln`の評価の深さを128から10,000に引き上げた（単純な再帰で約3,000回）。保存済みモデルとMPSは128のまま。Windowsで確認。
- 残る制限: （文法の誤り、辞書、ファイル入出力は上の節で対応）。LinuxとmacOSは未確認。

## .ln の型エラーをまとめて表示（2026-12-29）

- `SourceBinder`が文ごとに型エラーを集め、最大20件を表示する。前の誤りが原因で型が分からないだけの報告は省く。Javaテストで確認。

## .ln の単独実行（2026-12-29）

- `build_cli.py`が`dist/lunet.jar`と起動コマンドを作る。MPS用の`lib/lunet-runtime.jar`とは別。Windowsの`lunet.cmd`とGit Bashの`lunet`で実行を確認。LinuxとmacOSは未確認。

## .ln の入力と引数（2026-12-29）

- ネイティブ関数`io.hasLine`、`io.readLine`、`io.args`を追加。標準ライブラリには含めず、`.ln`の実行入口が`NativeLibrary.withConsole`で登録する。
- Javaテストと、パイプで入力した`examples/greet.ln`の実行で確認。コンソールからの日本語入力は未確認。

## .ln の実行エラーの位置表示（2026-12-29）

- 実行中のエラーに「ファイル名:行:列 in 関数名」を付ける。保存済みモデルの表示は変えていない。Javaテストと CLI で確認。
- 続けて、実行前のエラー（文法・型）も「ファイル名:行:列」で表示するようにした。import先の誤りはそのファイル名になる。

## .ln の文法を一通りに拡張（2026-12-29）

- record、class、interface、enum、generics、ラムダ、nullable、Result、import などをテキストで書けるようにした。型で決まる名前の解決と型検査は`SourceBinder`（`SourceTypeChecker`を置き換え）。
- `tests/SandboxRoundTripTest.java`がSandboxを`.ln`に書き出して実行し、373個の変数と`print`出力がMPS版と一致することを確認する。
- 未対応: エラーは最初の1件だけ。型検査はMPSの型規則と同一ではない。実行時エラーに行番号がない。MPSのMake・Check Modelは今回の変更に関係せず未実施。

## .ln の実行前の型検査（2026-12-29）

- `SourceTypeChecker`が演算子、条件、代入、引数、戻り値、全経路returnを検査し、行と列を表示する。JavaテストとCLIで確認。
- MPSの型規則とは別の実装。対応する文法を増やすときは、ここにも規則を足す。
- 未対応: 複数エラーの同時表示、実行時エラーの行番号。

## テキスト構文 .ln の最初の版（2026-12-29）

- 長期目標は単独で使える言語。MPSなしで`.ln`を実行する`SourceParser`を追加し、既存のInterpreterで実行する。
- 対応: val／var、代入と複合代入、print、if／else if／else、while、break／continue、直下の関数、Int／String／Bool。
- 検証: JavaテストとCLIの実行例。MPSには関係しない。
- 未対応: 配列、record、class、enum、generics、ラムダ、import、nullable、for、実行時エラーの行番号（静的な型検査は上の節で追加）。

## 複合代入（2026-12-27、ユーザーがMPSで入力を確認）

- `AssignmentStatement`に任意の`operator`プロパティ（`+= -= *= /= %=`）を追加。代入先とvalueはInt。代入先を読んでから値を評価し、ゼロ除算とオーバーフローは実行時エラー。
- 別Conceptにしないため、可変性・スコープ・Smart Castの失効は通常の代入と同じ扱い。
- Sandboxの`phase27Total`（= 30）。

## elseと型注釈の作成（2026-12-27、Add Else Blockの表示をユーザーが確認。型注釈の追加とelseの入力は未確認）

- Intention「Add Else Block」（IfStatement）と「Add Type Annotation」（val／var）。すでにある場合は表示しない。
- `if`の右端で`else`を打つ変換も追加（elseがないときだけ）。
- 型注釈は抽象の`Type`の空欄を作り、型名の入力を待つ。ParameterとFunctionDeclarationは対象外（型が必須）。

## 参照候補の表示名（2026-12-27、ユーザーが変数の候補で確認）

- 呼び名の追加後、参照の補完候補が`val`などで表示され選べなくなっていた。変数・引数・関数・record・class・interface・enum・フィールド・型パラメータの`getPresentation`で独自の`name`を返すようにした（`Lunet.behavior`）。

## 単項マイナス（2026-12-27、Rebuild・Check Modelはユーザー確認済み、入力操作は未確認）

- `NegateExpression`（`-operand`）を追加。Int専用、結果はInt。実行時はオーバーフローを検査する。二項演算子より強く結合する。
- Sandboxの`phase26Negative`（= -10）。

## 式の入力補助（2026-12-27、一部MPS確認）

- **演算子の入力**: 式の右端で`+ - * / % == != < <= > >= && ||`を打つと、その式を左辺にした式に置き換える（例: `x`の後ろで`/`）。
- **整数の入力**: 式の空欄で数字（9桁まで）を打つと整数Literalになる。
- **実装**: `Lunet.editor`にExpressionのTransformationMenuとSubstituteMenu_Contribution。定義の形はMPS付属サンプル（formulaLanguage、agreement、math）に合わせた。
- 検証: XML／ID／registry／参照の整合性のみ。MPSのRebuild・Check Model・実際の入力操作は未確認。
- 優先順位（MPSで`10 - 2 - 3`が5になることをユーザーが確認）: 打った演算子以上の結合の強さを持つ式の右端にいる場合、その式全体を左辺にする（`lunet.mps.InputAssist`、18個の演算子変換から呼ぶ）。`tests/mps/InputAssistTest.java`で入力順7例を確認。式の途中（左辺の末尾）へ弱い演算子を打っても外側へは広がらない。
- 制限: 文字列の後の`+`は整数用の演算になり型エラーになる（文字列連結は別の式）。`x`の左側からの入力、`!`の前置は未対応。

- 追加: 46個の概念に呼び名（`conceptAlias`）を付与し、`true`／`false` の入力候補（`Expression_BoolLiteral`）を追加した。型名を使わずに入力できることは、Rebuild後にユーザーが確認した。
- 追加（MPS未確認）: 残りの36概念に呼び名を付与し、式の後ろで打つ変換を26個追加した（`.trim`などのメソッド名19個と`?:`・`in`・`..`・`[`・`is`・`as`・`concat`）。
- 二度目の追加分は、ユーザーのRebuild・Check Modelで言語定義のエラーなし。式の後ろで打つ変換の実際の入力操作は未確認。

## 実行時エラーの場所表示（2026-12-26）

- 実行中のエラーに、停止した場所を外側から並べて表示する（例: `at main > half > BinaryExpression`）。`run.py`と「Run Lunet File」の両方。
- 表示するのはプログラム上の包含関係で、呼び出し履歴ではない。実行前の検査で出るエラーには付かない。エディタ上の該当ノードへの移動は未対応。
- 検証: Javaテスト。MPS上の表示は未確認（jarの作り直しとRebuildが必要）。

## MPSから直接実行（2026-12-26）

- **済み**: エディタのノード（`SNode`）を写し取る`lunet.mps.SNodeSnapshot`、実行して結果をダイアログに出す`lunet.mps.LunetRunner`（`languages/Lunet.runtime/mps-src/`）、jarを作る`build_jar.py`。
- **検証**: `tests/mps/SNodeSnapshotTest.java`（代役の`SNode`で、保存ファイルからの実行と出力が一致）。実際のMPS上では未確認。
- **MPS**: `Lunet.runtime`にjarをライブラリとして追加し、言語に`intentions`アスペクトの「Run Lunet File」を追加した。File内でAlt+Enterから実行する。
- **MPSで確認**: ユーザーがRebuildと再起動の後、「Run Lunet File」で`main`の実行結果がダイアログに出ることを確認した。未保存の編集が反映されることは未確認。

jarの作り方（引数はMPSのインストール先）:

```powershell
python languages/Lunet.runtime/build_jar.py "<MPSのインストール先>"
```

テストは`lib/lunet-runtime.jar`とMPSの`lib/mps-openapi.jar`をクラスパスに指定してコンパイル・実行し、引数にSandboxのモデルを渡す。ランタイムを変更したらjarを作り直す。

## `this`経路の絞り込みと期待型の拡大（2026-12-26、MPS未確認）

- **`this`の絞り込み**: `if (this.held == null) { return 0 }`の後は、不変フィールドの`this.held`を非nullとして扱う。可変フィールドは従来どおり絞り込まない。
- **期待型**: 戻り値型にだけ現れる型引数を、代入先の型注釈と、型引数を持たない関数の引数（位置・名前付き）からも決める。
- 検証: Javaテスト（`SmartCastRuntimeTest`57件、`GenericNamedArgumentRuntimeTest`10件）、Sandbox CLI（`phase25Narrowed` = 7、`phase25Expected` = 0）、XML／ID／registry・優先順位・変数参照。MPSのRebuild・Check Modelは未確認で、未コミット。
- 未対応: メソッド・コンストラクタの引数からの期待型、generic関数の引数からの期待型。

## Resultの操作（2026-12-26、MPS未確認）

- **追加**: `r.map(f)`（成功値に適用）、`r.mapError(f)`（エラーに適用）、`r.flatMap(f)`（`f`がResultを返す）、`r.unwrapOr(x)`（失敗のときだけ`x`を評価）。対象は型引数のある`Result<T, E>`。`f`はラムダか関数参照。
- **MPS**: `ResultMap`／`ResultMapError`／`ResultFlatMap`／`ResultUnwrapOr`の構造・Editor・型規則。型注釈のないラムダの引数は対象の型引数から決める（MPSでの推論は未確認）。
- 検証: Javaテスト（`ResultRuntimeTest`30件）、Sandbox CLI（`phase24Mapped` = Success(50)、`phase24Flat` = Success(10)、`phase24Error` = Failure(rejected)、`phase24Fallback` = 0）、XML／ID／registry・優先順位・ブロック内の変数参照。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: 型引数のない`Result`への操作、`isSuccess`などの判定。

## 型引数を持つResultと`?`（2026-12-26、MPS未確認）

- **型**: `ResultType`に`typeArguments`（0個か2個）を追加し、`Result<Int, String>`と書けるようにした。引数なしの`Result`はすべてのResultを受け取るが、型引数のある`Result`へは代入できない。
- **構築**: `Success(x)`は`Result<xの型, Nothing>`、`Failure(e)`は`Result<Nothing, eの型>`になる。`Nothing`は決まらない側を表す型で、どの型にも適合する。
- **`?`**: `expr?`（`TryExpression`、エイリアス`try ?`）は、成功なら値を取り出し、失敗ならそのResultを包含する関数の戻り値として返す。関数の中でだけ使え、戻り値型はResultでエラー型が合う必要がある。既定引数、`async`、`defer`の中では使えない。
- **MPS**: 構造・Editor、`typeof`（Success／Failure／`?`）、`subtype_ResultType_arguments`、型引数の個数検査、型パラメータの位置と推論の走査への`Result`の追加、`match`の対象検査を型引数付きにも対応。
- 検証: Javaテスト（新規`ResultRuntimeTest`18件）、Sandbox CLI（`phase23Doubled` = Success(42)、`phase23Rejected` = Failure(negative)）、XML／ID／registry・優先順位。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: 既存の`match`の束縛型をResultの型引数と照合する静的検査、型引数を持たない`Result`への`?`。

## genericなenum（2026-12-08、MPS未確認）

- **宣言と値**: `enum Option<T> { Some(value: T) None() }`。型は`Option<Int>`、値は`Option<Int>.Some(5)`。型引数は常に明示する。型引数は不変で、`out`／`in`は指定できない。上限境界は使える。
- **match**: 束縛の型は、対象の型引数で置換した型を書く（`Option<Int>`なら`Some(v: Int)`）。generic関数の中では型パラメータ（`Some(v: U)`）を書け、引数のenum型から型引数を推論する。
- **MPS**: 構造・Editor（`<…>`）、型パラメータの候補範囲、`EnumType.memberType`のbehavior、型引数の個数と上限の検査、構築引数と束縛の型置換、型パラメータの位置規則の対応。
- 検証: Javaテスト（`EnumRuntimeTest`53件）、Sandbox CLI（`phase22Some` = 5、`phase22None` = 0、`phase22Text` = Phase22Option.Some(x)）、XML／ID／registry・優先順位。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: 値の型引数の推論（`Option.Some(5)`）、variance、型引数の異なる値の比較を静的に診断すること（実行時は等しくない）。

## データを持つ列挙子（2026-12-07、MPS未確認）

- **宣言と値**: `enum Shape { Circle(radius: Int) Rect(width: Int, height: Int) Empty() }`。値は`Shape.Circle(5)`。列挙子のフィールドは型が必須で既定値は持てず、不変。同じenumを再帰的に持てる。表示は`Shape.Circle(5)`。
- **matchでの取り出し**: `Circle(r: Int) => r * r`のように、フィールド順に束縛名と型を書く。束縛はその分岐の中だけで参照できる。束縛を全部省くこともできるが、書く場合は個数と型をフィールドに一致させる。
- **比較**: 同じ列挙子で、すべてのフィールドが等しければ等しい。
- **実装**: 新しいConceptは追加せず、`EnumEntry.fields`と`EnumCase.bindings`に既存の`Parameter`、`EnumValue.arguments`に式を持たせた。MPSは構造・Editor、変数scope（分岐の束縛）、型規則（引数の個数と型、束縛の個数と型、フィールドの重複と既定値）を追加した。
- 検証: Javaテスト（`EnumRuntimeTest`41件）、Sandbox CLI（`phase21Circle` = 25、`phase21Rect` = 12、`phase21Value` = Phase21Shape.Circle(2)）、XML／ID／registry・優先順位。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: 束縛の型の省略、入れ子のパターン、一部の束縛だけを書くこと（genericなenumは後の項目で対応）。

## enumと網羅性つきの`match`（2026-12-07、MPS未確認）

- **宣言と値**: `enum Color { Red Green Blue }`（File直下、列挙子は1つ以上、名前は重複不可）。値は`Color.Red`、型は`Color`。import先のenumも使える。列挙子はデータを持たない。
- **match式**: `match subject as T { Red => ... else => ... }`。結果型`T`は明示する。`else`がなければ、すべての列挙子の分岐が必要で、不足・重複・別のenumの列挙子は診断する。実行時も分岐全体を検査してから、選んだ分岐だけを評価する。nullableな値は対象にできない。
- **その他**: `==`／`!=`は同じenumどうしで比較できる（順序比較は不可）。`is`、nullable、配列、genericの型引数にも使える。表示は`Color.Red`。
- **MPS**: `EnumDeclaration`／`EnumEntry`／`EnumType`／`EnumValue`／`EnumMatch`／`EnumCase`の構造・Editor・scope、`File.visibleEnumEntries`、型規則（自己型、値の所属、分岐の結果型）、`check_EnumMatch_exhaustive`、`check_EnumDeclaration`、比較とimportの名前検査への対応。
- 検証: Javaテスト（新規`EnumRuntimeTest`24件）、Sandbox CLI（`phase20Code` = 2、`phase20Label` = cool、`phase20Same` = true、`phase20Chosen` = Phase20Color.Green）、XML／ID／registry・優先順位。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: `match`の結果型の推論、ブロックを持つ分岐、enum以外の値のパターン、列挙子の一覧取得、`Color.Red`をまとめて入力する補完。

## Phase 2の仕上げ：generic呼出しの引数と期待型推論（2026-12-07、MPS未確認）

- **名前付き・既定引数**: 型引数を明示する呼出しと省略する呼出しの両方で、名前付き引数と既定引数を使える。generic関数の宣言に既定値を書ける。省略した引数にしか現れない型引数は、期待型か明示が必要。
- **期待型からの推論**: 値の引数で決まらない型引数を、型注釈のある変数、return文、式本体の戻り型から決める（例: `val values: Array<Int> = empty()`）。引数で決まった型引数は上書きしない。
- **MPS**: 呼出しの3規則の引数個数の前提を緩め、明示型引数の規則で名前付き引数をパラメータへ対応付け、`check_GenericFunctionCall_argument_count`を追加し、宣言の「既定値は不可」の診断を削除した。推論の2規則は、期待型のある位置では戻り値型にだけ現れる型引数を許す。
- 検証: Javaテスト（`GenericRuntimeTest`67件）、Sandbox CLI（`phase19Named` = 40、`phase19Default` = 41、`phase19Inferred` = 42、`phase19EmptyInts` = []）、XML／ID／registry・優先順位。MPSのRebuild・Check Modelは未確認で、未コミット。

## 型規則の整理：絞り込みの共通化（2026-12-07、MPS未確認）

- `typeof_VariableReference`と`typeof_RecordFieldAccess`に重複していたフロー走査を、`Expression`のbehaviorメソッド`narrowingFact()`へ移した。戻り値は、`is`で確定した型（`Type`）、非nullを示した条件式、または`null`。経路の起点`narrowingRoot()`と一致判定`samePath()`も`Expression`に置き、変数とフィールドで同じコードを使う。
- 2つの型規則は、`narrowingFact()`の結果から型の等式を作るだけになった。型規則モデルは約510KB小さくなり、behaviorモデルは約250KB大きくなった。
- 言語の仕様と実行時の動作は変えていない。
- 検証: Javaテスト（`ArrayTypeRuleTest`は移動先を確認するように更新）、XML／ID／registry・演算子の優先順位。MPSのRebuild・Check Modelと、絞り込みを使うSandbox例の型表示は未確認で、未コミット。

## フィールドの絞り込みとrecord・classの等値比較（2026-12-07、MPS未確認）

- **フィールドの絞り込み**: 変数から始まる不変フィールドの経路（`a.b`、`a.b.c`）を、変数と同じ条件と経路（null検査、`is`、リテラルとの`==`、`?.`連鎖、if・when・while・早期return等）で絞り込む。`a?.b != null`は`a.b`も絞る。`var`フィールド（`MutableField`）を含む経路、`this`から始まる経路は絞り込まない。起点が`var`の場合は、変数の絞り込みと同じ代入の制限に従う。
- **等値比較**: `==`／`!=`は、同じrecord型の値をフィールドの値で（入れ子と配列も含む）、classのインスタンスを同一性で比較する。null同士は等しい。別のrecord型、recordとclass、recordとInt等の比較と、順序比較は拒否する。関数値などを含むrecordは比較できない。
- **MPS**: `RecordFieldAccess`のbehavior（`narrowingRoot`／`samePath`）、`typeof_RecordFieldAccess`へのフロー走査の組み込み（宣言型を型変数に受け、絞り込みがあればnullableを外す）、`check_ComparisonExpression_operands`のrecord・class対応。
- 検証: Javaテスト（`SmartCastRuntimeTest`58件）、Sandbox CLI（`phase18Narrowed` = 42、`phase18RecordsEqual`／`phase18SameObject` = true）、XML／ID／registry・演算子の優先順位。MPSのRebuild・Check Modelは未確認で、未コミット。型変数を待つ`when concrete`の動作はMPS上で確認が必要。
- 未対応: `this`起点の経路と`var`フィールドの絞り込み、record・classの等値比較以外のユーザー定義の比較。

## nullableの比較と`?.`連鎖の絞り込み（2026-12-07、MPS未確認）

- **比較**: `ComparisonExpression`の`==`／`!=`は、同じ型（Int／String／Bool）のnullable同士、またはnullableと非nullを比較できる。両方nullなら等しく、片方だけnullなら等しくない。順序比較`< <= > >=`にnullは使えない。
- **MPSの型検査（新規）**: `check_ComparisonExpression_operands`を追加した。これまで被演算子の型はMPSで検査していなかった。型の違うInt／String／Boolの比較、nullableや文字列・真偽値の順序比較を診断する。
- **絞り込み**: 次の条件は、`?.`連鎖の途中のレシーバがすべてnullでないことを示し、先頭の変数を非nullに絞る。`a?.b != null`（または`== null`の否定）、`a?.b == リテラル`（または`!=`の否定）、`a?.b is T`（Tがnullableでない場合）。`?.`のフィールド参照・メソッド呼出し・関数値呼出し・メソッド参照をたどる。リテラルとの`==`は、変数そのもの（`x == 1`）も非nullに絞る。
- 検証: Javaテスト（`SmartCastRuntimeTest`45件）、Sandbox CLI（`phase17Kept` = 7、`phase17BothAbsent` = true、`phase17AbsentDiffers` = true）、XML／ID／registry整合。MPSのRebuild・Check Modelは未確認で、未コミット。
- 未対応: リテラルでない値との`==`による絞り込み、順序比較による絞り込み（フィールドの絞り込みとrecord・classの等値比較は後の項目で対応）。

## importとモジュール（2026-12-07、MPS未確認）

- **構文**: `ImportDeclaration`（`import other`）を追加。`File`の先頭に置く文で、同じモデル内の別`File`を参照する。
- **公開**: import先の直下の関数（native関数を含む）・record・class・interface。変数と実行文は取り込まない。推移的には公開せず、循環importは許可する。
- **実行時**: 入口の`File`と、直接・間接のimport先を索引する（最大64）。実行するのは入口の文だけ。参照は自分の`File`か直接importした`File`の宣言に限り、importがある`File`では見える名前の重複を拒否する。import先の宣言が定義元の直下の変数を使う場合も拒否する。
- **MPS**: 構造・Editor、`File`のbehavior（`visibleStatements`／`visibleMethods`）、候補scope 16か所を可視宣言へ変更、同一File前提の型規則4か所を「このFileかimport先」へ変更、`check_ImportDeclaration`（位置・自己import・重複・名前の衝突・import先の直下変数の利用）。
- 検証: Javaテスト（新規`ModuleImportRuntimeTest`20件を含む）、Sandbox CLI（`mathLib`をimportした`phase16Triple` = 42、`phase16X` = 7）、XML／ID／registry整合。MPSのRebuild・Check Model・補完・表示は未確認で、未コミット。
- 未対応: 別モデル、定数の公開、非公開の指定、選択import。

## 型引数の推論と未束縛メソッド参照（2026-12-07、MPS未確認）

- **型引数の推論**: 型引数を省略したgenericメソッドの参照は、期待する関数型（変数の注釈、関数型引数、配列操作の関数など）から推論する。Interpreterは引数型を先に照合し、残った型引数だけを戻り型から決め、上限も検査する。期待する関数型がない場合は実行時エラー。MPSは型変数を作って周囲の制約で解く（「型引数の明示が必要」という診断は削除した）。
- **未束縛参照**: `UnboundMethodReference`（`::Type.method`、エイリアス`unbound method ref`）を追加。型はレシーバを先頭の引数にした関数型（`::Counter.increment`は`(Counter) -> Int`、`::Cell<Int>.get`は`(Cell<Int>) -> Int`）。呼び先は呼出しごとに渡されたレシーバの実行時クラスで決まる。genericな型は型引数の指定が必要で、genericメソッドは明示または推論する。
- **MPS**: 構造・Editor・behavior（`substituteWith`の複製）・scope（同じFile内で宣言されたメソッド。所属は型規則で検査する）・`typeof_UnboundMethodReference`を追加。
- 検証: Javaテスト26本（`MethodReferenceRuntimeTest`は37件）、Sandbox CLI（`phase15UnboundCall` = 4、`phase15InferredCall` = 11）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。特に、期待型からの型引数推論がMPSの型検査で解けるかは未確認。
- 未対応: 期待する関数型がgeneric関数の型引数に依存する位置（型引数を省略した呼出しの引数）での推論、`::Type.method`の補完候補を型の所属だけに絞ること。

## メソッド参照の拡張（`?.`・generic・ラムダ受け手、2026-12-06、MPS未確認）

- **`?.`参照**: `SafeMethodReference`（`::receiver?.method`、エイリアス`safe method ref`）を追加。レシーバがnullなら、関数型を基底型に持つ型付きのnull（型は`((..) -> R)?`）になり、`?.()`（`SafeFunctionValueCall`）で安全に呼べる。通常の`::receiver.method`はnullableなレシーバを診断し、実行時もnullなら拒否する。
- **genericメソッド**: `::obj.id<Int>`のように型引数を明示した場合に参照できる（`MethodReference`／`SafeMethodReference`に`typeArguments`を追加）。型引数の個数と上限の検査は通常の呼出しと同じで、型引数はクラスの型引数と合わせて署名と本体の環境に束縛される。型引数なしのgenericメソッド参照は、MPSでも実行時でも診断する（推論の入力となる引数がない）。
- **ラムダ（SAM）のレシーバ**: ラムダ値のSAMメソッドは、ラムダの捕捉環境と実装をそのまま関数値にする（捕捉変数への後の代入が見える）。インターフェースの既定メソッドは、ラムダを`this`に束縛した関数値になる。
- **MPS**: 構造（`SafeMethodReference`、両Conceptの`typeArguments`）、Editor（`<…>`の型引数セル）、scope（`SafeMethodCall.target`の複製）、behavior（`substituteWith`を両Conceptへ複製）、`typeof_MethodReference`の再構築（型引数の個数・上限、`substituteWith`による置換）と`typeof_SafeMethodReference`（結果をnullable関数型にする）。
- 検証: Javaテスト26本成功（`MethodReferenceRuntimeTest`は25件に拡張）、Sandbox CLI（`phase15Generic`／`phase15GenericCall` = 8／`phase15SafeRef`／`phase15SafeCall` = 9）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。型引数のセルは既存の`MethodCall`と同様、空のときは非表示で、作成UIは未実装。
- 未対応: 型引数を省略したgenericメソッドの推論（期待する関数型からの推論を含む）、`::Class.method`のような未束縛メソッド参照。

## メソッド参照 `::receiver.method`（束縛メソッドの関数値化、2026-12-06、MPS未確認）

- **構文**: `MethodReference`（`::receiver.method`、エイリアス`method ref`）を追加。レシーバ式を一度だけ評価し、そのオブジェクト／recordに束縛したメソッドを、メソッド宣言の引数型・戻り型を持つ`FunctionType`の関数値にする。`val step = ::counter.increment`、`items.map(::obj.read)`のように、関数型の期待位置や配列操作の引数に使える。
- **実行時**: 呼出し先はレシーバの実行時クラスで決まる（仮想ディスパッチ。親クラスのメソッドを指定しても子のoverrideが呼ばれる）。レシーバのクラス型引数の束縛も保持し、署名はそれで置換する（`Cell<Int>`の`get`は`() -> Int`）。参照後にレシーバ変数を再代入しても束縛済みのオブジェクトは変わらず、状態の変更は共有される。レシーバがnull、メソッドがレシーバに属さない、既定引数付きメソッドは実行時エラー。
- **MPS**: 構造・Editor・scope（`MethodCall.target`と同じ候補。制約を複製）・`typeof_MethodReference`を追加。型規則はレシーバ型から型パラメータの上限・交差型の先頭成分を辿り、`SafeMethodCall`と同じ所属検査（継承・実装の連鎖）を行ったうえで、`ClassType`／`RecordType`／`InterfaceType`の`memberType`で引数型・戻り型を置換して`FunctionType`にする。nullableなレシーバ、genericメソッド、既定引数は診断する。
- **Interpreter**: `Interpreter.createMethodReference`が参照値を作り、`TypeInference.methodReferenceType`が静的型を返す。呼出しは既存の`FunctionValueCall`と配列操作をそのまま使う。
- 検証: Javaテスト26本（新規`MethodReferenceRuntimeTest`12件を含む。仮想ディスパッチ、状態共有、再代入に対する束縛、型引数置換、型・個数の不一致、配列`map`、null・所属外・generic・既定引数の拒否）、Sandbox CLI（`phase15Bound`／`phase15First` = 2／`phase15Second` = 3）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: 既定引数付きメソッド、`::Class.method`のような未束縛メソッド参照（`?.`・genericメソッド・ラムダのレシーバは「メソッド参照の拡張」で対応）。

## null比較による絞り込み（2026-12-06、MPS未確認）

- **構文**: `NullCheckExpression`（`x == null`／`x != null`、エイリアス`null check`）を追加。Boolを返し、実行時は評価結果が`null`かどうかで比較する。既存の`ComparisonExpression`は変更していない（null型を持たない）。オペランドはnullable型か型パラメータでなければ診断する（`check_NullCheckExpression_operand`）。
- **絞り込み**: `x != null`が真、または`x == null`が偽の経路で、`x`の型からnullableの包みを外す。`!`・`&&`・`||`・if／else・when・while・短絡右辺・早期return／break／continue・先行whenは既存のSmart Castと同じ経路で働き、ローカルvarの書込み範囲の規則も共通。MPSは`typeof_VariableReference`の`nullNarrowed`と、宣言型を待つWhenConcreteで、`T?`なら基底型、そうでなければ元の型を`x`の型にする。`is`による絞り込みが先にあればそれを優先する。
- **Interpreter**: `TypeInference.refinedType`が「非null」の目印を返し、宣言型（注釈または初期値から推論した型）のnullable包みを外す。
- 検証: Javaテスト25本成功（`SmartCastRuntimeTest`を拡張。絞り込めない場合の型推論失敗も確認）、Sandbox CLI（`phase14NullPresent` = 42）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: nullable型のフィールドの絞り込み（nullable同士の比較と`?.`連鎖は後の項目で対応）。

## Smart Castの拡張（2026-12-06、MPS未確認）

- **while本体**: `while (x is T)`の本体では`x`をTとして扱う。
- **break／continue**: 先行ifの枝の最後が`break`／`continue`でも、`return`と同様に「抜ける枝」とみなし、同じBlockの後続文の条件事実に使う。
- **先行when**: `when`の先頭から連続して抜ける（直接のreturn／break／continue）枝について、その枝の条件が偽である事実を後続文に伝える。抜けない枝が現れたらそれ以降の枝は使わない（先行の枝が実行された経路では後続の条件が不明なため）。
- **varの書込み位置**: 一度でも代入されるvarも、ローカル（Block内で宣言）なら、事実の有効範囲（そのif・when・while・`&&`／`||`、またはBlock）の内側に代入がない場合に絞り込める。範囲内に代入がある、ラムダを越える、またはFile直下のvar（関数呼出しで代入され得る）の場合は絞り込まない。
- **MPS**: `typeof_VariableReference`に、while分岐、break／continue、先行when、範囲内の代入の走査（`levelAssignment`）、ラムダ越えの停止（`lambdaCrossed`）を追加。Interpreter側の型引数推論（`TypeInference.refinedType`）も同じ条件。ただしJava側の先行whenの枝の終了判定は入れ子のif／whenも辿る（MPSは直接の最後の文だけ）。
- 検証: Javaテスト25本成功（`SmartCastRuntimeTest`を拡張）、Sandbox CLI（`phase13Prefix`／`phase13While`／`phase13Flow`を追加）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。
- 未対応: ループの継続条件を越える精密なフロー解析、`do-while`と`for`の条件、`null`比較による絞り込み、先行whenのelse枝の事実。

## 関数参照 `::name`（native関数の関数値化、2026-12-06、MPS未確認）

- **構文**: `FunctionReference`（`::function`）を追加。File直下の、genericでなく既定引数もない関数（通常の関数とnative関数の両方）を、宣言した引数型・戻り型の`FunctionType`を持つ関数値にする。`val f = ::nativeMax`、`[4, 9, 16].map(::nativeIsqrt)`のように、関数型の期待位置や配列操作の引数に使える。
- **実行時**: 関数値はグローバル環境を捕捉し、通常の関数は本体を、native関数は登録済みホスト関数を呼ぶ（`FunctionValueCall`と配列操作の両方）。ホスト関数は呼出しごとにステップを1消費し、戻り型を検査する。generic関数・既定引数付き・File外の関数は参照できない。
- **MPS**: 構造・Editor・scope（`FunctionCall.target`と同じFile直下の関数）・`typeof_FunctionReference`（宣言から`FunctionType`を作る。generic・既定引数は診断）を追加。
- 検証: Javaテスト25本成功（`NativeLibraryRuntimeTest`を拡張）、Sandbox CLI（`phase11Roots`／`phase11Ref`／`phase11Applied`）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。

## 標準関数の拡張（2026-12-06、MPS未確認）

- **型記述**: `NativeFunction`のパラメータ型・戻り型を、`Int`／`String`／`Bool`／`Array<T>`（Tは前3つか入れ子の配列）の文字列で表す。読込時は宣言した型を同じ形に直して完全一致を要求する（`Array<Int>`と`Array<String>`は別）。
- **追加した標準関数**
  - 配列: `array.sum`／`max`／`min`／`mean`（空配列と桁あふれはエラー）、`array.indexOf`、`array.take`／`drop`、`array.rangeOf(from, to)`（最大10,000要素）
  - 文字列: `string.toInt`（不正はエラー）、`string.count`、`string.words`、`string.lines`
  - 乱数: `random.next(seed)`、`random.between(seed, lo, hi)`、`random.shuffle(seed, values)`。シードを引数に取り、同じシードなら同じ結果になる決定的な関数（xorshift32）で、状態や時計を持たない。
  - 日付: `time.isLeapYear`、`time.daysInMonth`、`time.dayOfWeek`（月曜=0）、`time.daysBetween`（年月日×2）。暦計算だけで現在時刻は読まない。不正な日付はエラー。
- 未対応: 現在時刻・乱数の状態・入出力など副作用のある関数、record・関数型を扱うホスト関数。
- 検証: Javaテスト25本成功（`NativeLibraryRuntimeTest`を拡張）、Sandbox CLI（`phase10Sum`／`phase10Leap`を追加）。MPSの構造・型規則は変更していない（`native fn`の宣言は既存のまま）。MPSのRebuild・Check Modelは未確認で、Sandboxの追加例は未コミット。

## 標準ライブラリのcallable抽象（2026-12-06、MPS未確認）

- **方針**: ホスト関数は`NativeFunction` SPI（`symbol`・パラメータ型・戻り型・`call`）と`NativeLibrary`（明示登録の不変レジストリ）だけで公開する。Java reflectionによる暗黙公開はしない。標準の登録は`NativeLibrary.standard()`にあり、`Interpreter.withNatives`でホストが`with(...)`で拡張できる（重複シンボルは拒否）。
- **言語側**: `NativeFunctionDeclaration`（`native fn name(params): Type = "symbol"`）を`FunctionDeclaration`のサブConceptとして追加。本体を持たず、ふつうの関数と同じ`FunctionCall`・型規則で呼ぶ。実行時はFile読込時に、シンボルの存在、パラメータ数・型、戻り型、本体なし、非genericを検査し、呼出しでは引数の型検査後にホスト関数を呼んで戻り型も検査する（ステップ予算を1消費）。
- **標準関数**（Int／String／Boolの範囲）: `math.max`／`math.min`／`math.clamp`／`math.pow`（桁あふれ検査）／`math.gcd`／`math.isqrt`、`string.reverse`／`string.padStart`／`string.isDigits`。
- **MPS**: 構造・Editor・`check_NativeFunction_declaration`（シンボル必須、本体なし、非generic）。シンボルの存在はMPSでは検査せず、読込時の実行側検査に任せる。
- 未対応: 関数値としての参照、配列・record・関数型を扱うホスト関数、Random・日時・入出力などの副作用を持つ関数。
- 検証: Javaテスト25本成功（`NativeLibraryRuntimeTest`を追加）、Sandbox CLI（`phase10Max`／`phase10Pad`）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。

## generic型 段階9: 依存境界と複数境界（2026-12-06、MPS未確認）

- **構造**: `IntersectionType`（`left` & `right`、右結合で3つ以上）を追加。型パラメータの上限境界`T: A & B`は、この型を`upperBound`に置く。Editorは`[left] & [right]`で、型スロットで`&`を入力して作る。部分は`class`／`record`／`interface`型だけで、型パラメータの上限境界の位置以外では診断する（`check_IntersectionType_parts`）。
- **依存境界**: 上限境界は同じ宣言の型パラメータ（自身を含む）を型引数などの中に含められる（`T: Cmp<T>`、`B: Array<A>`）。型パラメータそのものを境界にすること（`T: U`）は従来どおり診断する。実行時は、すべての型引数が決まってから境界を置換して検査する（`TypeArguments.bind`）。
- **複数境界（実行時）**: 型引数はすべての部分を満たす必要がある。転送された型パラメータは、各部分について自身の境界のいずれかがそれを保証する必要がある（型パラメータを含む部分は検査しない）。
- **MPS**: `IntersectionType`は`subtype_Intersection_parts`（部分を上位型とする）と`subtype_Type_intersection_expected`（`X <= A & B`を`X <= A`かつ`X <= B`へ置換）で扱う。明示した境界の検査（Record／Class／Interface型、GenericFunctionCall、MethodCall、SafeMethodCall）は、境界を型引数で置換してから比較する。境界経由のメンバー解決は、`A & B`の最初の部分で行う。
- 制限: 2番目以降の部分に由来するgenericメンバーのMPS型置換は未対応（非genericのメンバーは通る）。`typeof_GenericFunctionCall_inferred`（一部明示）には推論境界の診断を追加していない。
- 検証: Javaテスト24本成功（`BoundIntersectionRuntimeTest`を追加、`TypeBoundRuntimeTest`の自己参照境界の期待を更新）、Sandbox CLI（`phase9Sealed`／`phase9BothResult`／`phase9FirstResult`）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。

## generic型 段階8: 安全メソッド呼出しのRecordType受け手（2026-12-06、MPS未確認）

- `typeof_SafeMethodCall`に、generic recordを受け手とする置換分岐を追加（class分岐の複製）。非generic用の生の型の等式は、generic recordのメソッドでは適用しない。
- 検証: Javaテスト23本成功、XML／ID／registry整合。MPSのRebuild・Check Modelは未確認で、未コミット。

## generic型 段階7: generic recordのメソッド／interface実装・境界経由のメンバー解決など（2026-12-06、MPS未確認）

- **generic recordのメソッド／interface実装（実行時）**: 「Generic records do not support methods or interfaces」の拒否を外し、record値の型引数でinterface適合（`is`・代入）とメソッド呼出しの置換を行う。`GenericRecordMethodRuntimeTest`とSandbox `Cargo<X>`（`phase8Cargo`／`phase8CargoRead`）で確認。
- **generic recordのメソッド／interface実装（MPS）**: `method_typeof_FunctionCall`にRecordType受け手の置換分岐を追加（generic recordのメソッドには生の型を等式にしない）。`subtype_Record_declared_interfaces`は宣言したinterfaceを`memberType`で型引数置換して返す。SafeMethodCallのRecordType受け手は未対応。
- **境界経由のメンバー解決（MPS）**: フィールド参照・安全フィールド参照・メソッド呼出し・安全メソッド呼出しの受け手が`T: Box<Int>`のような型パラメータのとき、受け手を上限境界へ置き換えてから型引数置換する（13か所のWhenConcreteの先頭に境界解決を追加）。
- **推論呼出しの境界診断（MPS）**: 段階6の「型パラメータを含まない境界のみ」を、`substituteWith`（メソッドは受け手の型引数置換も）で置換した境界との不等式に拡張。なお型パラメータを含む境界の宣言自体は従来どおり「Dependent type parameter bounds」で診断される。
- **多段継承の構築検査（MPS）**: `depth5`〜`depth7`を追加し、継承が最大6段のclassまで構築引数を検査する。7段以上は実行時検査のみ。
- 検証: Javaテスト23本成功、Sandbox CLI成功（phase8Cargo／phase8CargoRead）、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。

## generic型 段階6: generic fun interface・多段継承の構築検査・推論呼出しの境界（2026-12-06、MPS未確認）

- **generic fun interface（実行時）**: `FunctionalInterfaceDeclaration`の型パラメータ拒否をやめ、ラムダ値が書かれた型引数を保持する（`LambdaValue.typeArguments`）。署名照合は契約の型を型引数で置換して行い、省略したラムダ引数の型も置換後の型を使う。メソッド呼出しは型引数の束縛でSAMと既定メソッドを評価し、型検査（`is`・代入）は型引数をvariance付きで比較する。`GenericFunInterfaceRuntimeTest`（アサーション追加）とSandbox `phase7Mapper`／`phase7Mapped`で確認。
- **generic fun interface（MPS）**: `FunctionalInterfaceDeclaration`のEditorに`<T, R>`を追加し、`check_Lambda_contextual_signature`のSAM契約の型を`subject.type.memberType(...)`で置換してから比較する。
- **多段継承の構築引数検査（MPS）**: `check_InheritingClassConstruction_depth3_arguments`と`depth4`を追加（継承2段・3段まで）。4段以上の継承は実行時検査のみ。
- **推論呼出しの境界診断（MPS）**: 型引数を推論する`FunctionCall`・`MethodCall`・`SafeMethodCall`の型規則に、型パラメータを含まない上限境界との不等式（推論した型変数 ≦ 境界）を追加。型パラメータを含む境界は実行時検査のまま。
- 検証: Javaテスト22本成功、Sandbox CLI実行成功、XML／ID／registry整合。MPSのRebuild・Check Model・表示は未確認で、未コミット。

## generic型 段階3c: genericメソッド呼出しの境界診断（2026-12-06、MPS未確認）

- `Lunet.typesystem.mps`に`check_MethodCall_type_bounds`と`check_SafeMethodCall_type_bounds`を追加しました。明示した型引数を、対応する型パラメータの上限境界と不等式で比較します（`check_ClassType_argument_bounds`と同じ方式）。型引数を省略した呼出し（推論）は対象外で、実行時に検査します。
- 未確認: MPSでのRebuild・Check Model。既存のgenericメソッド例に赤線が出ないか確認が必要です。未コミットです。

## generic型 段階2h: 継承するclassの構築引数のMPS検査（2026-12-06、MPS未確認）

- `Lunet.typesystem.mps`に`check_InheritingClassConstruction_arguments`を追加しました。直接のsuperTypeを持ち、そのsuperClassがさらに継承しない`ClassConstruction`について、引数を継承フィールド→自身のフィールドの順に対応させ、`type.memberType(field.type)`との不等式で検査します。型引数が省略された構築（推論）は対象外です。
- 未対応: 継承が2段以上のclass（実行時検査のみ）。
- 未確認: MPSでのRebuild・Check Model。既存Sandboxの継承例（`phase3`の`NamedCell`など）に新しい赤線が出ないか確認が必要です。未コミットです。

## generic型 段階4b: MPSのvariance型規則（2026-12-06、MPS未確認）

- `Lunet.typesystem.mps`に`InequationReplacementRule`を3つ追加しました（`subtype_ClassType_variance`／`subtype_InterfaceType_variance`／`subtype_RecordType_variance`）。同じ宣言を指す型どうしの比較だけ`isApplicableClause`（MPSのsrcで確認した`IsReplacementRuleApplicable_ConceptFunction`）で対象にし、型引数ごとに`out`は共変、`in`は反変、無印は等式で比較します。
- 宣言が異なる場合は従来の`SubtypingRule`（宣言した継承）を使います。
- 未確認: MPSでのRebuild・Check Model。`Source4<Int>`を`Source4<Any>`へ代入する例の確認は戻ってから行います（Sandboxは未変更）。

## 文字列・配列の操作: repeat／split／join（2026-12-06）

- 新Concept `StringRepeat`（`"ab".repeat(3)`）、`StringSplit`（`"a,b".split(",")`、結果はArray<String>）、`ArrayJoin`（`words.join("-")`）。結果の長さは100万文字まで、repeatの回数は0以上、splitの区切りは空文字不可。
- Interpreter／型推論とテスト（StringArrayOpsRuntimeTest 13 assertions）は成功。全21テスト成功。
- MPS: structure／Editor／型規則とSandbox例（phase6Repeat、phase6Split、phase6Join）を追加済み。**MPSのRebuild／Check Modelは未確認**のため、これらのモデル変更は未コミット。

## generic型 段階5: 構築時の型引数の省略（2026-12-06）

- Interpreter: `Box(1)`、`Cell("c")`のように型引数を省略したrecord／class構築で、コンストラクタ引数の型から型引数を推論する（genericな関数呼出しと同じ規則。継承するclassは明示が必要）。型だけの利用（注釈など）では引き続き型引数が必須。
- MPS: 型規則（型変数による推論）とSandbox例（phase5Box、phase5Cell）を追加済み。**MPSのRebuild／Check Modelは未確認**のため、型規則とSandboxの変更は未コミット。
- 検証: 全20テスト成功（GenericClassRuntimeTest 65、GenericRecordRuntimeTest 15）。

## generic型 段階4: 宣言側のin／out（構造・実行、2026-12-05）

- structure／Editor: TypeParameterのサブConcept `OutTypeParameter`（別名out）と`InTypeParameter`（別名in）。型パラメータ欄で`out`／`in`を入力して作る。
- Interpreter: 部分型・`is`・代入の型引数をvarianceに従って比較（out=共変、in=反変、指定なし=不変）。宣言の検査（outは出力位置だけ、inは入力位置だけ、varフィールドと配列要素は不変位置、関数型の引数位置で反転）。
- 検証: 構造チェックと全20テスト成功（GenericClassRuntimeTest 62 assertions）。Sandboxにout付きrecordの例（phase4OutBox=Source4(5)）。MPSのRebuild、Check Modelのエラー、Sandbox表示はユーザーが確認（段階3bの型規則の誤りを修正後）。
- 未対応: **MPSの型規則**。MPSはvarianceによる部分型を認めず、不変として扱う（`Source4<Int>`を`Source4<Any>`に代入するとエラー）。宣言位置の検査も実行時のみ。InequationReplacementRuleの適用条件のIDを確認できていないため、MPS側の追加は見送り。

## generic型 段階3b: genericメソッドの型規則（2026-12-05）

- behavior: MethodCall／SafeMethodCallにsubstituteWithを追加。型規則はgenericメソッドの呼出しで型引数を型変数（または明示指定）にし、受け手の型引数を置換してから引数と戻り値を照合する。型引数の個数を診断する。
- genericメソッドの呼出しでは、境界の静的診断と所属の追加診断は行わない（実行時に検査）。
- Sandbox: Pair<T>.pick<U>の例（phase3Picked=text、phase3PickedInt=3、phase3PickedExplicit=a、phase3SafePicked=s）。
- 検証: 構造チェック、全20テスト、Sandbox実行は成功。MPSのRebuild、赤線、Check Modelはユーザーが問題なしと確認（3aを含む）。

## generic型 段階3a: genericメソッド（構造・実行、2026-12-05）

- structure／Editor: MethodCall／SafeMethodCallに型引数を追加し、メソッド宣言と呼出しに`<...>`を表示。型パラメータとscopeは関数から継承。
- Interpreter: 型引数の推論と明示指定、受け手classの型引数との併用、安全呼出し。値引数の評価前に型引数と境界を確定する。
- 検証: 構造チェックと全20テスト成功（GenericClassRuntimeTest 49 assertions）。MPSのRebuildはユーザーがエラーなしを確認。表示は未確認。
- 未対応: MPSの型規則とSandbox例（段階3b）。abstract／overrideのgenericメソッド。

## 空のリストと余分な空白の整理（2026-12-05）

- 空のリストの`<< ... >>`を、空白の編集セルに変更。型引数・型パラメータが空のときの余分な空白、型パラメータの上限が無いときの空白、`override name`と`fn`の間の余分なセルを除いた。
- Editorのみの変更。MPSでの表示はユーザーが確認し、問題なし。

## generic型 段階2g: generic interfaceの型規則（2026-12-05）

- behavior: InterfaceType.memberTypeを追加。ClassTypeは実装interfaceの型パラメータもたどる。部分型規則は置換後のinterfaceを返す。
- 型規則: interfaceメソッドの呼出し／安全呼出しの置換、InterfaceTypeの型引数の個数・境界診断。
- Sandbox: Source<E>／Holder<X>の例（phase3HolderRead=5、phase3SourceRead=4、phase3SafeSourceRead=4）。
- 検証: 構造チェック、全20テスト、Sandbox実行は成功。MPSで一時的に3箇所に部分型の赤線が出たが、再読込後に消えたことをユーザーが確認（原因は特定していない）。切り分け用の一時例は削除済み。Check Modelはエラーなしをユーザーが確認。

## generic型 段階2f: generic interface（構造・実行、2026-12-05）

- structure／Editor／scope: InterfaceDeclaration.typeParameters、InterfaceType.typeArguments、interface内の型パラメータ。
- Interpreter: 実装interfaceの型引数への対応表、override署名・フィールド／メソッド型の置換、部分型、is、型引数推論。interfaceを実装するgeneric classにも対応。
- 検証: 構造チェックと全20テスト成功（GenericClassRuntimeTest 38 assertions）。MPSのRebuildはユーザーがエラーなしを確認。表示は未確認。
- 未対応: MPSの型規則、型引数の個数・境界診断、Sandbox例（段階2g）。generic fun interface。

## generic型 段階2e: 継承越しの型置換（MPS、2026-12-05）

- behavior: ClassType.argumentForが祖先の型パラメータをsuperTypeをたどって置換する（inheritedArgument、訪問済みclassで停止）。部分型規則は置換後のsuperTypeを返す。
- 継承するclassの構築引数の型検査はMPSでは行わない（実行時に検査）。
- Sandbox: IntCell、NamedCell<V>の例（phase3SubField=4、phase3SubMethod=5、phase3NamedText=Lunet、phase3ParentValue=3）。
- 検証: 構造チェック、全20テスト、Sandbox実行は成功。MPSのRebuild、赤線、Check Modelはユーザーが問題なしと確認。

## generic型 段階2d: genericクラスの継承（実行のみ、2026-12-05）

- Interpreter: `extends Base<Int>`と`extends Base<V>`に対応。祖先の型引数への対応表を作り、フィールド、メソッド引数・戻り値、override署名、is／代入、型引数推論、安全アクセスで置換する。
- 検証: 全20テスト成功（GenericClassRuntimeTest 27 assertions）。
- 未対応: MPSの型規則（継承越しの置換）とSandbox例（段階2e）、generic interface、interfaceを実装するgeneric class。MPSでの確認は未実施。

## 記号まわりの空白の整理（2026-12-05）

- 全Editorで、定数セルの前後の余分な空白を除き、`.`／括弧／`[ ]`／`< >`／カンマ／nullableの`?`に間隔指定を追加。文字列とテンプレート本文は対象外。
- ノードと参照は保持。MPSでの表示はユーザーが確認し、問題なし。

## ラムダ表示の簡素化（2026-12-05）

- 未入力のラムダ型・引数型・戻り値型の欄を空白の編集セルにし、`<no ...>`表示を無くした。型が無いときの`:`は戻り値型と、ラムダ引数で非表示。関数の引数の`:`は従来どおり表示する。
- 配列操作でラムダを渡すときは`.map { ... }`の形で表示する。Editorのみの変更で、表示はユーザーが確認。

## 配列の高階操作 2: fold／any／all／find（2026-12-05）

- ArrayFold（`xs.fold(初期値, f)`）、ArrayAny／ArrayAll、ArrayFind（結果はT?）を追加。any／all／findは結果が決まった要素で打ち切る。
- ラムダの型規則の注釈省略許可に4つの親を追加（map／filterの漏れを踏まえ、5箇所すべてを確認）。
- Sandboxにphase4Any=true、phase4All=false、phase4Found=3、phase4Sum=10を追加。
- Javaテスト（ArrayHigherOrderRuntimeTest 25件）とCLIは成功。MPSで赤線がないことをユーザーが確認。

## 配列の高階操作 1: map／filter（2026-12-05）

- 修正: MPSで5つのラムダに「Cannot infer lambda parameter type」。ラムダの型規則が期待型なしの注釈省略をgeneric呼出しだけに許していたため、ArrayMap／ArrayFilterを追加（5箇所）。修正後にエラーが消えたことをユーザーが確認。

- ArrayMap／ArrayFilter（`xs.map(f)`、`xs.filter(f)`）を追加。ラムダの引数は配列の要素型から推論する。元の配列は変更せず、要素順に適用する。
- Sandboxにphase4Mapped=[10, 20, 30, 40]、phase4Filtered=[3, 4]、phase4Chained=[9, 16]、phase4Labelsを追加。
- Javaテスト（ArrayHigherOrderRuntimeTest 11件）とCLIは成功。MPSでの型推論はユーザー確認待ち。
- 次: fold／any／all／find（map／filterの推論をMPSで確認した後）。

## 文字列テンプレート（2026-12-05）

- StringTemplate（表示`$"..."`）とTemplateText／TemplateExpression（`${ }`）を追加。結果はString。値はprintと同じ形式で左から一度ずつ評価し、1,000,000文字を上限とする。
- Sandboxにphase4Greetingを追加。Javaテスト（StringTemplateRuntimeTest 10件）とCLIは成功。MPSで表示と入力に問題がないことをユーザーが確認。
- 次: 配列の高階操作（filter／map等）。

## generic型 段階2c: classの安全呼出しと??=（2026-12-05）

- generic classの安全フィールドアクセス、安全メソッド呼出し（引数と戻り値）、field ??=の型を受け手の型引数で置換。所属・可変性の検査は従来どおり。
- Sandboxにphase3SafeCellField=5、phase3SafeCellGet=5、phase3SlotItem=9を追加。Sandboxの役割の所属とregistry indexの重複を確認。
- Javaテストと CLI は成功。Interpreterの変更なし。MPSのモデル検査エラー0件をユーザーが確認。

## generic型 段階2b: generic classの型規則（2026-12-05）

- ClassType.memberTypeをbehaviorに追加。generic classのフィールド参照・代入、メソッド呼出しの引数と戻り値を受け手の型引数で置換。
- 構築引数の型検査（check_GenericClassConstruction_arguments。非genericのclassは従来どおり実行時検査）、型引数の個数・境界の診断を追加。
- Sandboxにgeneric class Cellの例（phase3CellResult=6、phase3CellText=Lunet）を追加。
- 未対応: 安全フィールド／安全メソッド呼出しと??=の型置換、generic class／interfaceの継承。
- Javaテストと CLI は成功。MPSのモデル検査エラー0件をユーザーが確認。

- 修正: Sandboxのregistryでclassとrecordの役割が同じ短縮indexになり、MPSで「役割がConceptに属さない」等の9エラー。class側のindexを分離。以後Sandbox編集後はindex重複と役割の所属も確認する。

## generic型 段階2a: generic class（2026-12-05）

- ClassDeclaration.typeParameters／ClassType.typeArguments、Editor、型パラメータのscope、位置検査を追加。
- Interpreter: 型引数を指定した構築、フィールドの読み書きとメソッドの引数・戻り値の型置換、is／代入の型引数一致（不変）、ClassTypeを含む型引数推論。
- 制限: 継承とinterface実装を持たないclassのみ。generic classの継承・実装・派生は実行時に拒否。generic interfaceは未対応。
- 未対応（次段階）: フィールド参照・構築・メソッド呼出しのMPS型規則、個数・境界の診断、Sandbox例。
- Javaテスト（GenericClassRuntimeTest 12件を含む）成功。MPSのRebuildがエラーなしであることをユーザーが確認。

## 呼出し規則の型置換の集約 2〜3/3（2026-12-05）

- 実験: 推論規則の戻り値型をbehaviorで置換し、MPSで推論の例が正しく型付けされることをユーザーが確認（型変数のコピーで推論が保たれる）。
- 推論する2規則の戻り値型・引数型の置換もbehavior呼出しに統一。型引数を決定する引数の探索にrecordの型引数を追加。InterpreterもRecordType同士の型引数を照合。
- 各規則にあった置換ループ内の所属違い／欠落の診断は無くなった。
- Sandboxにphase3InferredUnbox=41、phase3InferredUnboxText=Lunet、phase3InferredPlus=82を追加。
- Javaテストと CLI は成功。推論の例がMPSで赤線なしであることをユーザーが確認。

## 呼出し規則の型置換の集約 1/3（2026-12-05）

- GenericFunctionCall.substituteをbehaviorに追加し、typeof_GenericFunctionCallの戻り値型・引数型の置換ループを呼出しへ置き換えた。record型引数内の型パラメータも置換する。T?へnullableを指定した場合の二重nullableは畳む。
- 型パラメータの位置検査にRecordTypeの型引数を追加。Sandboxにphase3Unboxed=41を追加。
- 置換ループ内にあった「Type parameter does not belong to the generic function」「Missing nested signature type」の診断はこの規則から無くなった（所属はscopeとtypeof_TypeParameterTypeで制約）。
- 未対応: 型引数を推論する2規則（型変数を扱うためbehaviorでのコピーが安全か未確認）。推論呼出しではBox<T>の引数を使えない。
- Javaテストと CLI は成功。MPSのモデル検査エラー0件をユーザーが確認。

## generic型 段階1c: コピー更新・安全アクセス・境界診断（2026-12-05）

- コピー更新の値と安全フィールドアクセスの結果を受け手の型引数で置換。型引数が宣言の上限境界を満たすことを不等式で検査（check_RecordType_argument_bounds）。
- Sandboxにphase3UpdatedBoxValue=8、phase3SafeBoxValue=41、phase3NumberBoxValue=6を追加。
- 持ち越し: Box<T>を引数に取るgeneric関数（型引数の推論・明示指定ともMPSの呼出し規則が型置換できない）。呼出し規則の置換をbehaviorへ集約する作業が先に必要。
- Javaテストと CLI は成功。MPSのモデル検査エラー0件をユーザーが確認（負例の診断は未報告）。

## generic型 段階1b-2: 構築の型検査とSandbox例（2026-12-05）

- record構築の引数をRecordType.memberTypeで置換した型で検査。型引数の個数不一致を診断（check_RecordType_type_arguments）。
- Sandboxにgeneric record Boxの例を追加。phase3IntBoxValue=42、phase3StringBoxValue=Lunet。
- 未対応: 型引数の境界の静的診断（実行時は検査する）、コピー更新と安全アクセスの型置換、Box<T>型の引数からの型引数推論。
- Javaテストと CLI は成功。MPSでBoxの例がエラーなしであることをユーザーが確認（型違い・個数不一致の負例は未報告）。

## generic型 段階1b-1: 型置換とフィールド参照（2026-12-05）

- Lunet.behavior.mpsにRecordType.memberType／argumentForを追加（ユーザーがMPSで作った呼び出し例の保存形式を使用）。
- recordフィールド参照の型を受け手の型引数で置換。recordのフィールド型での型パラメータを診断対象から除外。
- 未対応（1b-2）: 構築引数の型置換、型引数の個数・境界の診断、コピー更新・安全アクセスの置換、Sandbox例。
- MPSでの生成・コンパイル・型推論はユーザー確認待ち。

## generic型 段階1a: record Box<T>（2026-12-05）

- 構造: RecordDeclaration.typeParameters、RecordType.typeArguments。Editorと、record型パラメータを候補に含めるscopeを追加。
- Interpreter: 明示型引数での構築、境界検査、フィールドの型置換、is／代入での型引数の一致（不変）、コピー更新、安全アクセス、generic関数内での型引数の転送。
- 未対応: record の型規則（1b）、Sandbox例（1b）、generic recordのメソッド／interface実装、`Box<T>`型の引数からの型引数推論、class／interface。
- 検証: Javaテスト789 assertions（GenericRecordRuntimeTest 15を追加）と構造チェック成功。MPS Rebuild／表示は未確認。型規則が未対応なので、MPSでgeneric recordを書くと診断が出る。

## MPSモデル検査エラー0件を確認（2026-12-05）

- ユーザーのMPS 262で生成前モデル検査のエラーが0件になったことを確認（InfoとWarningは未対応）。
- 未確認: 未確定の配列要素型／ラムダ引数型の診断が出ること、2.14〜2.17の補完・負例診断・UI操作。generic型の実装は設計の承認待ち。

## モデル検査エラーの修正 第3段（2026-12-05）

- 第2段後は10エラー（ユーザー確認）。すべてRuntimeTypeVariableへの参照が原因（言語の未importとscope外）。
- 未確定型の判定を「計算された型がLunetのTypeではない」に変更し、追加したtpd4のimportを削除。
- Javaテスト成功。MPSでの再検査と、未確定の配列要素型／ラムダ引数型の診断が出ることはユーザー確認待ち。

## モデル検査エラーの修正 第2段（2026-12-05）

- 第1段後の再検査で322→38エラー（ユーザー確認）。生成後のログに例外なし。
- 型指定のないノードを受ける9変数の型指定を外した。検査ルール2つのtypeofを`.type`へ、isRuntimeTypeVarを`isInstanceOf(RuntimeTypeVariable)`へ変更。FunctionLambdaExpression.typeがNullableTypeかを調べる到達不能な分岐を削除。
- Javaテスト成功。MPSでの再検査・Rebuildと、未確定の配列要素型／ラムダ引数型の診断が出ることはユーザー確認待ち。

## モデル検査エラーの修正 第1段（2026-12-05）

- モデル検査は322エラー。うちfinal不足264、括弧10、候補scopeの未キャスト10を対象に修正。
- whenConcrete内で使う変数10個をfinal化し、再代入する5個は直前にfinalの複製を置いて参照させた。否定5か所に括弧を追加。5つのscopeでcontextNodeをasキャスト。
- 未対応: node<Type>への型不一致22、検査ルール内のtypeof 10、比較不能6。
- Javaテストは成功。MPSでの再検査・Rebuildはユーザー確認待ち。

## forの境界型エラーと残りのレイアウト（2026-12-05）

- Quotation置換後のMPS Rebuildは成功し、ログにコンパイルエラーと型規則の例外は無かった。
- forの反復対象をArray<E>と等置していたため、`T: Array<Int>`の受け手が型不一致になった。部分型の不等式へ変更。
- cellLayout未指定だった14のEditor（forなど）にインデントレイアウトを指定。
- MPSの保存でモデル内の短縮index・一部の長いノードID・constraintsのimport indexが正規化されたため、ArrayTypeRuleTestの参照を追随。`.build/`の過去の編集スクリプトは古いIDを前提とするので再実行しない。
- 修正後のMPS Rebuild／表示確認はユーザー確認待ち。

## 型規則のNodeCastException修正（2026-12-05）

- Rebuild後のログで、型変数を含むArray／nullable／関数型をNodeBuilderで構築する規則がNodeCastException（RuntimeTypeVariableをLunetのTypeへキャスト不可）で失敗することを確認。ラムダ引数の推論エラーはこの例外を伴っていた。
- 子を持つNodeBuilder 37か所（17規則）をQuotation＋Antiquotation／ListAntiquotationへ置換。子を持たないNodeBuilderは維持。型方程式・不等式・診断の数は不変。
- 型変数を含む型は今後もQuotationで構築する。ArrayTypeRuleTestに子付きNodeBuilderを禁止するチェックを追加し、既存の構造チェックを新形式へ更新。
- 検証: 全Javaテスト、構造チェック90481成功。MPSでの生成・コンパイル・型推論はユーザー確認待ち。例外とラムダの赤線が消えるかは未確認。

## MPS Makeのコンパイルエラー修正（2026-12-05）

- ユーザーのRebuild（MPS 262）でtypeof_SafeMethodCall_InferenceRuleがコンパイル失敗し、言語が読み込まれなかった（新Conceptが汎用表示、Editor変更も未反映）。
- 原因は2.14で追加した境界解決の2文が、変数safeMethodReceiverのスコープ外にあったこと。宣言と同じ文リスト内へ移動した。
- 生成済みsource_genのコピーに同等の修正を当て、MPS同梱javacで言語全体がコンパイルできることを確認。修正後のMPS Rebuild／Check Modelはユーザー確認待ち。
- 2.14〜2.17のJavaテスト・構造チェック成功は、この不具合を検出できなかった。

## Phase 2.17: generic呼出しの名前付き引数（2026-12-05）

- 型引数を省略した通常のFunctionCallで、generic関数への名前付き引数に対応（型規則とInterpreter）。引数は参照先Parameterと照合し、評価順は記述順のまま。
- check_NamedArgument_compatibleは、generic関数のParameterについて型の直接照合を呼出し側の規則に任せる。
- 未対応: 型引数を明示するGenericFunctionCallの名前付き引数、名前付き引数に置いた型注釈省略ラムダ、既定引数（generic宣言では禁止のまま）、戻り値の期待型からの推論、共通上位型探索。
- 検証: Javaテスト774 assertions（GenericNamedArgumentRuntimeTest 6を追加）、構造チェック90519、Sandbox CLI成功。MPS Make／Check Model／UI操作は未実施。
- MPS確認事項: Make、phase2NamedGenericResultがInt型で表示されること、引数の重複と型違いの診断。

## Phase 2.16: 境界型からのメンバー解決（2026-12-05）

- record／classを上限境界に持つ型パラメータの受け手について、フィールド参照・recordコピー更新・安全フィールドアクセスの型規則が境界を解決する。非安全アクセスではnullableな境界を引き続き拒否する。
- フィールド（通常・安全）の補完が境界を解決する。通常のMethodCallの補完はSafeMethodCallと同じ受け手型による絞り込みに置き換えた。
- Java Interpreterは変更なし。
- 検証: Javaテスト768 assertions（BoundedMemberRuntimeTest 5を追加）、構造チェック90379、Sandbox CLI成功。MPS Make／Check Model／UI操作は未実施。
- MPS確認事項: Make、phase2BoundedField／phase2BoundedSafeField／phase2BoundedMethodに型エラーがなく補完候補がAnimal系になること、境界外のfieldが診断されること。
- 残り: 依存境界・複数境界（構文と規則の設計が必要）。interface境界へのフィールドはない。

## Phase 2.15: Smart Castの拡張（2026-12-05）

- when: 枝の本体ではその条件を真、後続の枝とelseでは先行条件を偽として扱う。
- 終了判定: 先行ifの枝は、末尾がreturn、またはelse付きif／whenの全経路がreturnで終わる場合に「戻る枝」と判定する。
- var: 同じFile内で一度も代入（`=`／`??=`）されないvarはvalと同様に絞り込む。1か所でも代入があれば絞り込まない。
- MPSの型規則とInterpreterの型引数推論を同じ条件に変更。MPS側はdescendantsクエリを使用（Concept IDは.build/mps-referenceで確認）。終了判定の旧ロジックのノードは置き換えた。
- 検証: Javaテスト763 assertions（SmartCastRuntimeTest 11を追加）、構造チェック89780、Sandbox CLI成功。MPS Make／Check Model／UI操作は未実施。
- MPS確認事項: Make、phase2WhenNarrow／phase2NestedExit／phase2VarNarrowに型エラーがないこと、phase2StableVarへの代入を一時的に追加すると絞り込みが外れて型エラーになること。
- 残り: 先行whenの後続への伝播、代入位置を考慮したvarのフロー解析、break／continueによる脱出。

## Phase 2.14: 安全メソッド補完とfieldへの??=（2026-12-05）

- SafeMethodCallの補完候補を、明示型から分かる受け手（class・祖先・interface、record、型パラメータの上限境界）のメソッドへ限定。型が分からない場合は従来の同File候補を表示する。通常のMethodCallの補完は変更していない。
- SafeMethodCallの型規則が、上限境界を持つ型パラメータの受け手を解決するようにした。
- NullCoalescingFieldAssignment（`receiver.field ??= value`）の構造・Editor・補完scope・型規則・Interpreterを追加。既存Conceptと既存ノードは変更していない。
- 検証: JDK 21（--release 17）でJavaテスト752 assertions（NullCoalescingFieldRuntimeTest 12を追加）、構造チェック87794、Sandbox CLI成功。MPS Make／Check Model／UI操作は未実施。
- MPS確認事項: Make、phase2SpeakBoundedの型と補完候補、phase2Profileの`??=`の表示・入力・補完・参照移動・名前変更追従、不変field・非nullable field・型違いの診断。
- 残り: 添字への??=は配列が不変のため仕様の決定が必要。推論型（注釈のない式）に基づく補完の絞り込み。

## ラムダ診断の部分再検査対策（2026-11-14）

ユーザー報告: phase2FunctionIncrement／phase2FunctionMapped／phase2FunctionMappedString／phase2SafeFunctionLambdaで「Cannot infer lambda parameter type; add annotations or explicit type arguments」が時々出る。入力完了後・Check Model後にも残るかは未確認。

Parameterの非型システム診断は、そのParameter単体のtypeofを直接検査していた。期待型を供給する包含ラムダ（引数の場合は親の呼出し式）のtypeofを先に問い合わせ、文脈の推論と依存関係を取得してから未確定判定するよう変更。推論規則・エラー条件・Parameterへの診断位置は維持し、Sandboxに注釈を足して回避していない。型推論順序が間欠的診断の原因か、MPS上で解消するかは未検証。

構造回帰には文脈問い合わせが診断より前に存在することと、診断を保持することを追加。元モデルのXML／参照監査も実施。Java Interpreterは変更なし。MPS Make／Check Modelと4例の編集後再検査はユーザー確認待ち。

## MPS報告に対する修正（2026-11-08）

SafeMethodCall未認識と早期return例のAny→Intエラーの報告を受け、元の型規則を確認。then／else末尾用のローカル宣言が同じ名前lastBranchStatementで同一スコープにあり、実際の生成Javaにも重複宣言があることを確認した。元モデルの宣言名をlastThenBranchStatement／lastElseBranchStatementへ変更し、IDと参照は保持。生成物は編集していない。

SafeMethodCallの元Concept ID、Expression継承、Sandbox registry、生成descriptorは一致している。重複宣言によるコンパイル失敗で言語が更新されていない可能性があるが、MPS内のロード状態は未確認。修正後のMake／Check Modelで両診断の解消を確認する必要がある。Sandboxへのcastや型注釈による回避は行っていない。

同一StatementList内のローカル名重複を検出する回帰チェックを追加した。過去のJava Interpreter／XMLチェック成功を、MPS生成Javaのコンパイル成功の根拠とはしない。

## 現在のフェーズ

Phase 1はコード実装完了。Phase 2は、安全アクセス、Smart Cast、generic（class／record／interface／method、variance、境界、推論）、関数型とラムダ、関数・メソッド参照、nullableの比較まで実装した（2026-12-07）。残る項目は「残りと再開順序」のとおり。Phase 3以降の内容は定義していない。

## 最新の不具合修正: generic呼出しのラムダ引数型

ユーザーのMPS確認でphase2FunctionMapped／phase2FunctionMappedStringのラムダ引数に「Cannot infer lambda parameter type; add annotations or explicit type arguments」を確認。Java実行成功だけではMPS推論を保証できなかった。

通常FunctionCall／明示型引数／省略型引数の3規則で、置換済みFunctionTypeの入力型を、注釈省略したラムダParameterのtypeofへ直接制約する処理を追加した。ラムダ全体のwhenConcreteを待つ前に入力の制約を登録し、明示注釈と既存の最終診断は維持する。Sandboxへ回避用の型注釈は追加していない。

今回の検証: 型規則構造83053チェック、FunctionValueRuntimeTest 38、SafeFunctionRuntimeTest 18成功（保存Sandboxを含む）。元モデル8ファイルの整合性検査成功。Javaランタイムは変更していない。**修正後のMPS Make／Check Modelと赤線解消はユーザー確認待ち**。対象2結果は25／function inference、ラムダ引数はIntになることを確認する。

## 今回の実装（2.13）

- SafeMethodCall Concept／Editor／Constraints／型規則／Interpreterを追加。`receiver?.method(args)`。受け手を一度だけ評価し、null時は引数と本体を評価せずnullable結果を返す。class継承・record実装・interface契約の所属をidentityで検査し、非nullではoverrideを呼ぶ。
- メソッド引数の構造的ラムダへ期待型を渡す。安全呼出しの補完scopeは既存MethodCall同様にFile内の候補を表示し、受け手との所属は型規則で検査する。推論型による候補絞り込みは残る。
- 不変val／Parameterの早期return後のSmart Castを追加。同じBlockの先行ifで、then／elseの最後の直接Statementがreturnの場合に、残る経路の条件事実を利用する。落下する枝・後続guardからは絞らない。when／varの書込み解析や再帰的な全経路終了判定は未実装。
- 上限境界が配列の型パラメータについて、length／集約／reverse／distinct／sortedの入力制約、配列演算・for・inの受け手検査を拡張。既存の配列不変性は維持。
- Sandboxに安全メソッドのpresent／missing、早期returnの成功／fallback、配列境界のfor例を追加。既存main・元ノード・参照を保持。
- SafeMethodRuntimeTestを追加、InferredGenericRuntimeTest／GenericLocalTypeRuntimeTest／ArrayTypeRuleTestを拡張。

## 前回の実装（2.10b）


- 既存SafeFieldAccessをclassへ拡張。新Concept／Editorは不要で`object?.field`を維持する。親classのフィールドも宣言identityで検査する。
- 型規則と補完scopeは親classをたどり、訪問済み宣言を検査して継承循環による無限ループを避ける。superType欠損をガードする。
- 型注釈・構築式・cast・型付きnull等からClassTypeが分かる場合、補完候補をそのclassと祖先のフィールドに限定する。任意の式の型推論をscopeから呼ぶ汎用補完は未実装。
- Interpreterはnull受け手の基底ClassTypeでも所属を確認し、非nullではオブジェクトのidentityキーで読む。結果のnullable正規化と受け手一度評価を維持する。
- SafeClassFieldRuntimeTest 13件を追加。既存SandboxのDog／Animal.nameを再利用し、phase2SafeClassPresent=Pochi、phase2SafeClassMissing=null。
- 初回のSandbox検証で新規例がfieldでなく既存methodへリンクしていたため失敗。追加例のリンクのみ修正し、影響した全テストとCLIを再実行して成功した。
- Make／Check Model／UIは未実施。classの安全アクセス、祖先フィールド補完、無関係な同名fieldの診断をユーザーが確認する。

## 前回の実装（2.10a）

ユーザー指定により安全呼出しのEditor表記を`callback?(value)`へ変更した。Concept・ノードID・実行仕様は維持し、既存Sandboxも同じ新表記で表示される。表示変更後のMPS UI確認は未実施。

- SafeFunctionValueCallを追加。構文はcallback?(args)。受け手がnullなら引数と関数本体を評価せずnullを返す。受け手は一度だけ評価する。
- 結果はTならT?、T?ならT?。受け手・個数・引数型を静的検査し、安全呼出しのラムダ引数にも期待型を伝播する。
- structure／editor／typesystem、Interpreter／TypeInference／FunctionTypesを変更。参照ターゲットを持たないため既存の式スコープを再利用する。
- SafeFunctionRuntimeTestと構造契約、Sandboxのphase2SafeFunctionPresent／Missing／Lambdaを追加。
- 既存の関数呼出し・SAM・generic・型境界を含む9群の回帰を実行。

## 実装済みの主な機能

- 型引数省略: GenericFunctionCallと通常FunctionCall。呼出しごとのfresh型変数、引数の宣言型からの推論、推論後の境界検査。型の推論中に値を評価しない。
- Smart Cast: 不変val／Parameterのis。then・else、否定、ANDが真／ORが偽の分岐、短絡右辺で同一宣言を絞る。
- ローカルT注釈、is T、as T、型付きnull。Array／Nullable／FunctionType内部のTを置換する。ラムダ内から外側の型パラメータを参照できるscopeを追加。
- nullable内部の部分型伝播。型付きnullの基底型も部分型関係で照合。配列境界Tの添字アクセス。
- FunctionType、FunctionLambdaExpression、FunctionValueCallと各Editor。関数引数は反変、戻り値は共変。配列の不変性は維持。
- 期待型付きラムダ、型注釈付きラムダの式戻り値推論、関数値の呼出し、lexical capture、非同期用snapshotの関数値対応。
- 高階generic関数の型置換／推論。別の値引数からラムダの入力型を決め、式戻り値から残る型引数を推論。関数型を上限境界に持つTの呼出し。
- 既存Sandbox mainを保持し、型引数省略・分岐・ローカルT・関数値の例を追加。

## 検証

- JDK 17互換コンパイル成功。
- RuntimeTest 412、OopRuntimeTest 35、Phase2RuntimeTest 40、GenericRuntimeTest 58、TypeBoundRuntimeTest 44、InferredGenericRuntimeTest 44、GenericLocalTypeRuntimeTest 23、FunctionValueRuntimeTest 38、SafeFunctionRuntimeTest 18、SafeClassFieldRuntimeTest 13、SafeMethodRuntimeTest 15。計740 assertions成功。
- ArrayTypeRuleTest: 86022構造チェック成功。これはMPS型推論エンジンの実行ではない。
- 保存Sandbox CLI成功。安全classフィールドの追加結果はPochi、null。安全関数値は43、null、12。関数値関連の既存結果も維持。
- 元モデル8ファイルのXML、ノードID、registry/imports、参照を検査。以前のroot IDと既存Sandboxノード・プロパティ・参照を保持。
- MPS Make／Check Model／Editor操作は今回未実施。以前のユーザー確認報告を新規変更へ流用しない。

## 残りと再開順序

- 添字への`??=`: 配列が不変のため、仕様の決定が先。
- 推論型に基づくメソッド・フィールドの補完候補の絞り込み（MPSの編集支援）。
- 引数どうしの型が違うときの共通上位型の探索、generic呼出しへ渡す戻り値注釈なしのBlockラムダ。
- 期待型からの型引数推論は、型注釈のある変数、return、式本体、代入、型引数を持たない関数の引数が対象。メソッド・コンストラクタ・generic関数の引数は対象外。
- 7段以上の継承を持つclassの構築引数は、実行時にだけ検査する。
- Smart Castの対象外: `var`フィールド、ループの継続条件を越える解析、`do-while`と`for`の条件。

## ユーザーのMPS確認事項

- Make／Check Model: fresh型変数、FunctionTypeのlist子構築、部分型置換規則、ラムダ期待型の生成・型検査。
- Sandboxのphase2SafeFunctionPresent／Missing／Lambdaの表示・型と実行結果（43／null／12）。phase2Inferred／phase2Smart／phase2Local／phase2Function例も維持。既存mainの配列、nullable、SAMも確認。
- FunctionTypeの表示・入力・削除、ラムダ引数の注釈省略、通常関数の型注釈必須、GenericFunctionCallの型引数省略。
- 参照補完・移動・rename追従。ラムダ内の外側Tを候補に含み、別関数のTは拒否すること。
- 一時モデルで推論矛盾、未確定型、境界違反、関数型の逆向き代入、引数個数不一致、欠損ノードを確認。負例を通常Sandboxに残さない。

## 技術的注意

- 実装ファイル: 元のstructure/editor/typesystem/constraintsモデル、Sandbox、RuntimeのTypeInference／FunctionTypes／TypeArguments／TypeRelations／Interpreter／Environment／Value／ObjectSupport。
- FunctionType等の新Concept prefixは6p7Ft、安全呼出しは6p8Sf。既存Concept ID・root IDは維持。型置換は子構造を反復走査しArray／Nullable／FunctionTypeを組み直す。
- 外部MPSのInequationReplacementRule、collections RemoveFirst／RemoveLast、quotationのlist子初期化は配布ソースで確認。XMLが妥当でもMPSの動作保証とはしない。
- .build/p27_*、p29_*、p210_*は一度限りの編集補助。再実行は重複追加／古いsnapshot上書きの危険がある。最新ソースを直接読むこと。
- 生成物・モジュール設定を変更せず、コミットは行っていない。

## Phase 1の完了根拠

| 対象 | 実装 |
| --- | --- |
| ArrayLiteral / ArrayType | 共通型変数でArray<T>を構築、型注釈・引数・戻り値から制約。推論終了後の未確定要素型には注釈要求診断 |
| ArrayAccess | Array<結果型>とInt添字を要求。欠損ガード、実行時境界検査 |
| 配列演算 | 左Array<Int>・右IntまたはArray<Int>。直接リテラルの長さ不一致を静的診断、動的長さは実行時検査 |
| 配列操作 | length/reverse/distinctはArray<T>、集約はArray<Int>、sortedはInt/String |
| for / in | 配列またはIntRange。要素型伝播、nullable変数注釈、初期値推論除外、body限定scope |
| record | 自己型、構築引数の個数・型、宣言／field重複、型参照とfieldのidentity所属、コピー更新の型・所属・重複診断 |
| nullable | 宣言・再代入・各引数・return／式本体・構築・更新・for注釈でT→T?を許可。逆方向は拒否 |
| Elvis / 型付きnull | 左基底型と右を整合、右は非nullable。型付きnullの基底型一致、短絡評価 |
| 矛盾解消 | nullable配列の値／null混在とmembershipを実行時にも許可。不正な受け手、未確定配列、多重nullableを診断 |

Concept／EditorはPhase 1では既存を再利用し、IntRangeTypeとそのEditorのみ追加済み。Constraintsには明示型由来のrecord候補絞り込みを実装。元のIDとユーザーのSandbox構成を保持した。

