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
3. 現行のホーム配置・ジェスチャー・表示設定・収容判定を Compose 側に移し、既存の受け入れケースに従って画面操作・上書き更新・性能を測る。旧試験の起動先は `android.app.NativeActivity` に固定されているため、判定基準を保ったまま Compose の HOME Activity を起動する試験経路を用意する。配布用 Gradle ビルドへの切り替えはその結果を確認してから行う。今回の APK は `dev.quiet.launcher.prototype` のデバッグビルド。
