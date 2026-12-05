# Android シェル移行の仕様改訂

Android シェル移行に適用する BASE-01 と第1節の実装言語の改訂です。[全体要件 v1.0](requirements.md) と [受け入れ計画](acceptance-plan.md) の凍結済み原本は比較基準として参照します。

検索、非表示判定、ホーム登録、設定の検証と永続化は Rust が担当します。Android の画面、ライフサイクル、権限、アプリの列挙・起動には Kotlin と Jetpack Compose を使用できます。Kotlin のシェルは UniFFI を通じて Rust コアを呼び出します。既存の Rust / egui / JNI ビルドも移行中は有効です。A01 では上記の実装境界と既存の API・ABI を確認します。A52 の試験アプリおよびデータ取り扱いに関する条件は維持します。

## 第1段階の試作

試作ではホーム指定、アプリ一覧、Rust による読み検索・非表示判定、アプリ起動、HOME 復帰を扱います。設定ファイルは読み取り専用で扱い、読み込みに失敗した場合は一覧を表示しません。試作 APK は別のアプリ ID（`dev.quiet.launcher.prototype`）でインストールし、現行の配布 APK と併用できます。現行製品からの更新インストール、設定とウィジェットの引き継ぎは、製品 ID と署名を使う移行試験で検証します。

JDK 17、Android SDK Platform 35、NDK 28.2.13676358、Rust 1.88 以上を用意します。Rust の Android ターゲットを追加し、リポジトリルートで次を実行します。

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo test --locked --manifest-path quiet-core-ffi/Cargo.toml
cd android
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Android の標準ホーム設定で「Quiet (Compose 試作)」を選びます。アプリ一覧で空欄・部分一致・かな入力を試し、アプリ起動後に端末の HOME 操作で戻ると検索欄の入力が消えることを確認します。

## 端末情報・外部ウィジェットの試作

- 天気は Rust の地点検証、Open-Meteo クライアント、更新周期、キャッシュ、古い応答の棄却を再利用する。地点は既存設定形式で保持し、空欄の保存で解除する。
- 画面時間は Kotlin が Usage Access の状態と端末イベントを取得し、Rust に集計を渡す。今日と直近24時間を切り替えられる。履歴を取得できない場合は未取得として表示する。
- 外部ウィジェットは既存のホスト ID と、設定内の登録 ID・名前を使う。権限の確認、バインド、構成画面の結果、提供元のビューからのテキスト取り出し、登録削除は Kotlin が Android API で処理する。
- メディアは既存の Rust ソースにもセッション別の Android 連携コードがある。Compose 版では通知アクセスが許可されたときにセッションを取得し、選択中のトークンに対応する操作を送る。通知本文は処理しない。操作対象の切り替えは試作のボタンで行う。

## 配布版へ切り替える条件

1. 更新試験用に、旧 APK と同じアプリ ID `dev.quiet.launcher` と署名、旧版より大きい versionCode を設定する。ウィジェットのホスト ID を同じ値に保ち、旧版で登録したウィジェットを残したまま上書きする。別 ID の試作では Android が保持するバインドの継承を検証できない。
2. API 28・33・35 と OPPO Reno7 A で、ウィジェット名と実データの表示、プロセス再起動後の復元、削除を確認する。許可・設定のキャンセル、保留中の再起動、使用状況・通知アクセスの拒否と許可、HOME 復帰も検査する。メディアは実際の2セッションで、選択中の対象だけが操作されるか確認する。
3. 現行のホーム配置・ジェスチャー・表示設定・収容判定を Compose 側に移し、既存の受け入れケースに従って画面操作・上書き更新・性能を測る。HOME のスモーク試験は Android が対象パッケージに対して解決した Activity を使う。画面内の旧 UI を前提とする凍結済みの受け入れケースは、Compose 版でも同じ判定ができる試験経路を別途用意する。配布用 Gradle ビルドへの切り替えはその結果を確認してから行う。今回の APK は `dev.quiet.launcher.prototype` のデバッグビルド。

