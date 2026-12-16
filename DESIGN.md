# CrashKeeper 設計メモ

サーバーtick中の例外を握り潰して続行するMODの設計と、動作テストの記録。NeoForge 1.21.1(21.1.268)、Minecraft 1.21.1、Java 21。

## 設計方針

本番サーバー(120MOD)で起きているのは、原因MODのnull系例外による鯖落ち。Paperサーバーと同じ「例外をログに残してtickを続行」の挙動を、Mixinでvanillaサーバーに追加する。

- 握り潰しは例外(try-catch)で処理する。無限ループ型のフリーズは握れないため、StorageDrawers #1297のように既知のフリーズは別途ピンポイント修正する。
- 動的無効化(原因MODだけ止める)はFMLの制約上不可能なので、クラッシュ自体を握る方針にした。
- 握った例外は統計に記録し、`/crashkeeper status`で確認できる。原因MODの特定は通常どおりログで行う。

## 防衛線構造

例外を握る箇所は2層。内側ほど粒度が細かく、外側ほど範囲が広い。

### 第1層: 個別握り

壊れた1単位のtickだけを飛ばし、ほかの処理は続行する。

| Mixin | 対象 | 握る範囲 |
|---|---|---|
| `LevelMixin` | `Level#guardEntityTick` 内の `Consumer.accept` | 該当エンティティの1tick |
| `LevelMixin` | `Level#tickBlockEntities` 内の `TickingBlockEntity.tick` | 該当ブロックエンティティの1tick |
| `MinecraftServerMixin` | `tickChildren` 内の `ServerLevel.tick` | 該当ディメンションの1tick |
| `MinecraftServerMixin` | `tickChildren` 内の `ServerConnectionListener.tick`、`PlayerList.tick` | ネットワーク・プレイヤー処理の1tick |

クライアント側(`isClientSide == true`)は握らない。クライアントは握るべきバグが違うため。

### 第2層: 最後の防衛線

`MinecraftServerMixin` が `runServer` 内の `tickServer` 呼び出し全体をwrapする。第1層の個別スイッチをOFFにして投げ直された例外(`SwallowLogger.Disabled`)以外の、`ServerTickEvent`・オートセーブ等を含むtick全体の例外を握る。

### 安全弁

同一tickでの握りを `maxSwallowsPerTick`(既定3)に制限する。超えたら`RuntimeException`で投げ直して通常どおりクラッシュさせる。サーバーが壊れたまま握り続けて、無限ループ的にtickが空回りするのを防ぐため。

### 汎用隔離（1か所の失敗で残りを止めない）

既知の不具合へのピンポイント修正とは別に、mod由来の未知の例外でも被害を最小限にするため、tick内の処理を細かい単位で隔離する。

- `ServerLevelMixin`: `ServerLevel.tick` 内のチャンク処理、レイド、エンドドラゴン戦、ブロックイベント（1件ごと）、スケジュール済みブロック/流体tick（1件ごと）、カスタムスポナー、エンティティ管理tick、エンティティ1体ごとの処理をそれぞれ握る。エンティティループは `checkDespawn` や乗車解除など `guardEntityTick` の外側も含む。
- `ServerChunkCacheMixin`: 距離管理更新、`tickChunks`、チャンクマップtick/アンロード、チャンク1つごとのモブスポーンとランダムtickを隔離する。チャンク1つの失敗で他のチャンクのtickが止まらない。
- `RaidsMixin`: レイド1件ごとの `Raid.tick` を隔離する。
- `LevelMixin`: 従来どおりエンティティtick本体とブロックエンティティtickを1件ごとに隔離する。
- 個別スイッチをOFFにしたときは `SwallowLogger.Disabled` を投げ、外側のラッパーや最後の防衛線はそれを握り直さず元の例外を投げ直す。`enabled=false` はすべての握りスイッチを無効にする。
- `SwallowLogger.record` は `VirtualMachineError`（`StackOverflowError` を除く）を握らず投げ直す。OOMなどの致命的な状態で壊れたJVMを続行させないため。

### 統計とスロットル

`SwallowLogger` が例外の署名(クラス+スタック上位3フレーム)ごとに回数と初回/最終時刻を記録する。同一署名のログは `logThrottleSeconds`(既定60秒)だけ抑制し、抑制中はDEBUGレベルで出す。抑制した回は最終出力時刻を更新しないので、例外が発生し続けてもthrottle秒ごとにWARNが出る。`CrashKeeperConfig` が未ロードの段階でも既定値で動作するよう、config参照は防御付き(`bool`/`intOf`)にしている。

