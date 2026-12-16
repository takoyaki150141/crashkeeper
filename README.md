# CrashKeeper

サーバーtick中に発生した例外を握り潰して、原因MODのNPEでも**サーバーを落とさず続行**する NeoForge 1.21.1 向けサーバー軽量MOD。

Paper サーバーと同じく「例外をログに残してtickを続行」する挙動を、Mixinでvanillaサーバーに追加します。

## これで防げるもの

- 原因不明の `NullPointerException` などによる鯖落ち（どのMODが原因でも効く）
- 壊れたエンティティ・ブロックエンティティによる毎tickクラッシュ（該当エンティティのtickだけを飛ばして続行）
- パケット処理・プレイヤー処理の例外による鯖落ち
- 巨大な同期データによる接続切断（`DecoderException` / `Payload may not be larger than N bytes`）

握った例外はログに残るので、原因MODの特定は通常どおり可能です。ピンポイント修正やパケット上限緩和が実際にクラッシュ・切断を防いだ場合も、`[CrashKeeper]` 付きのログを出します（`logThrottleSeconds` で抑制中はDEBUGレベル）。

さらに、vanilla由来の既知NPEは握り潰さず**原因箇所をピンポイント修正**します（該当箇所は正常に動作を続けます）。

| 修正 | 内容 | 設定 |
|---|---|---|
| `isAlliedTo` null NPE | 他MODがモブの復讐ターゲットやターゲットをnullにしたとき、`Entity#isAlliedTo(null)` がNPEでクラッシュする問題（MinecraftForge #7853）。vanilla内の同型のnull渡し（`ZombifiedPiglin` など）も含め、`Entity` と `AbstractIllager` のメソッド自体にnullガードを入れて全呼び出し元を一括で救済する | `fixVanillaNpe` |
| StorageDrawersレイキャストフリーズ | Sable（動的サブレベル）導入環境で、サブレベル上のドロワーを壊すとレイキャストの距離計算が爆発しフリーズする問題（StorageDrawers #1297、Lithium併用時はwatchdogにkill）。距離をプレイヤーreach相当の上限にclampして防ぐ。StorageDrawers導入時のみ適用 | `fixStorageDrawersRay` |
| エンティティセクション走査のCME・Set破壊 | `PersistentEntitySectionManager.updateChunkStatus` がセクション内のエンティティを走査中に、トラッキング解除などのコールバックがエンティティリストを書き換えて `ConcurrentModificationException` でワールドtickごと落ちる問題（Sable #384、Touhou Little Maid #1126）。走査前にリストをスナップショットして防ぐ。さらに `chunksToUnload` を `SafeLongSet` に差し替え、Touhou Little Maid #1146 のように走査中にチャンクSetが構造変更されて fastutil のイテレータが `ArrayIndexOutOfBoundsException` / `ConcurrentModificationException` を投げる問題も防ぐ | `fixEntitySectionCme` |
| Lithiumのクラス解析クラッシュ | クライアント専用クラスを参照するメソッドを持つMODのエンティティを追加すると、Lithiumのクラス解析中にNeoForgeのdist cleanerが `RuntimeException` を投げ、`ReportedException: Lithium Class Analysis` で落ちる問題（TACZ Turrets 4.4.x/4.5.0の `TurretEntity#hasMinigun` など）。dist cleaner由来の例外だけを `NoClassDefFoundError` に変換し、Lithium本来の安全なフォールバックに乗せる。Lithium導入時のみ有効 | `fixLithiumDistCleaner` |

## パケットサイズ上限の緩和

巨大な同期データでプレイヤーが切断される問題を、vanillaのパケットサイズ上限を緩和して防ぎます。サーバー側だけで動き、プレイヤーの導入は不要です。

| 対象 | vanillaの上限 | 緩和後の既定値 |
|---|---|---|
| パケット展開後サイズ（送受信） | 8MB | 32MB |
| 未登録カスタムペイロード（サーバー受信） | 32KB | 1MB |

- **展開後サイズ（`DecoderException: Badly compressed packet`）**: 圧縮後は小さいのに展開すると8MBを超えるようなデータ（大量の同期データなど）で、サーバーへの受信時とサーバーからの送信時に切断される問題
- **未登録ペイロード（`Payload may not be larger than N bytes`）**: 片側にしか入っていないMODが送る大きなデータで、サーバー受信時に切断される問題

上限はvanilla値より小さくできません（設定をいくら下げてもvanilla値が下限）。ペイロードは読み捨てられるだけで、大きくしても処理内容はvanillaのままです。

## 動作環境