## HOME スモーク試験

起動済みの試験用エミュレーターで、対象 APK をインストールし、HOME Activity の起動、描画、スワイプ時に別アプリへ遷移しないこと、標準ホーム指定後に他アプリから3回 HOME へ戻れることを確認する。Activity 名は Android のパッケージマネージャーから取得する。配布版と旧版のアプリ ID は `dev.quiet.launcher` なので、試作版を使う場合は `--package dev.quiet.launcher.prototype` を指定する。

```sh
cargo run --locked --no-default-features --example emulator_smoke -- \
  --adb /path/to/adb --serial emulator-5554 --apk /path/to/test.apk \
  --package dev.quiet.launcher.prototype
```

生成物の `resolved-home.txt` と `summary.json` に実際の HOME Activity が記録される。署名済みの旧配布 APK が arm64 専用の場合、上書き更新は arm64 対応の別途用意した試験環境で実施する。x86_64 のスモーク試験で旧配布 APK からの更新は判定しない。

## テスト全体の見直し

[既存のテスト構成](testing.md) と [受け入れ計画](acceptance-plan.md) を基準とする。Rust 側から Compose 側へ判定を移す場合も、要件 ID・閾値・フィクスチャを引き継ぐ。

| 試験群 | Compose 移行に使える証拠 | 残る検証 |
| --- | --- | --- |
| Rust ユニット・`requirements_v1` | 検索、非表示判定、収容計算、設定、天気、画面時間、メディアの共通ロジック。UniFFI のテストは読み検索、設定の読込失敗、旧形式からの更新、ウィジェット ID、画面時間の集計を扱う。 | 旧 egui 経由の操作テストは Compose の画面表示・コールバックを通らない。 |
| `nov16_*`、`boundaries_v1`、`navigation_edges_v1`、`font_controls_v1`、`drawer_order_revision_v1`、`overflow_notice`、`recovery_review_v1` | 文字表示、入力・ジェスチャー、収容、保存、リカバリーの期待値。 | Compose でお気に入り編集・並べ替え、表示設定と文字倍率、収容超過、復旧導線を実装し、同じ期待値で操作を検証する。 |
| `storage_faults_v1`、`memory_v1` | Rust の保存時の障害注入とカタログの部品メモリ測定。 | Android 上でのプロセス終了後の保持、ウィジェット登録との整合、Compose/JVM を含むメモリを別途測る。 |
| `emulator_smoke`、`android_requirements_v1`、`android_review_v1_1`、`widget_e2e` | HOME スモークは実際の HOME Activity を解決する。凍結済み試験は旧 UI の対照として実行できる。 | Compose で IME と戻る・HOME、同名起動先、非表示の編集、メディア二セッション、画面時間の権限、実ウィジェットの表示・再起動復元・削除、取消を実デバイスで検証する。 |
| `ocr_observer_v1`、`review_observers_v1_1` と観測再解析例 | OCR・座標判定・観測器そのものの回帰。 | Compose の新しい実画面で観測を取り直す。 |
| `apk_requirements_v1`、`check_update_apk` | 旧配布物の ABI・SDK・HOME 宣言・権限・ZIP 検査を参照する。更新の事前検査には実際の旧版と候補の APK を指定できる。 | 候補の APK/ZIP を対象に配布物の全条件を確認し、署名済み旧版から上書きした後の設定と Android 管理のバインドを検証する。 |
| `performance_gate_v1`、`performance_matrix_v1`、`reference_performance_v1` と性能検証例 | 既存の閾値、計測データの形式、判定器を使う。 | API 28/33/35 の機能試験と、OPPO Reno7 A での性能測定を Compose 版で実施する。 |

旧天気フィクスチャは JST の取得時刻を期待する。実行環境のローカル時間帯が異なると、失敗後も `09:00` を表示することを確かめるケースが失敗する。凍結済みの期待値に合わせ、ホストでの全件確認は次のように実行する。

