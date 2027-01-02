# 組み込みのメンバーと標準ライブラリ

`bootstrap/library.ln`がソースのコメントから作る一覧です。直接は編集しません。使い方の説明は[テキスト構文](TEXT_SYNTAX.md)にあります。

## 組み込みのメンバー

範囲（`0 ..< n`）でも、配列のメンバーと`toArray()`を使えます。`axis: Int…`は、省くか、軸の番号を書くところです。

### `Array<T>`

| メンバー | 内容 |
| --- | --- |
| `length: Int` | 長さ。多次元なら、いちばん外側の数 |
| `size: Int` | length と同じ |
| `map(f: (T) -> R): Array<R>` | 要素ごとに f を使った結果 |
| `filter(f: (T) -> Bool): Array<T>` | 条件に合う要素 |
| `any(f: (T) -> Bool): Bool` | 条件に合う要素があるか |
| `all(f: (T) -> Bool): Bool` | すべての要素が条件に合うか |
| `find(f: (T) -> Bool): T?` | 条件に合う最初の要素。なければ null |
| `count(f: (T) -> Bool): Int` | 条件に合う要素の数。Bool の配列では f を省けて、真の数 |
| `fold(initial: R, f: (R, T) -> R): R` | initial から始めて、前から順にまとめた値 |
| `reduce(f: (T, T) -> T): T` | 最初の要素から始めて、順にまとめた値。空ならエラー |
| `contains(value: T): Bool` | その値があるか |
| `indexOf(value: T): Int` | その値の最初の位置。なければ -1 |
| `take(size: Int): Array<T>` | 前から size 個。足りなければ、あるだけ |
| `drop(size: Int): Array<T>` | 前の size 個を除いた残り |
| `slice(start: Int, end: Int): Array<T>` | start から end の手前まで。xs[start ..< end] と同じ |
| `append(value: T): Array<T>` | 後ろに1つ足した新しい配列 |
| `concat(other: Array<T>): Array<T>` | 後ろに other をつないだ新しい配列 |
| `updated(index: Int, value: T): Array<T>` | 1つだけ替えた新しい配列 |
| `reversed(): Array<T>` | 逆の順 |
| `distinct(): Array<T>` | 重複を除いたもの。順は最初に出た順 |
| `sorted(): Array<T>` | 小さい順。数と文字列の配列で使える |
| `sortedBy(f: (T) -> K): Array<T>` | f の結果の小さい順。同じなら元の順 |
| `join(separator: String): String` | separator を挟んでつないだ文字列 |
| `sum(axis: Int…): T` | 合計。軸を書くと、その軸ごと |
| `product(axis: Int…): T` | すべて掛けた値 |
| `min(axis: Int…): T` | 最小値 |
| `max(axis: Int…): T` | 最大値 |
| `mean(axis: Int…): Double` | 平均 |
| `variance(axis: Int…): Double` | 分散。要素数で割る |
| `std(axis: Int…): Double` | 標準偏差 |
| `median(axis: Int…): Double` | 中央値 |
| `argmax(axis: Int…): Int` | 最大値の位置。軸は1つまで |
| `argmin(axis: Int…): Int` | 最小値の位置。軸は1つまで |
| `cumsum(axis: Int…): Array<T>` | そこまでの合計。軸は1つまで |
| `toDouble(): Array<Double>` | 全要素を Double に（Int の配列） |
| `toInt(): Array<Int>` | 全要素を Int に。0 に近いほうへ切る |
| `floor(): Array<Int>` | 全要素を切り下げ |
| `ceil(): Array<Int>` | 全要素を切り上げ |
| `round(): Array<Int>` | 全要素を四捨五入。ちょうど半分なら大きいほう |
| `abs(): Array<T>` | 全要素の絶対値 |
| `sqrt(): Array<Double>` | 全要素の平方根 |
| `exp(): Array<Double>` | 全要素の指数関数 |
| `log(): Array<Double>` | 全要素の自然対数 |
| `sin(): Array<Double>` | 全要素の正弦 |
| `cos(): Array<Double>` | 全要素の余弦 |
| `pow(exponent: Double): Array<Double>` | 全要素のべき乗 |
| `dot(other: Array<T>): T` | ベクトルどうしの内積か、行列どうしの積。行列とベクトルなら、どちらの順でもベクトル |
| `flatten(): Array<T>` | 1次元にしたもの |
| `reshape(size: Int…): Array<…>` | 形を変えたもの。1つだけ -1 にすると、残りから決まる |
| `transpose(axis: Int…): Array<…>` | 軸の順を変えたもの。書かなければ逆の順 |
| `select(mask: Array<Bool>): Array<T>` | mask が真のところを、1次元で |
| `column(index: Int): Array<T>` | 行列の1列 |
| `columns(indexes: Array<Int>): Array<Array<T>>` | 行列のいくつかの列。範囲も渡せる |
| `toString(): String` | 文字列にしたもの |

