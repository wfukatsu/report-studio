# Report Studio AI 操作インターフェース設計書

Report Studio を外部・内部の AI エージェント（Claude Code / Claude Desktop / Cursor / 社内ワークフロー / 将来の UI 内蔵 AI チャット）から**低トークン・高信頼・最小権限**で操作するための機能設計。

---

## 1. 現状（v1.1.1 時点）と課題

Report Studio にはすでに Phase 0 として CLI + Skill 基盤が実装されている（`docs/plans/2026-07-27-feat-agent-cli-interface-plan.md`）。

| 既存資産 | パス | 現状のカバレッジ |
|---|---|---|
| エージェント CLI | `scripts/cli/report-studio.mjs` / `scripts/cli/lib/` | `summary` / `outline`（短縮ハンドル `e1..`）/ `edit --ops` / `versions` / `pdf` / `thumbnail` / `batch` / `evaluate` / `bindings resolve` / `responses` / `jobs` / `db` |
| Agent Skill | `.claude/skills/report-studio/SKILL.md` / `references/` | コマンド一覧、4 つのオーサリング規約、トラブルシュート手順 |
| 認証基盤 | `ApiRoutes.java` / `ApiTokenController` | Bearer PAT（CSRF バイパス、セッション必須発行、OIDC PAT 7 日上限） |

### 残っている本質的ギャップ

1. **シェル非搭載クライアント・共有運用への未対応**: 現行はローカル CLI 前提のため、Claude Desktop 等の MCP クライアントや社内共有サーバー運用（マルチユーザー・リクエスト単位認証）に対応できていない。
2. **編集ロジックと不変条件が CLI 側に偏在**: `templates edit --ops` は 60KB の全文を GET → ローカル適用 → 全文 PUT しており、4 つの不変条件（`page.elements` 禁止・2 階層パス・要素型・未知キー）も CLI 側にしか無い。また楽観ロックに read-modify-write の競合窓が残る。
3. **視覚的フィードバックループの不足**: `GET /api/v2/templates/{id}/thumbnail` は 1 ページ目の静的サムネイルのみで、実データ・出力バリアント適用後の任意ページを画像として確認できない。
4. **未露出の既存 REST 機能**: バリアント指定 PDF（`variantId`）、Excel 生成、発行文書横断検索（`/api/v2/documents`）、回答登録・PDF・監査ログ、商品マスター、テナント情報、採番設定、スキーマライブラリ CRUD が AI 操作経路に乗っていない。
5. **最小権限と監査の不足**: 現行 PAT は発行ユーザーの権限を丸ごと継承するため、「閲覧＋PDF 出力のみ」「削除不可」といった AI 向けスコープ制限ができず、バージョン履歴も無制限に膨張する。
6. **要素スキーマの機械可読性不足**: `schemas/element-types.json` は 24 種の型名配列のみで、`formTable` や `repeatingBand` の詳細プロパティを AI が推測で誤記しやすい。

---

## 2. 全体アーキテクチャ

「**サーバーに単一の安全・高レベル操作層を集約し、CLI / MCP / 将来の UI 内蔵 AI のすべてが同じ契約を共有する**」構造とする。

```mermaid
flowchart LR
    subgraph Clients["AI クライアント"]
        CC["Claude Code / 端末エージェント"]
        MCPClient["Claude Desktop / Cursor / 社内 Bot"]
        UI["Report Studio UI (Phase 4: 内蔵AI)"]
    end

    subgraph Adapters["操作アダプタ層"]
        CLI["CLI + Skill\nscripts/cli/"]
        MCP["MCP Server (@report-studio/mcp)\nstdio / Streamable HTTP"]
    end

    subgraph Shared["共有ロジック & カタログ"]
        Lib["scripts/cli/lib/\nprojection / handles / http"]
        Cat["schemas/\nelement-catalog.json / openapi.yaml"]
    end

    subgraph Server["Report Studio Backend (Javalin)"]
        Auth["Scoped PAT + 監査メタデータ"]
        Ops["PATCH /api/v2/templates/{id}/ops\n原子的適用 + 楽観ロック + 不変条件 + 自動スナップショット"]
        Preview["POST /api/v2/templates/{id}/render-preview\n実データ・バリアント適用済みページ画像 (PNG/JPEG)"]
        Outline["GET /api/v2/templates/{id}/outline\n軽量投影"]
        Rest["既存 REST API (/api/v2/*, /api/v1/*)"]
    end

    CC --> CLI
    MCPClient --> MCP
    UI --> Ops
    CLI --> Lib
    MCP --> Lib
    MCP --> Cat
    CLI --> Auth
    MCP --> Auth
    Auth --> Ops
    Auth --> Preview
    Auth --> Outline
    Auth --> Rest
```

---

## 3. 機能設計

### 3.1 Phase 1: サーバー側 AI フレンドリー API 拡張 & 要素カタログ