```sh
TZ=Asia/Tokyo cargo test --locked --features android-check --all-targets --no-fail-fast
cargo test --locked --manifest-path quiet-core-ffi/Cargo.toml
```

既存の `run_acceptance_v1` で API ごとに繰り返す対象は `android_requirements_v1`。`android_review_v1_1` も各 API で確認する場合は `QUIET_SERIAL` を対象ごとに指定する。HOME スモークの Back 操作は画面操作の簡易確認として扱い、IME 表示中の Back 1 回で検索を解除する A11 の判定は別に残す。

更新の事前検査は実 APK のアプリ ID、単一署名者の証明書 SHA-256、増加した `versionCode` を照合する。署名を検証した APK を入力し、端末へのインストールは行わない。

```sh
cargo run --locked --no-default-features --example check_update_apk -- \
  /path/to/sdk/build-tools/35.0.0 /path/to/old.apk /path/to/candidate.apk
```

### 今回の実行結果

- JST、Android SDK、実際の旧版 0.4.2 を指定した Rust 全ターゲット実行は 267 成功・26 失敗。失敗の内訳は試験用 x86_64 APK と端末がそろわない Android 試験 22 件、固定名の旧 APK／配布 ZIP が無い APK 試験 2 件、OPPO の性能証拠が無い試験 1 件、旧版 0.4.2 の権限 A52 不適合 1 件。
- 旧版 0.4.2 のバイナリには `ACCESS_COARSE_LOCATION` がある。Compose 試作 APK を対象にしたバイナリ権限と自動バックアップの A52 試験は両方通過した。
- 更新の事前検査では、署名済み 0.4.1 から 0.4.2 への組合せが成功し、0.4.2 から別 ID の Compose 試作への組合せが拒否された。
- UniFFI の Rust テストは 4 件成功。Android Lint は完了し、Gradle のユニットテストは両モジュールともテストソースが無かった。

## Gradle の配布候補

`assembleRelease` は `dev.quiet.launcher` の arm64 用署名なし APK を生成する。試作の debug ビルドの ID は `dev.quiet.launcher.prototype`。更新元 0.4.2 の versionCode は 16778242。基準より大きい値を明示して候補を作る。

```sh
cd android
./gradlew :app:assembleRelease -PquietVersionCode=16778243 -PquietVersionName=0.4.3-rc1
```

署名なし APK を既存の配布証明書に対応する鍵で署名する。秘密鍵は配布ビルドの秘密管理から渡す。署名済み APK を候補 ZIP にまとめ、リポジトリルートで同じ APK を検査する。

```sh
python3 scripts/check_release_apk.py \
  /path/to/sdk/build-tools/35.0.0 /path/to/old.apk /path/to/candidate.apk \
  /path/to/distribution.zip --create-zip
```

既存の ZIP を検査する場合は `--create-zip` を外す。検査は実 APK の ID・署名・版・SDK・ABI・権限・HOME 宣言・バックアップ設定、16 KiB の APK 配置と ELF のロード境界、および ZIP 内の APK の SHA-256 を扱う。

Compose のホーム設定では、既存形式でのお気に入りの登録・解除・並べ替え、表示項目・明暗・文字倍率を扱う。拡張操作は旧 Rust コアのホーム容量計算を使って拒否できる。Compose の画面寸法・入力・ウィジェットを含む一画面での表示、旧版からの上書き更新、実機性能の受け入れ確認を配布前に行う。

Compose のウィジェット最低ラインを検査するには、未設定の使い捨て Android エミュレーターを起動し、既存の `build_acceptance_fixtures` が生成した `example.widget.description.apk` を使う。エミュレーターで test shell に AppWidget のバインド許可を設定できる状態で実行する。追加許可の操作そのものは別の受け入れ試験で確認する。

```sh
python3 scripts/check_compose_widget.py --serial emulator-5554 \
  --apk android/app/build/outputs/apk/debug/app-debug.apk \
  --fixture target/acceptance-fixtures/example.widget.description.apk \
  --out target/compose-widget-smoke
```
