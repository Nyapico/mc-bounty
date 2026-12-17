# DomBounty

日次・週次・月次の共通バウンティ（懸賞任務）を出す Paper 1.21.8 用プラグインです。参加は自動で、期間内に条件を満たすと報酬を受け取れます。

- 初期設定では無効です。`config.yml` のサーバー UUID・ワールド UUID・DB 接続先を自分の環境に合わせてから有効にしてください。
- DB のテーブルは `migrations/` の SQL で作成します。
- 報酬の支払いは、改造版の ExcellentEconomy と MySqlPlayerBridge が提供する API を前提にしています。単体では支払い機能は動きません。

## ビルド

`build.sh` を参照。Java 21 と Paper 1.21.8 の API が必要です。

## ライセンス

MIT