例外の握り潰し以外でクラッシュ・切断を防いだ場面も `SwallowLogger.prevented(key, message, withStack)` で記録する。対象は `isAlliedTo(null)` のnullガード、StorageDrawersのレイキャスト距離clamp、パケット上限緩和で実際にvanilla上限を超えたパケット（展開後サイズの送受信・未登録ペイロード）を通したとき。握り潰しと同じ `logThrottleSeconds` で抑制し、初回とスロットル明けのWARNには `[CrashKeeper]` 付きのメッセージを出す。`isAlliedTo` の修正では呼び出し元スタックも添えて原因MODを特定できるようにし、回数は `preventedTotal()` として `/crashkeeper status` に表示する。

## ピンポイント修正

握り潰しだけでは「毎tick例外が出てログが流れる」状態になる既知バグは、原因箇所を修正する。configで個別に無効化できる。

### `isAlliedTo` null NPE(MinecraftForge #7853)

`Entity#isAlliedTo(Entity)` は引数を即座に`getTeam()`でdereferenceするため、nullを渡すとNPEになる。復讐ターゲット(`lastHurtByMob`)やターゲットを他MODがnullにした場合、`HurtByTargetGoal#alertOthers` 内の `mob.isAlliedTo(null)` でクラッシュする。

vanilla内にも同型のnull渡しは複数ある(`ZombifiedPiglin` の `isAlliedTo(getTarget())` など)。呼び出し元を1個ずつ塞ぐ方式は取りこぼすため、**メソッド自体にnullガードを入れて「nullは同盟関係なし(false)」とする**方式にした。

- `EntityMixin`: `Entity#isAlliedTo(Entity)` にHEAD注入、nullならfalse
- `AbstractIllagerMixin`: `AbstractIllager#isAlliedTo` はsuper呼び出し後に `other.getType()` をdereferenceするため、Entity側のガードだけではピリジャー系が漏れる。こちらにも同様のガードを入れる

`TamableAnimal`(owner比較はnull-safe)と`Evoker`(自前でnullチェック済み)は対応不要をvanillaソースで確認済み。

### StorageDrawers #1297(Sable互換のフリーズ)

StorageDrawersの `WorldUtils.rayTraceEyes`(本体とChameleonの2クラスに同名実装)は、レイの長さを「プレイヤーの目からターゲットブロック中心までの距離+1」で決める。Sable(動的サブレベル)上のドロワーでは`blockPos`がサブレベルのローカル座標なのに`eyePos`は親ワールド座標のため、距離が数百ブロックに膨らむ。異常に長いレイキャストがフリーズの原因で、Lithium併用時はwatchdogにkillされる。

issue内のlaxadeRの分析によると、Sableの`level.clip`はサブレベル対応済みで、レイを現実的な長さにするだけで正しくヒットする。プレイヤーが操作できるブロックはreach(約5ブロック)以内であるため、**距離を10にclampする**だけで、正常ケース(距離10未満)は完全にno-op、異常ケースだけ防げる。

- `WorldUtilsMixin`: `targets`に本体とChameleonの2クラスを指定し、`Vec3.distanceTo` の返値をclamp
- `crashkeeper.storagedrawers.mixins.json` を別configにして、`neoforge.mods.toml` の `[[mixins]]` で `requiredMods = ["storagedrawers"]` を指定。StorageDrawers導入環境でのみ適用される
- `required = false` にしている。クラッシュ耐性MODが原因で起動に失敗するのを避けるため(ターゲット変更時は警告ログが出る)
- pythongirl325の修正(座標変換)はSableCompanion依存が要るため採用していない

### Sable #384（`updateChunkStatus` の ConcurrentModificationException）

`PersistentEntitySectionManager.updateChunkStatus` は、セクションの可視状態が変わったときに `section.getEntities().filter(...).forEach(this::stopTracking)` などでエンティティを走査する。このコールバック（`EntityLeaveLevelEvent` のリスナーやテレポート処理など）が走査対象の `EntitySection` の中身を書き換えると、次の要素で `ConcurrentModificationException` になり、ワールドtick全体が落ちる。Sable #384 のスタックトレースはこの経路。

`PersistentEntitySectionManagerMixin` が `updateChunkStatus(ChunkPos, Visibility)` を `@WrapMethod` で包み、同じ状態遷移を再実装する。各走査の前にエンティティを `toList()` でスナップショットしてからコールバックを呼ぶので、途中でリストが書き換わっても走査は壊れず、残りのエンティティも処理できる。スナップショットとコールバック後のリストを比較し、実際に変更が起きていた（そのままならCMEになっていた）場合だけ `SwallowLogger.prevented` でログを出す。Touhou Little Maid #1126 のCMEもこの経路で防げる。

