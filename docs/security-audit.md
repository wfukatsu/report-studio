# 公開前セキュリティ監査（SCP-003）

- **実施日**: 2026-07-17
- **結論**: シークレット漏えいなし。npm 本番依存の既知脆弱性 0 件。
  既定パスワードの扱いを是正済み。**公開ブロッカーなし。**

## 1. シークレットスキャン（git 履歴全体）

- 方法: `gitleaks git` v8 系（既定ルールセット）
- 対象: 全 320 コミット / 約 38.9 MB
- 結果: **リーク検出 0 件**
- `server/scalardb.properties.example` は SQLite ローカルパスのみで資格情報なし。
  実運用設定 `server/scalardb.properties` は gitignore 済みであることを確認

## 2. 依存脆弱性（npm、production 依存）

- 方法: `npm audit --omit=dev`
- 監査前: 6 件（critical 1 / high 2 / moderate 3）
  - react-router 7.x 系: unauth RCE（GHSA-49rj-9fvp-4h2h）ほか → `npm audit fix` で解消
  - postcss / uuid: moderate → `npm audit fix` で解消
  - jspdf ≤4.2.0 ← dompurify ≤3.4.10（XSS 多数 + critical）→ **jspdf 2.5.2 → 4.2.1 へ
    メジャーアップグレードで解消**（使用 API は addPage/addImage/output のみで互換、
    ビルド・全テストで確認）
- 監査後: **0 件**
- dev 依存（vite/vitest 等のビルドチェーン）は配布物に含まれないため公開ブロッカー
  としては扱わない。CI の `npm audit` 定期実行は今後の改善項目

## 3. 既定パスワード（admin / changeme）の是正

- 従来: 起動のたびに admin ユーザーを ADMIN_PASSWORD（未設定時 changeme）で
  **無条件に上書き保存**していた。UI からパスワード変更しても再起動で
  changeme に巻き戻る挙動で、既定パスワード運用を事実上強制していた
- 是正後（`UserRepository.ensureDefaultUser`、テスト 5 本追加）:
  - admin 不在 → 作成（ADMIN_PASSWORD 未設定なら既定値 + **WARN ログで変更を促す**）
  - admin 存在 + ADMIN_PASSWORD 未設定 → **何も変更しない**
  - admin 存在 + ADMIN_PASSWORD 設定 → その値へリセット（ロックアウト復旧手段）
- README のログイン節に初回パスワード変更の誘導を明記
- SECURITY.md の本番運用チェックリストにも記載

## 4. 残課題（公開ブロッカーではない）

- Webhook シークレットの平文保存 → #73 で対応
- 認証コア（AuthController / FormSessionManager / RateLimiter）の単体テスト → #75
- CI への `npm audit` / gitleaks 定期実行の組み込み → #71 の後続改善

### その後の状況（2026-09）

上記「残課題」はいずれも解消済み:

- **Webhook シークレット**（#73）: `SecretCrypto`（AES-256-GCM、鍵は `WEBHOOK_SECRET_KEY`）で暗号化保存。
- **認証コアの単体テスト**（#75）: `AuthControllerTest` / `FormSessionManagerTest` / `RateLimiterTest` に加え、
  OIDC 導入（#499）で `AuthModeTest` / `AuthControllerOidcTest` と `auth/oidc/` 配下の
  `OidcConfigTest` / `OidcControllerTest` / `OidcMetadataTest` / `OidcTokenVerifierTest` / `OidcUserMapperTest` を追加。
- **CI の `npm audit`**: `ci.yml` の frontend ジョブで `npm audit --omit=dev --audit-level=high` を実行（本番依存の high 以上で失敗）。
  gitleaks の CI 組み込みは未着手。
- **OIDC レビューでの堅牢化**（#501、H1–H5 を修正）: 明示的なアカウント連携フロー（`/oidc/login?link=1`、ローカルセッションからのみ）、
  state Cookie（HttpOnly / SameSite=Lax / path 限定）と保留フロー上限・`/oidc/login` の IP 単位レート制限、
  JWKS 取得のタイムアウト / リトライ / 障害耐性の明示設定、`AUTH_MODE=oidc`/`both` の fail-closed 起動。

### その後の状況（2026-12、v1.1.1 / #555）

アーキテクチャレビュー Phase 1（#552）および依存関係更新で以下を強化済み:

- **保護名前空間・所有権認可**: `BindingResolveController` / `BindingQueryExecutor` で `SystemNamespaces.isProtected` を強制し、`report_studio` 等のシステムテーブル読み取りを遮断。PDF / サムネイル / バージョン / 一括生成 / ジョブ / 汎用 JSON エンドポイントに所有権・テンプレート一致チェックを追加。
- **セッション・キャッシュ即時失効**: `AdminUserController` によるユーザー削除・ロール変更・パスワードリセット時に、既存の Cookie セッション（`AuthController`）および OIDC Bearer キャッシュ（`OidcController`）を即時失効。最後の admin 降格ガードを追加。
- **CORS / CSRF / 認証境界**: 非 localhost の `ALLOWED_ORIGIN` 設定時は `localhost:5173-5200` の無条件許可を自動停止し、CORS と CSRF のオリジン判定を `AppConfig.isAllowedOrigin` に統一。`Authorization: Bearer` ヘッダ付きリクエストでの Cookie フォールバックを遮断。
- **リバースプロキシ・Docker 強化**: `TRUSTED_PROXIES`（`ClientIp`）による信頼プロキシ配下の実クライアント IP 解決を導入。`docker-compose.yml` の `ADMIN_PASSWORD` を既定空文字へ変更し再起動ごとのリセットを防止、`docker/nginx.conf` に `server_tokens off`・`client_max_body_size 5m`・SPA セキュリティヘッダを追加。
- **本番依存の脆弱性解消**: `dompurify` 3.5.1 / `react-router` 8.5.3 / `zod` 4.6.7 へ更新し、`npm audit --omit=dev --audit-level=high` は 0 件を維持。