### `String`

| メンバー | 内容 |
| --- | --- |
| `length(): Int` | 長さ |
| `trim(): String` | 前後の空白を除いたもの |
| `lowercase(): String` | 小文字にしたもの |
| `uppercase(): String` | 大文字にしたもの |
| `reversed(): String` | 逆の順 |
| `isBlank(): Bool` | 空か、空白だけか |
| `contains(text: String): Bool` | text を含むか |
| `startsWith(text: String): Bool` | text で始まるか |
| `endsWith(text: String): Bool` | text で終わるか |
| `indexOf(text: String): Int` | text の最初の位置。なければ -1 |
| `removePrefix(text: String): String` | text で始まっていれば、除いたもの |
| `removeSuffix(text: String): String` | text で終わっていれば、除いたもの |
| `repeat(count: Int): String` | count 回くり返したもの |
| `split(separator: String): Array<String>` | separator で分けたもの |
| `chars(): Array<String>` | 1文字ずつに分けたもの |
| `toInt(): Int` | 整数として読んだ値。読めなければエラー |
| `toIntOrNull(): Int?` | 整数として読んだ値。読めなければ null |
| `toDouble(): Double` | 小数として読んだ値。読めなければエラー |
| `toDoubleOrNull(): Double?` | 小数として読んだ値。読めなければ null |
| `toString(): String` | そのままの文字列 |

### `Int`

| メンバー | 内容 |
| --- | --- |
| `toDouble(): Double` | Double にしたもの |
| `abs(): Int` | 絶対値 |
| `sign(): Int` | 正なら 1、負なら -1、0 なら 0 |
| `toString(): String` | 文字列にしたもの |

### `Double`

| メンバー | 内容 |
| --- | --- |
| `abs(): Double` | 絶対値 |
| `sqrt(): Double` | 平方根 |
| `pow(exponent: Double): Double` | べき乗 |
| `exp(): Double` | 指数関数 |
| `log(): Double` | 自然対数 |
| `sin(): Double` | 正弦 |
| `cos(): Double` | 余弦 |
| `toInt(): Int` | 0 に近いほうへ切った整数 |
| `floor(): Int` | 切り下げ |
| `ceil(): Int` | 切り上げ |
| `round(): Int` | 四捨五入。ちょうど半分なら大きいほう |
| `format(digits: Int): String` | 小数点の後を digits 桁にした文字列 |
| `toString(): String` | 文字列にしたもの |

### `Result<T, E>`

| メンバー | 内容 |
| --- | --- |
| `map(f: (T) -> R): Result<R, E>` | 成功なら、値に f を使ったもの |
| `mapError(f: (E) -> F): Result<T, F>` | 失敗なら、失敗の値に f を使ったもの |
| `flatMap(f: (T) -> Result<R, E>): Result<R, E>` | 成功なら、f の結果 |
| `unwrapOr(fallback: T): T` | 成功なら値、失敗なら fallback |
| `toString(): String` | 文字列にしたもの |

## `stdlib/prelude.ln`

どのファイルでも、importせずに使える型と拡張関数。使った名前があるファイルにだけ読み込みます。

importしなくても使えます。

| 宣言 | 内容 |
| --- | --- |
| `record Pair<A, B>(first: A, second: B)` | 2つの値の組。`val (a, b) = pair` で受け取れます |

どの型にも:

| 宣言 | 内容 |
| --- | --- |
| `fn T.let<T, R>(f: (T) -> R): R` | 値を関数に渡した結果 |
| `fn T.also<T>(f: (T) -> Unit): T` | 値を使って何かをして、その値を返します |

配列:

| 宣言 | 内容 |
| --- | --- |
| `fn Array<T>.isEmpty<T>(): Bool` | 要素がないか |
| `fn Array<T>.isNotEmpty<T>(): Bool` | 要素があるか |
| `fn Array<T>.first<T>(): T` | 最初の要素。空ならエラーです |
| `fn Array<T>.last<T>(): T` | 最後の要素。空ならエラーです |
| `fn Array<T>.firstOrNull<T>(): T?` | 最初の要素。空なら null |
| `fn Array<T>.lastOrNull<T>(): T?` | 最後の要素。空なら null |
| `fn Array<T>.indexOfFirst<T>(f: (T) -> Bool): Int` | 条件に合う最初の位置。なければ -1 |
| `fn Array<T>.none<T>(f: (T) -> Bool): Bool` | 条件に合う要素がないか |
| `fn Array<T>.forEach<T>(f: (T) -> Unit)` | 要素ごとに f を呼びます |
| `fn Array<T>.mapIndexed<T, R>(f: (Int, T) -> R): Array<R>` | 番号と要素に f を使った結果 |
| `fn Array<T>.flatMap<T, R>(f: (T) -> Array<R>): Array<R>` | 要素ごとの f の結果を、1つの配列につないだもの |
| `fn Array<A>.zip<A, B>(other: Array<B>): Array<Pair<A, B>>` | 同じ位置どうしの組。長さは短いほうに合わせます |
| `fn Array<T>.takeWhile<T>(f: (T) -> Bool): Array<T>` | 前から、条件に合う間だけ |
| `fn Array<T>.dropWhile<T>(f: (T) -> Bool): Array<T>` | 前から条件に合う間を除いた残り |
| `fn Array<T>.partition<T>(f: (T) -> Bool): Pair<Array<T>, Array<T>>` | 条件に合うものと、合わないもの |
| `fn Array<T>.chunked<T>(size: Int): Array<Array<T>>` | size 個ずつに分けます。最後は短いこともあります |
| `fn Array<T>.windowed<T>(size: Int): Array<Array<T>>` | 1つずつずらした、size 個の並びすべて |
| `class Grouped<T>(var items: Array<T>)` | groupBy が使う入れ物 |
| `fn Array<T>.groupBy<T, K>(f: (T) -> K): Array<Pair<K, Array<T>>>` | f の結果が同じものをまとめます。順は、初めて出た順です |

`Grouped`のメソッド:

| メソッド | 内容 |
| --- | --- |
| `fn add(item: T)` | 後ろに足します |

数:

| 宣言 | 内容 |
| --- | --- |
| `fn Int.max(other: Int): Int` | 大きいほう |
| `fn Int.min(other: Int): Int` | 小さいほう |
| `fn Int.clamp(low: Int, high: Int): Int` | low から high に収めた値 |
| `fn Double.max(other: Double): Double` | 大きいほう |
| `fn Double.min(other: Double): Double` | 小さいほう |
| `fn Double.clamp(low: Double, high: Double): Double` | low から high に収めた値 |

文字列:

| 宣言 | 内容 |
| --- | --- |
| `fn String.isEmpty(): Bool` | 長さが0か |
| `fn String.isNotEmpty(): Bool` | 1文字でもあるか |
| `fn String.take(size: Int): String` | 前から size 文字。足りなければ、あるだけ |
| `fn String.drop(size: Int): String` | 前の size 文字を除いた残り |
| `fn String.replace(old: String, new: String): String` | old をすべて new に替えたもの |
| `fn String.lines(): Array<String>` | 行に分けたもの |
| `fn String.padStart(width: Int, fill: String = …): String` | width 文字になるまで、前に fill を足します |
| `fn String.padEnd(width: Int, fill: String = …): String` | width 文字になるまで、後ろに fill を足します |

## `stdlib/array.ln`

配列を作る関数。要素は Double です。大きさは全体で10万要素まで

| 宣言 | 内容 |
| --- | --- |
| `fn zeros(size: Int): Array<Double>` | size 個の 0.0 |
| `fn ones(size: Int): Array<Double>` | size 個の 1.0 |
| `fn zerosMatrix(rows: Int, columns: Int): Array<Array<Double>>` | すべて 0.0 の行列 |
| `fn onesMatrix(rows: Int, columns: Int): Array<Array<Double>>` | すべて 1.0 の行列 |

## `stdlib/map.ln`

キーと値の対応表。順序は追加順です。検索・追加・上書き・削除の速さは件数にほとんど依存しません。

| 宣言 | 内容 |
| --- | --- |
| `class Map<K, V>()` | `Map<String, Int>()` のように作ります |
| `fn emptyMap<K, V>(): Map<K, V>` | 空の Map |
| `fn mapOf<K, V>(entries: Array<Pair<K, V>>): Map<K, V>` | 組の配列から作ります。同じキーは後の値が残ります |