### Touhou Little Maid #1146（`chunksToUnload` 走査中のSet構造変更）

TLM自身の `PersistentEntitySectionManagerMixin` が `chunksToUnload.forEach` で `LongOpenHashSet` を走査している最中に、`handleChunkPreUnload` から `maid.teleportToOwner(owner)` が呼ばれて `chunksToUnload` が構造変更（rehash）される。fastutilのイテレータは新しいmaskと古い配列の組み合わせで配列外参照を起こしたり、`ConcurrentModificationException` を投げたりする。TLMのMixinコード自体は書き換えられないため、`PersistentEntitySectionManager` のコンストラクタ終了時（`@Inject(method = "<init>", at = @At("RETURN"))`）に `chunksToUnload` を `SafeLongSet` に差し替える。

`SafeLongSet` は `LongSet` を実装し、内部の `LongOpenHashSet` への操作を委譲しつつ、`forEach` / `removeIf` / `iterator` をスナップショット走査にする。各要素の処理前に現在もSetに含まれるかを確認するので、走査中にSetが変更されても壊れず、削除済みの要素は飛ばされる。TLMに限らず同じパターンで `LongOpenHashSet` を走査中に変更するMODにも効く。

### Lithiumクラス解析クラッシュ（TACZ Turrets等）

TACZ Turrets 4.4.x/4.5.0 の `TurretEntity#hasMinigun` は、ラムダの合成メソッドの引数にクライアント専用クラス `com.tacz.guns.client.resource.GunDisplayInstance` を持つ。タレットを設置すると `ServerLevel.addFreshEntity` からLithiumの `ReflectionUtil.hasMethodOverride` が呼ばれ、`Class.getDeclaredMethod` がそのメソッドを解決しようとする。専用サーバーではNeoForgeの `RuntimeDistCleaner` が `RuntimeException: Attempted to load class ... for invalid dist` を投げる。

Lithiumは `NoClassDefFoundError` を捕まえて「解析できないクラス」として安全に諦めるが、`RuntimeException` は別の `catch (Throwable)` に入り `ReportedException: Lithium Class Analysis` として致命的になる。`LithiumReflectionPatchMixin` が `hasMethodOverride` 内の `Class.getDeclaredMethod` 呼び出しを `@WrapOperation` で包み、dist cleaner由来の `RuntimeException` だけを `NoClassDefFoundError` に変換してLithium本来のフォールバック経路に乗せる。変換時は `SwallowLogger.prevented` でクラス名・メソッド名付きのログを出す。Lithium導入時のみ適用され、TACZ Turretsのバージョンには依存しない（4.6.0以降では何も起きない）。

## パケットサイズ上限の緩和

巨大な同期データでプレイヤーが切断される問題の対策。Connectivity等が解決している接続問題のうち、サーバー側だけで完結する部分を実装した。例外の握り潰しとは違い、切断そのものを起こさないのが目的。

### vanillaの上限(1.21.1)

NeoForge 21.1.268のdecompileソースで確認済み:

| 箇所 | 上限 | 発生する例外 |
|---|---|---|
| `CompressionDecoder.decode`(受信側・展開後サイズ) | 8388608(8MB) | `DecoderException: Badly compressed packet` |
| `CompressionEncoder.encode`(送信側・展開後サイズ) | 8388608(8MB) | `IllegalArgumentException: Packet too big` |
| `ServerboundCustomPayloadPacket`(サーバー受信の未登録ペイロード) | 32767(32KB) | `IllegalArgumentException: Payload may not be larger than N bytes` |
| `ClientboundCustomPayloadPacket`(クライアント受信の未登録ペイロード) | 1048576(1MB) | 同上(チェックはクライアント側で走る) |

いずれもNettyパイプライン上の例外で、`Connection.exceptionCaught` がそのプレイヤーの接続を切る。サーバー全体は落ちないが、該当プレイヤーは `Internal Exception: ...` で切断される。展開後サイズの超過は「圧縮後は小さいのに展開すると8MBを超える」データ(大量の同期データなど)で起きる。

### 実装

- `CompressionDecoderMixin` / `CompressionEncoderMixin`: `decode` / `encode` 内の定数 `8388608` を `@ModifyConstant` でconfig値化。`PacketLimits.uncompressedLimit` がvanilla値とのmaxを取るため、configで下げてもvanilla値を下回らない
- `DiscardedPayloadMixin`: 未登録ペイロードのフォールバック `DiscardedPayload.codec(id, maxSize)` を `@WrapMethod` で丸ごとラップし、`maxSize` をconfig値とのmaxに差し替える。このメソッドはデコード時に都度呼ばれるためconfigの変更が即反映される。lambdaの内部定数を書き換える方式(lambda番号に依存)を避けられる点でも、この場所を選んだ。Serverbound/Clientbound・PLAY/CONFIGの4呼び出し元を一括で扱える
- config値は `PacketLimits` から防御付きで読む。Nettyスレッドから呼ばれるため、未ロード時は既定値で動く(`SwallowLogger` と同じパターン)

