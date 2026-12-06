# Report Studio AI 連携ガイド（MCP / CLI / Scoped PAT）

Report Studio は外部 AI エージェント（Claude Desktop / Claude Code / Cursor / 社内ワークフロー等）から**低トークン・視覚検証付き・最小権限**で操作できます。

---

## 1. スコープ付き API トークン（PAT）の発行

管理画面「**API トークン (PAT)**」または CLI から、用途に応じた最小権限スコープで PAT を発行します。

| プリセット | 付与スコープ | 用途 |
|---|---|---|
| **AI 編集用（推奨）** (`ai-edit`) | `templates:read`, `templates:write`, `render:execute`, `responses:write`, `db:read` | テンプレート作成・編集・プレビュー検証・PDF/Excel 出力（削除・DB 書込不可） |
| **読み取り・出力のみ** (`readonly`) | `templates:read`, `render:execute`, `db:read` | 帳票の調査・診断・PDF/プレビュー生成のみ |
| **標準** (`standard`) | 上記＋`templates:delete`, `db:write` | 削除や DB 行書込も許可する完全運用 |

> `/api/v1/admin/*`（ユーザー管理・サーバー設定・再起動）は PAT スコープでは一切許可されません。
> PAT からの操作はサーバーログ（MDC `actorToken`）と回答ステータス監査ログ（`viaToken`）にトークンラベル付きで記録されます。

```bash
# CLI から発行する場合（要ログインセッション）
npm run cli -- tokens create --label claude-desktop --preset ai-edit
```

---

## 2. ローカル MCP サーバー（`stdio` — Claude Desktop / Cursor / Claude Code）

ローカル環境では `stdio` トランスポートを使用します。

### Claude Desktop (`claude_desktop_config.json`)

```json
{
  "mcpServers": {
    "report-studio": {
      "command": "node",
      "args": ["/path/to/report-studio/mcp/src/stdio.mjs", "--tiers=read,write"],
      "env": {
        "REPORT_STUDIO_URL": "http://localhost:8080",
        "REPORT_STUDIO_TOKEN": "rpat_xxxxxxxxxxxxxxxx"
      }
    }
  }
}
```

### Claude Code

```bash
claude mcp add report-studio \
  -e REPORT_STUDIO_URL=http://localhost:8080 \
  -e REPORT_STUDIO_TOKEN=rpat_xxxxxxxxxxxxxxxx \
  -- node /path/to/report-studio/mcp/src/stdio.mjs --tiers=read,write
```

### Cursor (`.cursor/mcp.json`)

```json
{
  "mcpServers": {
    "report-studio": {
      "command": "node",
      "args": ["./mcp/src/stdio.mjs", "--tiers=read,write"],
      "env": {
        "REPORT_STUDIO_URL": "http://localhost:8080",
        "REPORT_STUDIO_TOKEN": "rpat_xxxxxxxxxxxxxxxx"
      }
    }
  }
}
```

---

## 3. 社内共有サーバー向け MCP（Streamable HTTP）

複数ユーザーで共有運用する場合は、資格情報をサーバー側に一切保持せず、**リクエストごとの `Authorization: Bearer <PAT or OIDC JWT>` をバックエンドへ透過**するステートレス Streamable HTTP モードで起動します。

```bash
REPORT_STUDIO_URL=http://report-studio-backend:8080 \
MCP_HOST=0.0.0.0 \
MCP_PORT=3100 \
MCP_TIERS=read,write \
npm run mcp:http
```

- **エンドポイント**: `POST http://<host>:3100/mcp`（必須ヘッダ: `Authorization: Bearer <token>`）
- **ヘルスチェック**: `GET http://<host>:3100/health`
- **分離設計**: リクエストごとに独立したステートレス MCP インスタンスを生成するため、同時接続ユーザー間でトークンや要素ハンドルが混線しません。

---

## 4. 提供ツール & Resources 一覧

### ツール（全 9 ツール・権限ティア制御）

起動フラグ `--tiers=read,write`（既定）で公開範囲を制御します。破壊的操作を含む `destructive` ティアは明示指定しない限り無効です。