`Map`のメソッド:

| メソッド | 内容 |
| --- | --- |
| `fn size(): Int` | 組の数 |
| `fn isEmpty(): Bool` | 1つもないか |
| `fn has(key: K): Bool` | キーがあるか |
| `fn position(key: K): Int` | キーが何番目か。なければ -1。何かを消した後は、件数に比例します |
| `fn keys(): Array<K>` | キーだけを追加順に並べた配列 |
| `fn values(): Array<V>` | 値だけを追加順に並べた配列 |
| `fn entries(): Array<Pair<K, V>>` | キーと値の組を追加順に並べた配列。`for (key, value) in map.entries()` と書けます |
| `fn get(key: K): V?` | キーの値。なければ null。`map[key]` とも書けます |
| `fn set(key: K, value: V)` | `map[key] = value` |
| `fn contains(key: K): Bool` | `key in map` |
| `fn toArray(): Array<Pair<K, V>>` | `for (key, value) in map` |
| `fn put(key: K, value: V): Int` | 入れるか上書きして、組の数を返します |
| `fn getOrPut(key: K, make: () -> V): V` | あればその値を、なければ `make()` の結果を入れて返します |
| `fn update(key: K, first: V, change: (V) -> V): V` | 今の値（なければ `first`）に `change` をした結果を入れて返します。数えるなら `update(key, 0, (n) => n + 1)` |
| `fn remove(key: K): Bool` | 消せたら true。なければ何もしません |
| `fn removeWhere(test: (K, V) -> Bool): Int` | 条件に合う組をすべて消し、消した数を返します |
| `fn clear()` | すべて消します |

## `stdlib/set.ln`

重複のない集まり。順序は追加順です。検索・追加・削除の速さは件数にほとんど依存しません。

| 宣言 | 内容 |
| --- | --- |
| `class Set<T>()` | `Set<Int>()` のように作ります |
| `fn emptySet<T>(): Set<T>` | 空の Set |
| `fn setOf<T>(items: Array<T>): Set<T>` | 配列から重複を除いて作ります |

`Set`のメソッド:

| メソッド | 内容 |
| --- | --- |
| `fn size(): Int` | 要素の数 |
| `fn isEmpty(): Bool` | 1つもないか |
| `fn has(item: T): Bool` | その値があるか |
| `fn contains(item: T): Bool` | `item in set` |
| `fn items(): Array<T>` | 要素を追加順に並べた配列 |
| `fn toArray(): Array<T>` | `for item in set` |
| `fn add(item: T): Bool` | 追加できたら true。すでにあれば何もしません |
| `fn addAll(items: Array<T>): Int` | 配列の要素をすべて追加し、増えた数を返します |
| `fn remove(item: T): Bool` | 消せたら true。なければ何もしません |
| `fn clear()` | すべて消します |
| `fn union(other: Set<T>): Set<T>` | どちらかにあるもの |
| `fn intersect(other: Set<T>): Set<T>` | 両方にあるもの |
| `fn minus(other: Set<T>): Set<T>` | こちらだけにあるもの |

## `stdlib/numeric.ln`

数値計算の関数。Lunet 自身で書いています。分散などは要素数で割ります

| 宣言 | 内容 |
| --- | --- |
| `fn fail(message: String): Bool` | message を誤りとして、プログラムを止めます |
| `fn randomUniform(seed: Int, size: Int): Array<Double>` | 0 以上 1 未満の乱数を size 個 |
| `fn randomNormal(seed: Int, size: Int): Array<Double>` | 平均 0、標準偏差 1 の正規分布の乱数を size 個 |

等間隔の列:

| 宣言 | 内容 |
| --- | --- |
| `fn linspace(start: Double, end: Double, count: Int): Array<Double>` | start から end まで（end を含む）を等間隔に分けた count 個 |
| `fn arange(start: Double, end: Double, step: Double): Array<Double>` | start から step ずつ増やした、end の手前までの数 |

要素ごと:

| 宣言 | 内容 |
| --- | --- |
| `fn minimum(a: Array<Double>, b: Array<Double>): Array<Double>` | 小さいほう |
| `fn maximum(a: Array<Double>, b: Array<Double>): Array<Double>` | 大きいほう |
| `fn clip(values: Array<Double>, lower: Double, upper: Double): Array<Double>` | lower から upper に収めた値 |

統計:

| 宣言 | 内容 |
| --- | --- |
| `fn percentile(values: Array<Double>, q: Double): Double` | q は 0 から 100。間の値は直線で補います |
| `fn covariance(a: Array<Double>, b: Array<Double>): Double` | 共分散 |
| `fn correlation(a: Array<Double>, b: Array<Double>): Double` | 相関係数 |
| `fn standardize(values: Array<Double>): Array<Double>` | 平均 0、標準偏差 1 にそろえます |
| `fn fitLine(x: Array<Double>, y: Array<Double>): Array<Double>` | 最小二乗法で y = 傾き * x + 切片 を当てはめ、[傾き, 切片] を返します |

線形代数:

| 宣言 | 内容 |
| --- | --- |
| `fn solve(a: Array<Array<Double>>, b: Array<Double>): Array<Double>` | 連立方程式 a x = b を解きます |
| `fn inverse(m: Array<Array<Double>>): Array<Array<Double>>` | 逆行列 |
| `fn det(m: Array<Array<Double>>): Double` | 行列式 |

表:

| 宣言 | 内容 |
| --- | --- |
| `fn parseTable(text: String, header: Bool): Array<Array<Double>>` | CSV の形の文字列を数の表にします。header が真なら 1 行目を読み飛ばします |

## `stdlib/plot.ln`

グラフを SVG の文字列にします。ファイルに書くには stdlib/files.ln の writeFile を使います

| 宣言 | 内容 |
| --- | --- |
| `fn lineChart(title: String, x: Array<Double>, y: Array<Double>): String` | 点を順に線で結びます |
| `fn scatterChart(title: String, x: Array<Double>, y: Array<Double>): String` | 点を並べます |

## `stdlib/std.ln`

標準ライブラリ。import すると、ここの関数名はそのファイルで使えなくなります。

整数:

| 宣言 | 内容 |
| --- | --- |
| `fn max(a: Int, b: Int): Int` | 大きいほう |
| `fn min(a: Int, b: Int): Int` | 小さいほう |
| `fn clamp(value: Int, lower: Int, upper: Int): Int` | lower から upper に収めた値 |
| `fn pow(base: Int, exponent: Int): Int` | べき乗。exponent は 0 以上 |
| `fn gcd(a: Int, b: Int): Int` | 最大公約数 |
| `fn isqrt(value: Int): Int` | 平方根の整数の部分 |

文字列（位置と長さは length() と同じ数え方）:

| 宣言 | 内容 |
| --- | --- |
| `fn substring(text: String, from: Int, to: Int): String` | from から to の手前まで |
| `fn indexOf(text: String, part: String): Int` | part の最初の位置。なければ -1 |
| `fn replace(text: String, part: String, replacement: String): String` | part をすべて替えたもの |
| `fn reverse(text: String): String` | 逆の順 |
| `fn padStart(text: String, width: Int, fill: String): String` | width 文字になるまで、前に fill を足したもの |
| `fn isDigits(text: String): Bool` | 1文字以上あって、すべて 0 から 9 か |
| `fn toInt(text: String): Int` | 前後の空白を除いて、整数として読んだ値。読めなければエラー |
| `fn toDouble(text: String): Double` | 前後の空白を除いて、小数として読んだ値。読めなければエラー |
| `fn count(text: String, part: String): Int` | part が重ならずに現れる回数 |
| `fn words(text: String): Array<String>` | 空白で分けたもの |
| `fn lines(text: String): Array<String>` | 行に分けたもの |

Int の配列:

| 宣言 | 内容 |
| --- | --- |
| `fn mean(values: Array<Int>): Int` | 平均を整数で。割り切れなければ切ります |
| `fn position(values: Array<Int>, value: Int): Int` | value の最初の位置。なければ -1 |
| `fn take(values: Array<Int>, size: Int): Array<Int>` | 前から size 個 |
| `fn drop(values: Array<Int>, size: Int): Array<Int>` | 前の size 個を除いた残り |
| `fn rangeOf(from: Int, to: Int): Array<Int>` | from から to の手前まで。1万個まで |

乱数（同じ seed なら同じ結果）:

| 宣言 | 内容 |
| --- | --- |
| `fn randomNext(seed: Int): Int` | 次の seed |
| `fn randomBetween(seed: Int, low: Int, high: Int): Int` | low から high まで（high を含む）の乱数 |
| `fn shuffle(seed: Int, values: Array<Int>): Array<Int>` | 順を混ぜたもの |

日付:

| 宣言 | 内容 |
| --- | --- |
| `fn isLeapYear(year: Int): Bool` | うるう年か |
| `fn daysInMonth(year: Int, month: Int): Int` | その月の日数 |
| `fn dayOfWeek(year: Int, month: Int, day: Int): Int` | 曜日。月曜が 0、日曜が 6 |
| `fn daysBetween(y1: Int, m1: Int, d1: Int, y2: Int, m2: Int, d2: Int): Int` | 1つ目の日から2つ目の日までの日数 |

経過時間の計測（ミリ秒。2回の差を使う）:

| 宣言 | 内容 |
| --- | --- |
| `fn millis(): Double` | 今の時間 |

## `stdlib/text.ln`

文字を番号（Unicodeの符号位置）で扱います。1文字ずつ調べる処理は、文字列のままより速くなります

| 宣言 | 内容 |
| --- | --- |
| `fn codes(text: String): Array<Int>` | 文字の番号を順に並べた配列。長さは length() と同じ |
| `fn fromCodes(codes: Array<Int>, from: Int, to: Int): String` | codes[from ..< to] の番号から作った文字列 |

## `stdlib/io.ln`

入力と引数。.ln を実行するときだけ使えます。

| 宣言 | 内容 |
| --- | --- |
| `fn hasLine(): Bool` | まだ読める行があるか |
| `fn readLine(): String` | 入力の1行 |
| `fn readText(bytes: Int): String` | UTF-8 でちょうど bytes バイトの文字列。長さを先に伝える形の入力に使います |
| `fn write(text: String): Bool` | 改行を付けずに書きます。入力を待つ前の案内に使います |
| `fn printError(message: String): Bool` | 1行をエラー出力に書きます |
| `fn args(): Array<String>` | プログラムに渡した引数 |

## `stdlib/files.ln`

ファイルの読み書き。.ln を --allow-files を付けて実行するときだけ使えます。

| 宣言 | 内容 |
| --- | --- |
| `fn readFile(path: String): String` | ファイルの中身。読めなければエラー |
| `fn writeFile(path: String, text: String): Bool` | ファイルに書きます。あれば上書きします |
| `fn appendFile(path: String, text: String): Bool` | ファイルの後ろに書き足します |
| `fn fileExists(path: String): Bool` | フォルダではなく、ファイルがあるか |
| `fn listFiles(directory: String): Array<String>` | フォルダの中のファイルとフォルダの名前。名前の順 |
| `fn deleteFile(path: String): Bool` | ファイルを消します。なければエラー |
| `fn directoryExists(path: String): Bool` | ファイルではなく、フォルダがあるか |
| `fn createDirectory(path: String): Bool` | フォルダを1つ作ります。すでにあれば何もしません |
| `fn deleteDirectory(path: String): Bool` | 空のフォルダを消します |
| `fn temporaryDirectory(): String` | 一時的なファイルを置く、新しいフォルダ。使い終わったら自分で消します |

## `stdlib/system.ln`

ほかのプログラムの実行と環境。programPath と exit のほかは、--allow-run を付けて実行するときだけ使えます。

| 宣言 | 内容 |
| --- | --- |
| `fn run(command: Array<String>): Int` | プログラムを実行して、終わるまで待ちます。先頭がプログラム、残りが引数で、答えは終了コード。始められなければ -1 |
| `record Output(code: Int, text: String, errors: String)` | 実行したプログラムの終了コードと、標準出力、エラー出力 |
| `fn outputs(commands: Array<Array<String>>, inputs: Array<String> = …, together: Int = …, seconds: Int = …): Array<Output>` | プログラムを同時に実行して、出力を受け取ります。答えは commands と同じ順です。 inputs は標準入力に渡す文字列で、空の配列なら入力はありません。together は同時に動かす数で、0 なら CPU の半分です。 seconds 秒で終わらなければ止めて、code を -2 にします。0 なら待ち続けます。始められなければ code は -1、 出力が長すぎれば（100万バイトほど）止めて -3 です |
| `fn output(command: Array<String>, input: String = …): Output` | プログラムを1つ実行して、出力を受け取ります |
| `fn env(name: String): String` | 環境変数。なければ空の文字列 |
| `fn programPath(): String` | 実行ファイル自身の場所。実行ファイルでなければ空の文字列 |
| `fn exit(code: Int): Bool` | すぐに終わります。code は終了コード |

## `stdlib/json.ln`

JSON の読み書き。`parseJson(文字列)` で読み、`jsonText(値)` か `prettyJson(値)` で書きます

