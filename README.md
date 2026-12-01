# Lite Launcher

Niagara Launcher 風の、とても軽い自作 Android ランチャー（APK 約 34KB）。
AndroidX / Compose などの依存なし、Kotlin + 素の View だけで構成しています。

## 機能

- ホーム: 時計・日付とお気に入りアプリの縦リスト
- 上スワイプでアプリ一覧（検索つき）、下スワイプで通知パネル
- 右端のアルファベットインデックス（画面下半分、波エフェクト・スナップ付き）
  - シーク中は選択中の文字以外のアプリを非表示
  - 日本語のアプリ名はローマ字読み（漢字は英語名、または手動で読みを設定）で A–Z / # に分類
- 右スワイプでウィジェット置き場
- 長押しメニュー: お気に入り追加/並べ替え、読みを設定、非表示、アプリ情報、アンインストール
- 非表示にするアプリの一括選択（アプリ一覧の一番下）

## ビルド

Nix（NixOS / WSL 上の NixOS など）の環境を前提にしています。

```sh
nix-shell --run "./gradlew assembleRelease"
# または
./build.sh
```

リリースビルドは個人利用向けに debug 鍵で署名されます。

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
```

要件: minSdk 26 (Android 8.0) / targetSdk 35

## ライセンス

[MIT](LICENSE)