| ツール | ティア | 主な `action` |
|---|---|---|
| `template_inspect` | `read` | `list` / `summary` / `outline`（短縮ハンドル `e1..`）/ `get_element` / `versions` |
| `template_mutate` | `write` | `create` / `duplicate` / `edit_ops`（サーバー原子的 `PATCH /ops`・自動スナップショット）/ `restore_version` / `set_visibility` |
| `template_delete` | `destructive` | `delete`（`confirmTemplateId === templateId` 必須） |
| `template_render` | `read` | `preview_image`（**実データ・バリアント適用済み画像をネイティブ ImageContent で返却**）/ `pdf` / `excel` / `validate` |
| `template_diagnose` | `read` | `evaluate`（JEXL）/ `resolve_bindings`（ScalarDB）/ `infer_schema` |
| `batch_jobs` | `write` | `submit_batch` / `list` / `status` / `cancel` |
| `responses_manage` | `write` | `list` / `get` / `submit` / `update_status` / `audit` / `export` / `documents_list` |
| `master_data` | `read`/`write` | `schemas_*` / `products_*` / `tenant_get` / `sequences_*` |
| `scalardb_data` | `read`/`destructive` | `tables` / `rows`（`read`）、`insert` / `update` / `delete`（`destructive`） |

### MCP Resources（常駐トークン 0 で詳細仕様を参照）

- `report-studio://guide/authoring-rules` — 4 つのオーサリング規約
- `report-studio://guide/element-catalog` — 全 24 要素型の機械可読カタログ（`schemas/element-catalog.json`）
- `report-studio://guide/error-codes` — エラーコード別の回復手順
- `report-studio://templates/{id}/summary` — テンプレート概要

---

## 5. 自律視覚検証ループの推奨手順

1. `template_inspect(action:"outline", templateId)` で短縮ハンドル（`e1`, `e2`…）と `updatedAt` を取得
2. `template_mutate(action:"edit_ops", templateId, ops, dryRun:true)` で不変条件と変更差分を確認
3. `dryRun:false` で適用（変更前スナップショットが自動保存され、`snapshotVersionId` が返る）
4. `template_render(action:"preview_image", templateId, data, variantId, page:1)` で実データ描画画像を目視確認
5. 文字切れ・重なり・マスキング漏れがあれば `edit_ops` で修正、または `restore_version` で即座に巻き戻し

---

## 6. CLI + Agent Skill（端末エージェント向け）

シェル搭載エージェント（Claude Code 等）では `.claude/skills/report-studio/SKILL.md` と `npm run cli --` も併用できます。

```bash
export REPORT_STUDIO_TOKEN=rpat_xxxxxxxxxxxxxxxx
npm run cli -- templates outline <id>
npm run cli -- templates edit <id> --ops ops.json --dry-run
npm run cli -- preview <id> --data sample.json --variant v-mask --page 1 --out /tmp/p1.jpg
npm run cli -- pdf <id> --data sample.json --variant v-mask --out /tmp/out.pdf
npm run cli -- excel <id> --data sample.json --out /tmp/out.xlsx
```

---

## 7. ブラウザエディタ内蔵 AI チャット（Phase 4 / BYOK）

デザイナー画面右サイドバーの **AI** タブから、自然言語で帳票レイアウト・スタイル・ルールを直接編集できます。

### 設定方法（BYOK: Bring Your Own Key）
以下のいずれかで LLM プロバイダ（OpenAI / Anthropic / Google Gemini / OpenAI 互換ゲートウェイ・Ollama）を設定します:

1. **管理画面 UI**: 管理タブ → **内蔵 AI 設定** からプロバイダ・モデル・API キーを保存（API キーは `SecretCrypto` により暗号化保存され、ブラウザへは返却されません）
2. **環境変数**:
   ```bash
   export AI_PROVIDER=openai            # openai | anthropic | gemini | openai_compatible
   export AI_API_KEY=sk-xxxxxxxx
   export AI_MODEL=gpt-4.1-mini         # 任意（プロバイダごとの既定値あり）
   export AI_BASE_URL=http://localhost:11434  # openai_compatible 利用時
   ```

### 編集フローと安全性
- 現在の編集中定義（未保存ドラフト含む）・表示中ページ・選択中要素 ID が自動でコンテキスト注入されます。
- 生成された `ops[]` はサーバー側 `TemplateOpsApplier` で 4 不変条件＋構造検証を通したうえで **変更プレビューカード** として提示されます（不変条件違反時は 1 回自動で自己修復リトライ）。
- **「キャンバスに適用」** を押すと Zustand の履歴スタックへ記録されるため、カード上の **「元に戻す」** または `Ctrl+Z` / `Cmd+Z` で即座に Undo 可能です。
- テンプレート削除や DB 行変更などの破壊的操作はチャット経路では一切実行できません。

---

## 関連ドキュメント

- 設計書（Phase 1〜3 および将来の Phase 4 ブラウザエディタ内蔵 AI チャット設計）: [docs/plans/2026-12-05-feat-ai-operability-design.md](plans/2026-12-05-feat-ai-operability-design.md)
- 要素カタログ（自動生成）: [schemas/element-catalog.json](../schemas/element-catalog.json)
- OpenAPI 仕様: [docs/openapi.yaml](openapi.yaml)