1. **`PATCH /api/v2/templates/{id}/ops`**:
   - リクエスト: `{ expectedUpdatedAt?, dryRun?, autoSnapshot?, includeDefinition?, ops: [...] }`（`If-Match` ヘッダも受理）
   - 対応 op: `addPage`, `removePage`, `addElement`, `updateElement`, `moveElement`, `resizeElement`, `removeElement`, `setSchemaGroup`, `setSchemaField`, `setRule`, `setVariant`, `setPointer`
   - 不変条件（`page.elements` 禁止・2 階層 `fieldKey`・有効要素型・スキーマ識別子＆未知キー警告）＋ `ReportDefinitionValidator` をサーバー側で強制
   - `autoSnapshot: true`（既定）で更新前の版を自動保存し、`MAX_TEMPLATE_VERSIONS`（既定 50）超過時は古い世代を削除
   - `dryRun: true` で永続化せず diff/警告を返却（`includeDefinition: true` を併用すれば Phase 4 ブラウザエディタの Undo/Redo 連携にもそのまま使える）
2. **楽観ロック (`PUT /api/v2/templates/{id}`)**:
   - `If-Match` ヘッダまたは `expectedUpdatedAt` 不一致時に `409 VERSION_CONFLICT` を返却
3. **`POST /api/v2/templates/{id}/render-preview`**:
   - リクエスト: `{ data?, variantId?, page? (1-based, default 1), dpi? (72-200, default 150), format? ("jpeg"|"png", default "jpeg") }`
   - レスポンス: 画像バイナリ＋`X-Total-Pages`, `X-Page-Number`, `X-Pdf-Bytes`, `Cache-Control: no-store`
   - レート制限（10 req / 10s / user）＋最大 DPI 上限（200）
4. **`GET /api/v2/templates/{id}/outline`**:
   - 60KB 全文を返さず、ページ・セクション・要素一覧（短縮ハンドル `e1..`・座標・バインド）・スキーマ・ルール・バリアントの概要を直接返却
5. **`schemas/element-catalog.json`**:
   - `npm run generate:schema` を拡張し、全 24 要素型のカテゴリ・説明・必須/任意プロパティ・enum・最小 JSON 例を自動生成

### 3.2 Phase 2: スコープ付き PAT + AI 監査

1. **PAT スコープ**: `templates:read`, `templates:write`, `templates:delete`, `render:execute`, `responses:write`, `db:read`, `db:write`（既存トークンは後方互換で全非 admin スコープ）
2. **スコープ強制**: `ApiRoutes` で PAT リクエストの `(method, path)` に応じて検証し、不足時は `403 INSUFFICIENT_SCOPE`
3. **監査追跡**: PAT ラベルを `Principal` / MDC `actorToken` / `StatusAuditRepository` に記録
4. **管理 UI & CLI**: プリセット選択（標準 / AI 編集用・削除不可 / 読み取り・出力のみ）と `--scopes` オプション

### 3.3 Phase 3: MCP サーバー（`@report-studio/mcp`、`mcp/`）

- **トランスポート 2 モード**:
  - `stdio`（優先: Claude Desktop / Cursor / Claude Code 向け、`$REPORT_STUDIO_TOKEN` + `$REPORT_STUDIO_URL`）
  - Streamable HTTP（共有サーバー向け: リクエストごとの `Authorization: Bearer` を透過、資格情報を保持しない）
- **9 ツール（権限ティア `--tiers=read,write` 既定、`destructive` オプトイン）**:
  1. `template_inspect` (`read`)
  2. `template_mutate` (`write`)
  3. `template_delete` (`destructive`, `confirmTemplateId` 必須)
  4. `template_render` (`read`, `preview_image` は MCP ネイティブ `ImageContent` を返却)
  5. `template_diagnose` (`read`)
  6. `batch_jobs` (`write`)
  7. `responses_manage` (`write`)
  8. `master_data` (`read`/`write`)
  9. `scalardb_data` (`read`/`destructive`)
- **MCP Resources**: `authoring-rules`, `element-catalog`, `error-codes`, `templates/{id}/summary`
- `/api/v1/admin/*` は一切露出しない

### 3.4 Phase 4: ブラウザエディタ内蔵 AI チャット編集（次期設計）

- ブラウザエディタ内の AI チャットサイドパネルから `POST /api/v2/ai/chat`（BYOK LLM プロキシ / SSE ストリーム）経由で自然言語指示を送信
- 選択中の `selectedElementIds` と `activePageIndex`、`GET /outline`、`element-catalog.json` をプロンプトに自動注入
- LLM が生成した `ops[]` を `PATCH /api/v2/templates/{id}/ops` (`dryRun: true, includeDefinition: true`) で事前検証し、diff プレビューを提示
- ユーザー承認後、Zustand `pushHistory()` と連携して Undo/Redo 可能な形でキャンバスへ反映・保存
- 認証はブラウザセッション（Cookie + CSRF）をそのまま利用し、破壊的操作（削除・DB 行削除）はチャット経路では禁止
