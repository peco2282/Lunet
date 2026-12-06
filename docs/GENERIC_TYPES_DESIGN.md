# generic型の設計（承認済み・段階0〜5実装済み）

作成日: 2026-12-05。Phase 2の残項目「generic class／record／methodと宣言側in/out variance」の設計です。段階1は、構造・Editor・scope・Java実行（1a）と、型規則・Sandbox例（1b）に分けて実装します。

## 目標と範囲

```text
record Box<T>(value: T)
interface Source<out T> { abstract fn get(): T }
class Cell<T: Any>(var current: T) { fn swap(next: T): T => ... }
val box: Box<Int> = Box<Int>(1)
val number = box.value            // Int
```

対象外: 依存境界・複数境界、使用側variance（`Box<out T>`）、型引数を持つSAM型のラムダの引数型推論、配列のvariance。

## 現状と変更が必要な理由

- 名義型（`RecordType`／`ClassType`／`InterfaceType`）は宣言への参照`target`だけを持ち、型引数を表せません。
- `TypeParameter`のscopeは最寄りの関数だけです。
- `RecordValue`／`ObjectValue`は型引数を保持しないため、`is`／`as`や代入の実行時検査で`Box<Int>`と`Box<String>`を区別できません。
- フィールド型・メソッド署名は宣言の型をそのまま使っています。受け手の型引数で置換する必要があります。

## 設計

### 構造
- record／class／interfaceに`typeParameters`（既存`TypeParameter`を再利用）を追加する。
- 既存の3つの名義型に`typeArguments: Type[0..n]`を追加する。新しい型Conceptは作らない。既存モデルは空リストのまま有効。
- varianceは`TypeParameter`の任意プロパティ`variance`（空／`in`／`out`）。
- 継承側の`superType`／`interfaces`も同じ名義型なので、`class IntBox extends Box<Int>`を表現できる。
- 構築は既存の`RecordConstruction`／`ClassConstruction`の`type`子に型引数を書く。新しい式は不要。

### scope
型パラメータの候補は、内側から「メソッド → 包含する型宣言」の順。同名は内側が遮蔽し、照合は宣言identityで行う。

### 型の置換（中心になる部分）
「受け手の型 → メンバーを宣言した型」まで継承をたどり、型パラメータから実型引数への対応表を作ります。

1. 受け手`C<A>`の対応表を作る。
2. メンバーが祖先にある場合、`superType`／`interfaces`の型引数を現在の表で置換して次の表を作る。
3. フィールド型・引数型・戻り値型をその表で置換する。

- Java: この処理を1か所（`TypeArguments`の拡張）にまとめ、フィールド参照・代入・コピー更新・構築・メソッド呼出し・安全アクセスから使う。
- MPS: 現在はgeneric呼出しの置換ループが3規則にそれぞれ展開されています。同じ展開をメンバーアクセスの規則にも複製すると保守できないため、**`Lunet.behavior.mps`に置換用のメソッドを1つ作り、型規則から呼ぶ**ことを提案します。behaviorは現在空で、初めて使います。

### 部分型とvariance
- 名義型が同じ宣言なら、型引数ごとに比較する。指定なしは不変、`out`は共変、`in`は反変。
- 異なる宣言なら、実際の型を継承先の宣言まで置換して引き上げてから比較する。
- 宣言の検査: `out T`は出力位置（戻り値・不変フィールド）だけ、`in T`は引数位置だけ。`var`フィールドの型には不変の`T`だけを許す。関数型の引数位置では向きが反転する。

### 実行時
- `RecordValue`／`ObjectValue`に型引数を保持する（消去しない）。`is Box<Int>`を判定でき、既存の「実行時にも型を検査する」方針と揃うため。
- コピー更新は元の型引数を引き継ぐ。非同期用snapshotでもコピーする。
- 型引数の個数不一致・欠損・境界違反は、値引数を評価する前に`RuntimeError`にする。

## 段階

各段階で structure／editor／constraints／typesystem／Interpreter／テスト／Sandboxを揃え、**MPSのMakeとCheck Modelが通ってから次へ進みます**。

| 段階 | 内容 |
| --- | --- |
| 0 | 未確認の2.14〜2.17をMPSで確認する |
| 1 | `record Box<T>`: 構造、明示型引数での構築、フィールド参照の置換 |
| 2 | generic class／interfaceと継承越しの置換、不変の部分型 |
| 3 | genericメソッド（型の`T`とメソッドの`U`の併用） |
| 4 | 宣言側`in`／`out`と位置の検査 |
| 5 | 構築時の型引数推論（`Box(1)`） |

段階0と各段階の確認が必要な理由: このセッションの2.14〜2.17はXMLを直接編集しており、MPSで一度も生成していません。段階1は名義型の全利用箇所に影響し、behaviorの導入も含むため、失敗の切り分けができる状態で始める必要があります。

## 決めてほしいこと

| # | 質問 | 提案 |
| --- | --- | --- |
| 1 | 実行時に型引数を保持するか | 保持する |
| 2 | MPSの型置換をbehaviorに集約するか | 集約する |
| 3 | 型引数の省略（`Box(1)`） | 段階5まで明示必須 |
| 4 | variance | 宣言側だけ。段階4 |
| 5 | 生の型（`Box`を型引数なしで型として使う） | 禁止して診断する |
