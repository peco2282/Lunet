package lunet.runtime;

/** The text of stdlib/prelude.ln; written by bootstrap/prelude.ln. */
final class Prelude {
    private Prelude() { }

    static final String SOURCE = """
            // どのファイルでも、importせずに使える型と拡張関数。使った名前があるファイルにだけ読み込みます。
            // 変えたら `bin/lunet --allow-files bootstrap/prelude.ln` で、2つの実装に埋め込む写しを作り直します

            /** 2つの値の組。`val (a, b) = pair` で受け取れます */
            record Pair<A, B>(first: A, second: B)

            // ---- どの型にも ----

            /** 値を関数に渡した結果 */
            fn T.let<T, R>(f: (T) -> R): R = f(this)

            /** 値を使って何かをして、その値を返します */
            fn T.also<T>(f: (T) -> Unit): T {
                f(this)
                return this
            }

            // ---- 配列 ----

            /** 要素がないか */
            fn Array<T>.isEmpty<T>(): Bool = this.length == 0
            /** 要素があるか */
            fn Array<T>.isNotEmpty<T>(): Bool = this.length > 0

            /** 最初の要素。空ならエラーです */
            fn Array<T>.first<T>(): T = this[0]
            /** 最後の要素。空ならエラーです */
            fn Array<T>.last<T>(): T = this[this.length - 1]
            /** 最初の要素。空なら null */
            fn Array<T>.firstOrNull<T>(): T? = if this.length > 0 then this[0] else null
            /** 最後の要素。空なら null */
            fn Array<T>.lastOrNull<T>(): T? = if this.length > 0 then this[this.length - 1] else null

            /** 条件に合う最初の位置。なければ -1 */
            fn Array<T>.indexOfFirst<T>(f: (T) -> Bool): Int {
                for i, x in this { if f(x) { return i } }
                return -1
            }

            /** 条件に合う要素がないか */
            fn Array<T>.none<T>(f: (T) -> Bool): Bool = !this.any(f)

            /** 要素ごとに f を呼びます */
            fn Array<T>.forEach<T>(f: (T) -> Unit) { for x in this { f(x) } }

            /** 番号と要素に f を使った結果 */
            fn Array<T>.mapIndexed<T, R>(f: (Int, T) -> R): Array<R> = collect as Array<R> {
                for i, x in this { yield f(i, x) }
            }

            /** 要素ごとの f の結果を、1つの配列につないだもの */
            fn Array<T>.flatMap<T, R>(f: (T) -> Array<R>): Array<R> = collect as Array<R> {
                for x in this { for y in f(x) { yield y } }
            }

            /** 同じ位置どうしの組。長さは短いほうに合わせます */
            fn Array<A>.zip<A, B>(other: Array<B>): Array<Pair<A, B>> = collect as Array<Pair<A, B>> {
                for i in 0 ..< (if this.length < other.length then this.length else other.length) { yield Pair(this[i], other[i]) }
            }

            /** 前から、条件に合う間だけ */
            fn Array<T>.takeWhile<T>(f: (T) -> Bool): Array<T> {
                val end = this.indexOfFirst((x) => !f(x))
                return if end < 0 then this else this[0 ..< end]
            }

            /** 前から条件に合う間を除いた残り */
            fn Array<T>.dropWhile<T>(f: (T) -> Bool): Array<T> {
                val start = this.indexOfFirst((x) => !f(x))
                return if start < 0 then [] else this[start ..< this.length]
            }

            /** 条件に合うものと、合わないもの */
            fn Array<T>.partition<T>(f: (T) -> Bool): Pair<Array<T>, Array<T>> = Pair(this.filter(f), this.filter((x) => !f(x)))

            /** size 個ずつに分けます。最後は短いこともあります */
            fn Array<T>.chunked<T>(size: Int): Array<Array<T>> = collect as Array<Array<T>> {
                for start in 0 ..< this.length step size {
                    yield this[start ..< (if start + size < this.length then start + size else this.length)]
                }
            }

            /** 1つずつずらした、size 個の並びすべて */
            fn Array<T>.windowed<T>(size: Int): Array<Array<T>> = collect as Array<Array<T>> {
                for start in 0 ..< this.length - size + 1 { yield this[start ..< start + size] }
            }

            /** groupBy が使う入れ物 */
            class Grouped<T>(var items: Array<T>) {
                /** 後ろに足します */
                fn add(item: T) { this.items = this.items.append(item) }
            }

            /** f の結果が同じものをまとめます。順は、初めて出た順です */
            fn Array<T>.groupBy<T, K>(f: (T) -> K): Array<Pair<K, Array<T>>> {
                var keys: Array<K> = []
                var groups: Array<Grouped<T>> = []
                for x in this {
                    val key = f(x)
                    val at = keys.indexOf(key)
                    if at < 0 {
                        keys = keys.append(key)
                        groups = groups.append(Grouped<T>([x]))
                    } else { groups[at].add(x) }
                }
                return keys.zip(groups.map((group) => group.items))
            }

            // ---- 数 ----

            /** 大きいほう */
            fn Int.max(other: Int): Int = if this > other then this else other
            /** 小さいほう */
            fn Int.min(other: Int): Int = if this < other then this else other
            /** low から high に収めた値 */
            fn Int.clamp(low: Int, high: Int): Int = if this < low then low else if this > high then high else this
            /** 大きいほう */
            fn Double.max(other: Double): Double = if this > other then this else other
            /** 小さいほう */
            fn Double.min(other: Double): Double = if this < other then this else other
            /** low から high に収めた値 */
            fn Double.clamp(low: Double, high: Double): Double = if this < low then low else if this > high then high else this

            // ---- 文字列 ----

            /** 長さが0か */
            fn String.isEmpty(): Bool = this.length() == 0
            /** 1文字でもあるか */
            fn String.isNotEmpty(): Bool = this.length() > 0
            /** 前から size 文字。足りなければ、あるだけ */
            fn String.take(size: Int): String = this[0 ..< size.clamp(0, this.length())]
            /** 前の size 文字を除いた残り */
            fn String.drop(size: Int): String = this[size.clamp(0, this.length()) ..< this.length()]
            /** old をすべて new に替えたもの */
            fn String.replace(old: String, new: String): String = this.split(old).join(new)
            /** 行に分けたもの */
            fn String.lines(): Array<String> = this.split("\\n").map((line) => line.removeSuffix("\\r"))

            /** width 文字になるまで、前に fill を足します */
            fn String.padStart(width: Int, fill: String = " "): String = fill.repeat((width - this.length()).max(0)) + this
            /** width 文字になるまで、後ろに fill を足します */
            fn String.padEnd(width: Int, fill: String = " "): String = this + fill.repeat((width - this.length()).max(0))
            """;
}
