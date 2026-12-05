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