| 宣言 | 内容 |
| --- | --- |
| `enum Json { Null, Flag(value: Bool), Number(text: String), Text(text: String), Items(items: Array<Json>), Fields(keys: Array<String>, values: Array<Json>) }` | JSON の値。数は書いてあるままの文字で持つので、大きな整数も崩れません |
| `fn parseJson(text: String): Result<Json, String>` | 文字列を読みます。正しい JSON でなければ、理由と位置が Failure に入ります |
| `fn jsonText(json: Json): String` | 空白なしの1行 |
| `fn prettyJson(json: Json, indent: Int = …): String` | 字下げと改行を入れた読みやすい形。空の配列と組は1行です |

作る:

| 宣言 | 内容 |
| --- | --- |
| `fn jsonOf(fields: Array<Pair<String, Json>>): Json` | 組の配列から。`jsonOf([Pair("name", jsonString("a")), Pair("n", jsonInt(1))])` |
| `fn jsonInt(value: Int): Json` |  |
| `fn jsonDouble(value: Double): Json` |  |
| `fn jsonString(text: String): Json` |  |
| `fn jsonBool(value: Bool): Json` |  |
| `fn jsonInts(values: Array<Int>): Json` |  |
| `fn jsonDoubles(values: Array<Double>): Json` |  |
| `fn jsonStrings(values: Array<String>): Json` |  |
| `fn Json.set(name: String, value: Json): Json` | 組にフィールドを足すか、同じ名前の値を替えた新しい値。組でなければ、その1つだけの組 |
| `fn Json.without(name: String): Json` | そのフィールドを除いた新しい組 |

読む:

| 宣言 | 内容 |
| --- | --- |
| `fn Json.field(name: String): Json` | 組のフィールド。なければ、組でなければ Null |
| `fn Json.get(index: Int): Json` | 配列の要素。範囲の外なら、配列でなければ Null |
| `fn Json.at(path: String): Json` | `json.at("user.address.city")` のように、点で区切ってたどります。数は配列の位置です（`"items.0.name"`）。なければ Null |
| `fn Json.has(name: String): Bool` |  |
| `fn Json.isNull(): Bool` |  |
| `fn Json.size(): Int` | 配列の要素の数か、組のフィールドの数。ほかは 0 |
| `fn Json.keys(): Array<String>` | 組のフィールド名を順に。組でなければ空 |
| `fn Json.items(): Array<Json>` | 配列の要素。配列でなければ空 |
| `fn Json.entries(): Array<Pair<String, Json>>` | 組のフィールドを順に。`for (name, value) in json.entries()` |
| `fn Json.textOrNull(): String?` | 文字列なら中身。ほかは null |
| `fn Json.text(): String` | 文字列なら中身。ほかは "" |
| `fn Json.intOrNull(): Int?` | 整数の数なら値。1.0 のような小数点つきの整数も読みます。ほかは null |
| `fn Json.int(): Int` | 整数の数なら値。ほかは 0 |
| `fn Json.doubleOrNull(): Double?` | 数なら値。ほかは null |
| `fn Json.double(): Double` | 数なら値。ほかは 0.0 |
| `fn Json.boolOrNull(): Bool?` | true か false なら値。ほかは null |
| `fn Json.bool(): Bool` | true か false なら値。ほかは false |
| `fn Json.ints(): Array<Int>` | 数の配列なら、その整数。ほかの要素は 0 |
| `fn Json.doubles(): Array<Double>` |  |
| `fn Json.strings(): Array<String>` | 文字列の配列なら、その中身。ほかの要素は "" |

## `stdlib/time.ln`

日付と時刻。UTC からのずれを分で持ち、1970-01-01T00:00Z からのミリ秒（Int）と行き来します