| 項目 | 値 |
|---|---|
| Minecraft | 1.21.1 |
| ローダー | NeoForge 21.1.x |
| Side | サーバー・クライアントどちらでも動作（クライアントでは統合サーバーに有効、描画には介入しない） |

## 導入

`mods` フォルダにjarを入れるだけ。設定なしで有効になります。

**片側だけの導入でも動きます。**

- **サーバーのみ導入**： プレイヤーは導入不要。vanillaクライアントでも接続できます（NeoForge 1.20.5以降は接続互換性がネットワークチャネルの一致のみで判定され、このMODはチャネルを1つも登録しないため）
- **クライアントのみ導入**： シングルプレイ・統合サーバーで有効。MODを入れていないサーバーにも接続できます（その場合サーバー側では無効）

## 設定

`config/crashkeeper-server.toml`

| 項目 | 既定値 | 内容 |
|---|---|---|
| `enabled` | `true` | マスタースイッチ。`false` で例外を握らず通常どおりクラッシュ |
| `swallowEntityTicks` | `true` | エンティティtickの例外を握る（該当エンティティのtickだけ飛ばす） |
| `swallowBlockEntityTicks` | `true` | ブロックエンティティtickの例外を握る |
| `swallowLevelTicks` | `true` | ワールドtickの例外を握る（該当ディメンションの1tickを飛ばす） |
| `swallowConnectionTicks` | `true` | ネットワーク処理の例外を握る |
| `maxSwallowsPerTick` | `3` | 同一tickでの握り上限。超えると投げ直して通常どおりクラッシュ（安全弁） |
| `logThrottleSeconds` | `60` | 同一原因のログをこの秒数だけ抑制（抑制中はDEBUGレベル）。握り潰し・修正・上限緩和のすべてに適用 |
| `fixVanillaNpe` | `true` | vanilla由来の既知NPEのピンポイント修正（`isAlliedTo` null系） |
| `fixStorageDrawersRay` | `true` | StorageDrawersのレイキャスト距離clamp（#1297）。StorageDrawers導入時のみ有効 |
| `fixEntitySectionCme` | `true` | エンティティセクション走査のスナップショット化（Sable #384 のCME対策） |
| `fixLithiumDistCleaner` | `true` | Lithiumのクラス解析でdist cleanerの例外を安全なフォールバックへ変換（TACZ Turrets等。Lithium導入時のみ有効） |
| `packetSizeRelax` | `true` | パケットサイズ上限の緩和。`false` でvanillaの上限のまま |
| `maxUncompressedPacketSize` | `33554432` | パケット展開後サイズの上限（バイト）。vanillaは8388608（8MB） |
| `maxCustomPayloadSize` | `1048576` | 未登録カスタムペイロードの上限（バイト）。vanillaは受信32767（32KB） |

## 仕組み

サーバーのtick処理を二重の防衛線で握ります。

1. **個別握り（粒度が細かい）**
   - エンティティtick: 壊れた1エンティティのtickだけを飛ばす
   - ブロックエンティティtick: 壊れた1ブロックエンティティのtickだけを飛ばす
   - ワールドtick: 該当ディメンションの1tickを飛ばす
   - ネットワーク処理・プレイヤー処理: 該当処理の1tickを飛ばす
2. **最後の防衛線**: 上記で捕まらなかった例外（ServerTickEvent・オートセーブ等）を握る

さらに、1か所の失敗でそのディメンションの残りを止めないよう、次の単位でも個別に握ります。

- チャンク処理（距離管理・チャンクtick・チャンクごとのモブスポーン/ランダムtick・アンロード）
- レイド1件ごとのtick、エンドドラゴン戦
- スケジュール済みのブロックtick・流体tick
- ブロックイベント1件ごと
- カスタムスポナー、エンティティ管理tick、エンティティ1体ごとの処理

`OutOfMemoryError` などのJVMの致命的エラーは握らず、通常どおりクラッシュさせます。`enabled=false` にした場合は個別スイッチの設定にかかわらず例外を握らずに投げ直します。

同一tickで `maxSwallowsPerTick` を超えて握った場合は安全のため投げ直し、通常どおりクラッシュします（サーバーが壊れたまま握り続けるのを防ぐ）。

## 注意事項

- 握り潰しは症状の緩和であり、原因MODの修正の代わりにはなりません。ログに残った例外スタックで原因を特定し、該当MODの更新・削除を検討してください。
- 例外が発生したtickの一部処理は飛ばされます（該当エンティティの1tick、または該当ディメンションの1tick）。通常のプレイではほぼ気づかないレベルです。

## ライセンス

MIT