### 対象外・限定事項

- `Varint21FrameDecoder` の3バイトvarint制限(フレーム長が約2MB圧縮後まで)は対象外。フレームデコーダは両側にあり、クライアント側はサーバーから変えられないため、サーバー側だけ緩和しても効果がない
- クライアント受信方向の未登録ペイロード1MB上限はクライアント側のチェックで、サーバー単独導入では緩和できない。NeoForge同士の接続では `GenericPacketSplitter` が大きなペイロードを自動分割するため、通常はこの上限に当たらない
- クライアント側の展開後サイズチェックは無効(`ClientHandshakePacketListenerImpl` が `setupCompression(threshold, false)` を呼び、`CompressionDecoder` は `validateDecompressed == true` のときしか上限チェックをしない。サーバー側は `true`)。そのため送信方向の緩和はvanillaクライアントでも受け入れられる
- NeoForgeの送信前ログ(`CompressionEncoder` 冒頭のデバッグ出力)はvanillaの定数で判定されるが、ログだけなので挙動に影響しない

## 片側だけの導入（サーバーのみ / クライアントのみ）

NeoForge 1.20.5以降（1.21.1含む）は接続互換性の仕組みが変わり、**MODリストの一致確認は廃止されている**。接続の成否はネットワークチャネル（ペイロード）のネゴシエーションのみで決まる。

ソース確認済みの根拠（NeoForge / FML 1.21.1）:

- FML 4.0.45の `IModInfo` には `DisplayTest` が存在しない（Forge 1.20.1時代の `displayTest` は廃止済み）
- `NetworkRegistry`（NeoForge 1.21.1）: 接続判定は `NetworkComponentNegotiator.negotiate` によるペイロード比較のみ。MODの有無・バージョンは見ない
- crashkeeperはペイロードを1つも登録しないため、どの組み合わせでもネゴシエーションに影響しない
- vanillaクライアント → NeoForgeサーバーも `initializeOtherConnection` で成功する（サーバー側に必須チャネルがなければ）
- SERVER設定の同期（`ConfigSync.receiveSyncedConfig`）: クライアントに当該MODの設定が未登録なら `Optional.ifPresent` で黙ってスキップされる。クライアント未導入でも落ちない

よって実装変更は不要。**サーバーのみの導入でプレイヤーはMOD不要**、クライアントのみの導入では統合サーバー（シングルプレイ）で有効で、MODなしサーバーへの接続もできる（その場合サーバー側では何もしない）。

クライアントのみ導入時の動作メモ:

- `MinecraftServerMixin` は統合サーバーにも適用される
- `LevelMixin` の個別握りは `isClientSide` でクライアントレベルをスキップする（設計どおり）
- `EntityMixin` / `AbstractIllagerMixin` のnullガードはクライアント側にも適用されるが、null時のfalse返しは無害
- リモートサーバーへ接続した場合、SERVER設定はデフォルト値（`loadDefaultServerConfigs`）で動く。config参照は防御付きなので未ロードでもクラッシュしない

### 実クライアントでの接続テスト（未実施）

実クライアント（GUI）での片側導入テストは未実施。理由は環境制約。開発用 `runClient` はLWJGLがモニターを要求するため、モニターのない非対話セッション（タスクスケジューラ経由の切断RDPセッションを含む）では `glfwGetPrimaryMonitor failed` で起動直後に落ちる。

手順とツールは整備済み（`test_singleside.ps1`、build.gradleの `-PclientNoMod` / `-PserverNoMod` / `-PquickPlay`）。実行する人がRDPまたはコンソールでログインした状態（画面のあるセッション）で実行すれば、クライアントは `--quickPlayServer localhost:25565` で自動接続し、サーバー側ログの `logged in with entity id` とRCONの `list` で接続成立を確認できる。

- `ServerWithMod` モード: MODありサーバー + MODなしクライアント（`-PclientNoMod`）
- `ClientWithMod` モード: MODなしサーバー + MODありクライアント（`-PserverNoMod`）

接続の根拠は前述のソース確認（ネゴシエーションはペイロードのみ比較、crashkeeperはペイロード0）のとおり。