| 宣言 | 内容 |
| --- | --- |
| `fn epochMillis(): Int` | 1970-01-01T00:00Z からのミリ秒 |
| `fn zoneOffset(): Int` | この機械の時間帯の、UTC からのずれ（分）。日本なら 540 |
| `fn daysFromCivil(year: Int, month: Int, day: Int): Int` | 1970-01-01 からの日数。月と日が範囲を外れていても、そのまま数えます |
| `fn civilFromDays(days: Int): Array<Int>` | 1970-01-01 からの日数を、年・月・日に |
| `record DateTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, millisecond: Int, offset: Int)` | 日付と時刻。offset は UTC からのずれ（分）です。`now()`、`fromMillis()`、`dateTimeOf()`、`parseDateTime()` で作ります |
| `fn fromMillis(millis: Int, offset: Int = …): DateTime` | 1970-01-01T00:00Z からのミリ秒を、その時間帯の日付と時刻に |
| `fn now(): DateTime` | 今。この機械の時間帯で |
| `fn utcNow(): DateTime` | 今。UTC で |
| `fn dateTimeOf(year: Int, month: Int, day: Int, hour: Int = …, minute: Int = …, second: Int = …, millisecond: Int = …, offset: Int = …): DateTime` | 日付と時刻を組み立てます。範囲を外れていればエラー |
| `fn parseDateTime(text: String, offset: Int = …): DateTime?` | `2027-01-02`、`2027-01-02T10:05`、`2027-01-02T10:05:09.123+09:00`、末尾の `Z` を読みます。 時間帯がなければ offset の時間帯（省けば UTC）とします。読めなければ null |
| `fn daysBetweenDates(a: DateTime, b: DateTime): Int` | a から b までの日数。日付だけを見ます |

`DateTime`のメソッド:

| メソッド | 内容 |
| --- | --- |
| `fn toMillis(): Int` | 1970-01-01T00:00Z からのミリ秒 |
| `fn withOffset(offset: Int): DateTime` | 同じ瞬間を、別の時間帯で |
| `fn toUtc(): DateTime` |  |
| `fn plusMillis(millis: Int): DateTime` |  |
| `fn plusSeconds(seconds: Int): DateTime` |  |
| `fn plusMinutes(minutes: Int): DateTime` |  |
| `fn plusHours(hours: Int): DateTime` |  |
| `fn plusDays(days: Int): DateTime` | 日だけを進めます。時刻はそのままです |
| `fn plusMonths(months: Int): DateTime` | 月を進めます。日が月の長さを超えれば、月末にします |
| `fn weekday(): Int` | 曜日。0 が日曜、6 が土曜 |
| `fn dayOfYear(): Int` | その年の何日目か。1月1日が 1 |
| `fn dateText(): String` | 日付だけ。`2027-01-02` |
| `fn timeText(): String` | 時刻だけ。`10:05:09` |
| `fn toString(): String` | ISO 8601。`2027-01-02T10:05:09.123+09:00`。ミリ秒が 0 なら省きます |
| `fn format(pattern: String): String` | 書式に沿った文字列。`yyyy` 年、`MM` 月、`dd` 日、`HH` 時、`mm` 分、`ss` 秒、`SSS` ミリ秒、`M` `d` `H` `m` `s` は0詰めなし、 `E` は曜日（Sun..Sat）、`xxx` は `+09:00`、`Z` は `+0900`。ほかの文字はそのままです |

## `stdlib/regex.ln`

正規表現。Lunet だけで書いてあるので、どの実行方式でも同じに動きます。

| 宣言 | 内容 |
| --- | --- |
| `record Match(value: String, start: Int, end: Int, groups: Array<String?>)` | 見つかったところ。start と end は文字の位置（end は含まない）。groups は `( )` ごとの文字列で、合わなかった組は null |
| `class Regex(val pattern: String, val ignoreCase: Bool)` | コンパイル済みの正規表現。`regex("\\d+")` で作ります |
| `fn regex(pattern: String, ignoreCase: Bool = …): Regex` | 正規表現を作ります。書き方が違えばエラー。`ignoreCase` で大文字と小文字を区別しません |
| `fn tryRegex(pattern: String, ignoreCase: Bool = …): Result<Regex, String>` | 正規表現を作ります。書き方が違えば、その理由が Failure に入ります |

`Match`のメソッド:

| メソッド | 内容 |
| --- | --- |
| `fn group(n: Int): String` | n 番目の `( )` の文字列。0 は全体。なければ "" |

`Regex`のメソッド:

| メソッド | 内容 |
| --- | --- |
| `fn matches(text: String): Bool` | 文字列全体が合うか |
| `fn containsMatch(text: String): Bool` | 合うところがあるか |
| `fn find(text: String, from: Int = …): Match?` | 最初に合うところ。なければ null |
| `fn findAll(text: String): Array<Match>` | 合うところをすべて、前から順に。重なりません |
| `fn replace(text: String, replacement: String): String` | 合うところを replacement で置き換えます。`$1` は組、`$0` は全体、`$$` は `$` |
| `fn replaceWith(text: String, change: (Match) -> String): String` | 合うところを、関数の結果で置き換えます |
| `fn split(text: String): Array<String>` | 合うところで分けます |