## テスト

### 動作テスト(test_crashkeeper.ps1)

`gradlew runServer` をRCON付きで起動し、RCON経由でコマンドを送る。stdinからrunServerのjavaプロセスへパイプを渡す方法はGradle経由では届かなかった。RCONのパケットはvanillaの`RconClient`が1回の`read()`で10バイト未満を検知すると接続を切るため、1パケットを1回のWriteで送る必要がある。

手順: eula準備 → server.propertiesにRCON設定 → 起動 → `Done`待ち → RCONで`status`/`testcrash`/`status`/`stop` → ログ検証。

### 片側導入テスト(test_singleside.ps1)

サーバーとクライアントのどちらか片側だけにcrashkeeperを載せた状態で、もう片方を起動して接続が成立するかを確認する。`-Mode ServerWithMod`（サーバーのみ導入）/ `-Mode ClientWithMod`（クライアントのみ導入）で切り替える。クライアントのMOD除外は `-PclientNoMod`、サーバーのMOD除外は `-PserverNoMod`、起動後の自動接続は `-PquickPlay`（`--quickPlayServer localhost:25565`）で行う。自動接続の成否はサーバー側ログの `logged in with entity id` とRCONの `list` で判定する。

注意: クライアントはLWJGLのモニター取得が必要なため、モニターのないセッションからは起動できない（`glfwGetPrimaryMonitor failed` で即死する）。画面のあるセッションで実行すること。

### パケット上限緩和テスト(test_packet_mixins.ps1)

ネットワーク系のクラスは使われるまでロードされないため、RCONだけの起動テストでは`CompressionDecoder` / `CompressionEncoder` / `DiscardedPayload` のmixin適用を確認できない。このテストは生ソケットでゲームプロトコルのログインまで進めて、クラスロードを発生させる。GUIクライアントは不要。

手順: サーバー起動（online-mode=false） → 生ソケットでHandshake+LoginStart送信 → サーバーのcustom queryに応答 → login success受領 → login acknowledged送信（CONFIGフェーズへ切替） → 未知チャネルの40KBペイロード送信 → 小さなペイロード送信（生存確認） → RCONでstop。

`DiscardedPayload` は未知ペイロードのフォールバックデコード時に初めてロードされる（lambdaの内部で参照されているだけではロードしない）。そのため40KBの未知ペイロード送信は、クラスロードのトリガーと機能確認（上限緩和が実際に効くか）を兼ねる。受信側の`CompressionDecoder`はサイズマーカー0のフレームを長さ無制限で無圧縮として受け付けるため、40KBの送信も無圧縮フレームで行える。

### 結果(2026-12-09)

- mixin適用: `EntityMixin`、`LevelMixin`、`AbstractIllagerMixin`、`MinecraftServerMixin` がdebug.logで「Mixing」を確認
- `crashkeeper status` → `有効:yes / 処理tick:28 / 握りつぶし合計:0`
- `crashkeeper testcrash` → 次tickの`ServerTickEvent.Post`で意図的NPE
- 最後の防衛線(`wrapTickServer`)で握り潰し → `[CrashKeeper] サーバーtick全体 の例外を握って続行します(この原因は合計1回目)`
- `crashkeeper status` → `握りつぶし合計:1`、recentに記録
- サーバーは生き続け、`stop`で正常終了

パケット上限緩和（test_packet_mixins.ps1）:

- 新規3mixin（`CompressionDecoderMixin` / `CompressionEncoderMixin` / `DiscardedPayloadMixin`）の「Mixing」行をdebug.logで確認。CompressionDecoder/Encoderは圧縮有効化（set compression）の処理時に、DiscardedPayloadは未知ペイロード受信時に適用された
- 未知チャネルの40KBペイロードを送信 → 切断されず読み捨てられた。「Payload may not be larger」のログは出ていない（vanillaの上限32767バイトならここで切断する）。上限緩和が実際に効いている
- config3項目の追加により既存configの自動修正（`crashkeeper-server.toml is not correct. Correcting`）が走るが、これは正常な修正動作

### 未実施

- 本番環境相当での検証。refmapは生成していないが、NeoForge 1.20.5以降は実行時もMojmap名のためターゲット文字列は一致する。本番サーバーへ投入した際にmixin適用ログ(debug.logの「Mixing」行)で確認する。
- StorageDrawers+Sable環境でのフリーズ再現テスト。本番サーバーでSable上のドロワー破壊を試す。
- 展開後サイズ上限（8MB→config値）を実パケットでの動作確認。定数置換の適用（Mixing行）は確認済み。8MB超の圧縮パケットを実際に送るテストは未実施。
