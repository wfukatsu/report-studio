# 導入方法（セットアップ）

Report Studio を動かすための手順をまとめます。用途に応じて次のいずれかを選んでください。

- **とにかく試したい** → [Docker でのクイックスタート](#docker-でのクイックスタート)（Node.js / JDK 不要）
- **開発・改修したい** → [ローカルセットアップ](#ローカルセットアップ)
- **本番運用したい** → [本番構成](#本番任意の-jdbc-データベース)＋[環境変数](#環境変数)

---

## 前提条件

| ソフトウェア | バージョン | 用途 |
|-------------|-----------|------|
| Node.js | 20 以上（CI・Docker は 22 を使用） | フロントエンドのビルド・開発サーバー |
| npm | 10 以上 | 依存管理・スクリプト実行 |
| JDK | **21**（[Temurin](https://adoptium.net/) 推奨。macOS は `brew install openjdk@21`） | バックエンド（Gradle toolchain が Java 21 を要求） |
| Docker / Docker Compose | 任意 | コンテナでの一括起動 |

> **JDK バージョンに注意:** バックエンドの Gradle toolchain は Java 21 を要求します。既定の `java` が 21 以外の場合は `JAVA_HOME` を JDK 21 に向けてください。
> Gradle 本体は同梱の wrapper（`server/gradlew`）を使うため、システムへの Gradle インストールは不要です。
>
> ```bash
> # macOS + Homebrew の例
> export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
> ```

> **補足:** `package.json` に `engines` フィールドはありません。Node.js のバージョン要件はドキュメント上の推奨であり、強制はされません。

---

## Docker でのクイックスタート

Node.js や JDK を用意せず、フロントエンド + バックエンド + SQLite をワンコマンドで起動できます。

```bash
git clone https://github.com/wfukatsu/report-studio.git
cd report-studio

docker compose up --build
```

起動後、ブラウザで **http://localhost:8080** を開き、`admin` / `changeme` でログインします。

### 構成

`nginx` が静的アセットを配信し、`/api` をバックエンド（`backend:8080`）へ同一オリジンでリバースプロキシします。ブラウザからは単一オリジンに見えるため CORS 不要で、Cookie / CSRF が素直に機能します。構成の詳細は [`docker-compose.yml`](../docker-compose.yml) と [`docker/nginx.conf`](../docker/nginx.conf) を参照。

- **フロントエンド**（`Dockerfile`）: `node:22-alpine` でビルドし、`nginx:1.27-alpine` で配信。
- **バックエンド**（`server/Dockerfile`）: `eclipse-temurin:21-jdk` でビルド（`./gradlew installDist`）し、`eclipse-temurin:21-jre` で実行。SQLite DB は `/data` ボリュームに永続化。

### 運用オプション

| やりたいこと | コマンド |
|-------------|---------|
| ポート変更（8080 が使用中） | `APP_PORT=8090 docker compose up --build`（`ALLOWED_ORIGIN` は自動追従） |
| 公開 URL を指定して起動 | `ALLOWED_ORIGIN=https://reports.example.com docker compose up --build`（非 localhost 指定時は開発ポート許可を自動停止） |
| 初期パスワードを変更して起動 | `ADMIN_PASSWORD=... docker compose up --build`（既定は空文字のため、UI 変更後のパスワードは再起動後も保持） |
| リバースプロキシの信頼範囲を変更 | `TRUSTED_PROXIES=127.0.0.1,::1,10.0.0.0/8 docker compose up --build`（同梱 nginx 用に既定でプライベートレンジを設定済み） |
| 停止（データ保持） | `docker compose down` |
| 停止（データも削除） | `docker compose down -v`（名前付きボリューム `report-studio-data` を削除） |

> SQLite データベースは名前付きボリューム `report-studio-data` に保存され、コンテナ再作成後も残ります。

---

## ローカルセットアップ

フロントエンドとバックエンドを個別のプロセスとして起動する開発向け構成です。

### 1. 依存関係のインストール

```bash
git clone https://github.com/wfukatsu/report-studio.git
cd report-studio

# フロントエンド依存関係
npm install

# バックエンド設定ファイルのコピー（開発用は SQLite で追加設定不要）
cp server/scalardb.properties.example server/scalardb.properties
```

### 2. 起動

```bash
# フロントエンド + バックエンドを同時起動
npm run dev:full

# または個別に起動
npm run dev          # フロントエンド (http://localhost:5173)
npm run dev:backend  # バックエンド   (http://localhost:8080)
```

- 開発時、フロントエンド（5173）から `/api` へのリクエストは Vite の proxy 経由でバックエンド（8080）に転送されます（`vite.config.ts`）。バックエンドのポートを変える場合は `.env` に `VITE_API_PORT=<port>` を設定します（`.env.example` を参照）。

### 3. ログイン

ブラウザで `http://localhost:5173` を開きます。

| ユーザーID | パスワード |
|-----------|-----------|
| `admin` | `changeme`（初期値） |

> **⚠ セキュリティ:** 初期パスワードのまま外部公開しないでください。初回起動前に `ADMIN_PASSWORD` 環境変数を設定するか、ログイン後に管理画面からパスワードを変更してください。初期パスワードのまま起動するとサーバーログに警告が出ます。UI で変更したパスワードは再起動しても巻き戻りません（`ADMIN_PASSWORD` を設定して再起動した場合のみリセット）。詳細は [SECURITY.md](../SECURITY.md) を参照。

### フロントエンドのコマンド

```bash
npm run dev              # 開発サーバー起動 (http://localhost:5173)
npm run build            # 型チェック + ビルド (dist/)
npm run lint             # ESLint
npm test                 # テスト実行（watch モード）
npm test -- --run        # テスト一回実行
npm run test:coverage    # カバレッジレポート（ラチェット閾値 — 現状値を下回ると失敗）
npm run storybook        # Storybook コンポーネントカタログ (http://localhost:6006)
```

単一テストファイルの実行:

```bash
npx vitest run src/lib/dataBinding.test.ts
```

### バックエンドのコマンド

```bash
npm run dev:backend      # バックエンド起動 (http://localhost:8080)
npm run test:backend     # バックエンドテスト（JUnit 5 + ゴールデン PDF 回帰テスト）
npm run seed             # サンプルテーブル・データを投入（Gradle SeedData。サンプル帳票 6 種の seed:samples とは別系統 → 「サンプル帳票」の節を参照）
```

> **注意（`build:backend`）:** `npm run build:backend` は `./gradlew shadowJar` を呼びますが、`server/build.gradle.kts` には Shadow プラグイン/`shadowJar` タスクが定義されていないため、このスクリプトは現状失敗します。実行可能な成果物を生成する動作する経路は `./gradlew installDist`（`server/build/install/` に自己完結ディストリビューションを生成、Docker ビルドと同じ方法）です。

---

## ScalarDB の設定

バックエンドのデータストアは ScalarDB 経由で扱います。設定は `server/scalardb.properties`（gitignore 対象。`server/scalardb.properties.example` をコピーして作成）または環境変数で行います。

### 開発（SQLite・既定）

`server/scalardb.properties.example` の内容:

```properties
scalar.db.storage=jdbc
scalar.db.contact_points=jdbc:sqlite:data/report-studio.db
scalar.db.username=
scalar.db.password=
scalar.db.jdbc.connection_pool.min_idle=1
scalar.db.jdbc.connection_pool.max_idle=5
scalar.db.jdbc.connection_pool.max_total=10
scalar.db.transaction_manager=jdbc
```

- DB ファイルはリポジトリルート基準の `data/report-studio.db`（`run`/`seed` タスクが `workingDir` をルートに設定するため）。
- テーブルは起動時に自動作成されるため追加設定は不要です。すべてのアプリテーブルは名前空間 `report_studio` に作成されます。

### 本番（任意の JDBC データベース）

`scalar.db.contact_points` を対象 DB の JDBC URL に変更し、`scalar.db.username` / `scalar.db.password` を設定します。

本アプリはすべてのデータアクセスを ScalarDB（3.19）経由で行うため、接続先は **ScalarDB が対応するデータベース**に限られます。本アプリは `scalar.db.storage=jdbc`（JDBC ストレージ + JDBC トランザクションマネージャ）で構築・検証しているため、実運用で選べるのは **ScalarDB の JDBC アダプタが対応する関係データベース**です。

| データベース | 備考 |
|--------------|------|
| **PostgreSQL** | Amazon Aurora PostgreSQL / YugabyteDB / AlloyDB など PostgreSQL 互換も同マッピングで利用可 |
| **MySQL** | Amazon Aurora MySQL / MariaDB / TiDB など MySQL 互換も同マッピングで利用可 |
| **MariaDB** | |
| **Oracle Database** | |
| **SQL Server** | |
| **IBM Db2** | |
| **SQLite** | 開発既定。単一ファイル・単一プロセス向け |

- **JDBC URL の例**:
  - PostgreSQL: `jdbc:postgresql://<host>:5432/<database>`
  - MySQL: `jdbc:mysql://<host>:3306/<database>`
  - SQL Server: `jdbc:sqlserver://<host>:1433;databaseName=<database>`
- **対応バージョンは ScalarDB のバージョンごとに異なります**。正確な組み合わせは ScalarDB 公式の対応マトリクス（<https://scalardb.scalar-labs.com/docs/latest/requirements>）を必ず確認してください。
- アプリのテーブルは起動時に名前空間 `report_studio` へ自動作成されます。帳票のデータバインド先テーブルも同じ ScalarDB インスタンス上のテーブルである必要があります（別系統の DB を混在させることはできません）。

> **NoSQL バックエンドについて**: ScalarDB 自体は Cassandra / Amazon DynamoDB / Azure Cosmos DB などの NoSQL にも対応しており、`SCALARDB_STORAGE`（下記）を切り替えれば理論上は指定可能です。ただし本アプリのコード（JDBC 接続プール設定を前提）とドキュメント・テストは **JDBC 経路のみを検証**しているため、非 JDBC バックエンドは動作保証外です。

### 環境変数によるオーバーライド

`SCALARDB_CONTACT_POINTS` が設定されている場合、環境変数がファイルより優先されます（Docker 構成はこの方式を使用）。

| 変数名 | 既定値 | 説明 |
|--------|-------|------|
| `SCALARDB_CONTACT_POINTS` | （未設定） | 設定すると環境変数ベースの構成が有効化される |
| `SCALARDB_STORAGE` | `jdbc` | ストレージ種別 |
| `SCALARDB_USERNAME` | （空） | 接続ユーザー |
| `SCALARDB_PASSWORD` | （空） | 接続パスワード |
| `SCALARDB_TX_MANAGER` | `jdbc` | トランザクションマネージャ |
| `SCALARDB_POOL_MIN_IDLE` | `1` | JDBC 接続プール min_idle（#274。properties ファイル使用時もファイル値を上書き） |
| `SCALARDB_POOL_MAX_IDLE` | `5` | JDBC 接続プール max_idle（同上。同梱の ScalarDB 3.20 では本プロパティは無視され警告が出ます） |
| `SCALARDB_POOL_MAX_TOTAL` | `10` | JDBC 接続プール max_total（同上） |

---

## 環境変数

| 変数名 | 既定値 | 説明 |
|--------|-------|------|
| `PORT` | `8080` | バックエンドの待受ポート |
| `ADMIN_PASSWORD` | （未設定。初回起動のみ `changeme` を生成） | 初期管理者パスワード。未設定時は初回起動時のみ既定値を作成（WARN ログ出力）し、UI で変更済みの既存 admin パスワードは再起動時に上書きしません。明示設定時のみ強制リセット（ロックアウト復旧用、#552） |
| `OIDC_ISSUER` | （未設定） | Keycloak（OIDC）ログインを有効化する Issuer URL。未設定なら自前認証のみ（[併用手順](#keycloakoidcログインの併用)） |
| `OIDC_INTERNAL_ISSUER` | `OIDC_ISSUER` と同じ | サーバから Keycloak に到達する URL（Docker 内部ホスト名など）。discovery / token / JWKS のみこの URL を使う |
| `OIDC_CLIENT_ID` | （未設定） | OIDC クライアント ID（必須） |
| `OIDC_CLIENT_SECRET` | （未設定） | クライアントシークレット（confidential client の場合のみ） |
| `OIDC_REDIRECT_URI` | `<ALLOWED_ORIGIN or http://localhost:8080>/api/v1/auth/oidc/callback` | Keycloak 側に登録するリダイレクト URI |
| `OIDC_POST_LOGIN_REDIRECT` | `/` | ログイン成功後にブラウザを戻す先 |
| `OIDC_POST_LOGOUT_REDIRECT` | リダイレクト URI のオリジン + `/` | RP-Initiated Logout 後の戻り先（Keycloak 側の許可リストに登録が必要） |
| `OIDC_ADMIN_ROLE` | `report-studio-admin` | `admin` にマッピングする IdP ロール |
| `OIDC_USER_ROLE` | （未設定） | 設定するとこのロールを持つユーザーだけがログインできる（未設定なら認証済み全員が `user`） |
| `OIDC_ROLE_CLAIM` | `realm_access.roles` | ロール配列を読むクレームのドットパス（クライアントロールなら `resource_access.<client>.roles`） |
| `OIDC_LINK_LOCAL_USERS` | `false` | `true` で、ローカルアカウントでログイン済みのユーザーがアカウント設定から自分の Keycloak ID を**明示的に**連携できる。ユーザー ID が一致するだけの暗黙リンクは行わない（常に `account_unavailable` で拒否） |
| `OIDC_SCOPES` | `openid profile email` | 要求するスコープ |
| `OIDC_PROVIDER_NAME` | `Keycloak` | UI に表示する IdP 名（「〜 でログイン」ボタン、認証列、連携画面）。Entra ID / Auth0 などでも使う場合に変更 |
| `AUTH_MODE` | `local`（`OIDC_ISSUER` 設定時は `both`） | 提供するログイン方式。`local` = ID/パスワードのみ（`OIDC_*` があっても OIDC は無効）、`oidc` = Keycloak のみ（パスワードログインは 403、モーダルのフォームも非表示）、`both` = 併用。`oidc`/`both` は `OIDC_ISSUER`・`OIDC_CLIENT_ID` が必須で、不足していると**起動に失敗**する（設定ミスで黙ってパスワードログインに戻らない）。`keycloak` は `oidc` の別名。不明な値はエラーログを出して推定値（未設定時と同じ）になる |
| `ALLOWED_ORIGIN` | （未設定） | CORS / CSRF Origin チェックで許可するオリジン（ブラウザの URL と一致させる）。非 localhost の本番オリジンを設定すると、ローカル開発用オリジン（`http://localhost:5173-5200`）の無条件許可が自動的に無効化されます（#552） |
| `TRUSTED_PROXIES` | （未設定 = プロキシヘッダ非信頼） | リバースプロキシの信頼 IP / CIDR をカンマ区切りで指定（例: `127.0.0.1,::1,172.16.0.0/12`）。接続元が一致する場合のみ `X-Forwarded-For`（右から左へ信頼ホップをスキップ）/ `X-Real-IP` を実クライアント IP としてレート制限・監査ログに採用します。同梱の `docker-compose.yml` では nginx 向けに既定設定済み（#552） |
| `LOGIN_RATE_LIMIT_MAX` | `5` | ログイン試行上限（IP / 窓あたり） |
| `LOGIN_RATE_LIMIT_WINDOW_MS` | `300000` | レートリミット窓（ミリ秒、既定 5 分） |
| `WEBHOOK_SECRET_KEY` | （未設定） | Webhook シークレット暗号化キー（Base64 32 バイト、例: `openssl rand -base64 32`）。未設定時は平文保存 + 起動時警告 |
| `COOKIE_SECURE` | （未設定） | `true` でセッション Cookie に `Secure` 属性を付与（HTTPS の `ALLOWED_ORIGIN` 指定時は自動） |
| `LOG_LEVEL` | `INFO` | ルートログレベル（`TRACE`/`DEBUG`/`INFO`/`WARN`/`ERROR`、#274） |
| `LOG_FORMAT` | （未設定） | `json` で 1 行 1 JSON の構造化ログ出力（logstash 形式）。未設定時は人間可読パターン |
| `MAX_REQUEST_SIZE` | `5000000` | HTTP リクエストボディの最大サイズ（バイト） |
| `CORS_DEV_PORT_RANGE` | `5173-5200` | CORS / CSRF で許可するローカル開発サーバのポート範囲（`lo-hi` 形式。`ALLOWED_ORIGIN` 未設定または localhost 指定時のみ有効） |

---

## Keycloak（OIDC）ログインの併用

自前認証（ScalarDB 上のユーザー + bcrypt + Cookie セッション + PAT）はそのままに、Keycloak による OpenID Connect ログインを**併用**できます。`OIDC_ISSUER` が未設定の環境は従来どおり動作します。

### 認証方式の選択（`AUTH_MODE`）

| `AUTH_MODE` | ログインモーダル | パスワードログイン API | Keycloak ログイン / Bearer JWT |
|---|---|---|---|
| `local`（既定） | ID/パスワードのみ | 可 | 無効（`OIDC_*` があっても登録しない） |
| `oidc` | 「Keycloak でログイン」のみ | 403 `LOCAL_LOGIN_DISABLED` | 有効 |
| `both`（`OIDC_ISSUER` 設定時の既定） | 両方 | 可 | 有効 |

`oidc` / `both` には `OIDC_ISSUER` と `OIDC_CLIENT_ID` が必要です。不足している場合は**起動時にエラーで停止**します（`AUTH_MODE=oidc requires OIDC_ISSUER and OIDC_CLIENT_ID`）。Keycloak 専用のつもりの環境が設定ミスで黙ってパスワードログイン可になるより、起動失敗で気付ける方が安全という判断です。未設定（推定モード）や `local` は従来どおり起動します。`oidc` にしてもローカルの `admin` アカウントは残るので、Keycloak 障害時は `AUTH_MODE=local`（または `both`）に戻して再起動すれば復旧できます。PAT（`rpat_…`）はどのモードでも使えます。

### 仕組み

- **ブラウザ**: ログインモーダルの「Keycloak でログイン」→ `GET /api/v1/auth/oidc/login`（Authorization Code + PKCE、state/nonce を検証）→ `GET /api/v1/auth/oidc/callback` で ID トークンを JWKS で検証し、**通常の Cookie セッション**を発行します。SPA はトークンを扱いません。
- **API / CLI**: Keycloak 発行のアクセストークンを `Authorization: Bearer <JWT>` で送ると認証されます（JWT 形状の Bearer は OIDC 検証のみに回り、PAT ストアは引きません。不透明な `rpat_…` は PAT としてのみ解決します）。Bearer で解決できるのは**既にアカウントがあるユーザーだけ**です。アクセストークン単体ではアカウントの自動作成もローカルアカウントへの紐付けも行わないため、先に一度ブラウザで Keycloak ログイン（または下記の明示連携）を済ませてください。ID トークン（`typ: ID`）やリフレッシュトークンは Bearer として受け付けません。
- **ユーザー**: 初回ログイン時に `provider=oidc`・パスワードなしのアカウントを自動作成します（`userId` は `preferred_username`、IdP の `sub` を `externalId` として保持）。ロールは `OIDC_ROLE_CLAIM` のロール配列から `OIDC_ADMIN_ROLE` → `admin`、それ以外 → `user` にマッピングし、ログインのたびに IdP の値で更新します。Keycloak 既定の「realm roles」マッパーは `realm_access` を**アクセストークンにしか**入れないため、コールバックでは ID トークンと一緒に返るアクセストークンも検証してロール元にします（Keycloak 側で ID トークンにロールを追加する設定は不要です）。
- **衝突と連携**: 同じ `userId` のローカルアカウントが既にある場合、Keycloak ログインは常に拒否します（`?oidc_error=account_unavailable`。ローカルのユーザー ID の存在を IdP ユーザーに知らせないため、理由はサーバログにのみ出ます）。ユーザー名が一致するだけでローカルアカウントを乗っ取れないようにするためです。既存のローカルアカウントで Keycloak も使いたい場合は `OIDC_LINK_LOCAL_USERS=true` にし、**ローカルでログインした状態で**アカウント設定の「Keycloak アカウントと連携」から連携します（`GET /api/v1/auth/oidc/login?link=1`）。連携後はパスワードと Keycloak のどちらでもログインでき、`/auth/me` の `oidcLinked` が `true` になります。
- **ログアウト**: OIDC セッションのログアウトは Keycloak の `end_session_endpoint` へ遷移し、SSO セッションも終了します（RP-Initiated Logout）。
- **パスワード・ロール**: OIDC で作成されたアカウントはアカウント画面・管理画面ともにパスワード変更が拒否され（`PASSWORD_MANAGED_EXTERNALLY`）、ロールは IdP のクレームがログインのたびに反映されるため管理画面からは変更できません（`ROLES_MANAGED_EXTERNALLY`）。表示名はローカルで編集でき、IdP の値で巻き戻されません。
- **PAT**: OIDC アカウントが発行する PAT は最長 7 日で必ず失効します（IdP 側の失効・降格はこのサーバには次回ログインまで伝わらないため、無期限トークンを許可しません）。ローカルアカウントの PAT は従来どおりです。
- **アクセストークンの拒否理由**: Bearer の JWT が 401 になる理由（署名・期限・aud・typ 等）は DEBUG レベルでのみ出力します。調査時は `LOG_LEVEL=DEBUG` で起動してください。

### 障害時の挙動

- Keycloak の discovery（`/.well-known/openid-configuration`）は遅延取得で、失敗すると 30 秒間は再試行せずに即座に失敗します（`?oidc_error=provider_unavailable` / Bearer は 401）。取得中の他のリクエストも待たされません。
- JWKS（署名鍵）は 5 分キャッシュされ（nimbus-jose-jwt の既定値）、Keycloak が一時的に落ちてもキャッシュ済みの鍵で既発行トークンの検証は続きます。鍵取得のタイムアウト 5 秒・リトライ・障害耐性（outage tolerant）は nimbus の既定（500 ms・リトライなし）を `OidcTokenVerifier` で明示的に上書きした設定です。
- state・nonce・セッションはプロセス内メモリに保持します。複数インスタンスで動かす場合は同一クライアントを同一インスタンスへ固定（sticky session）してください。

### Docker でローカル再現

```bash
OIDC_ISSUER=http://localhost:8180/realms/report-studio \
OIDC_INTERNAL_ISSUER=http://keycloak:8080/realms/report-studio \
OIDC_CLIENT_ID=report-studio \
docker compose --profile keycloak up --build
```

`keycloak` プロファイルは開発モードの Keycloak（http://localhost:8180、管理コンソール admin / admin）を起動し、`docker/keycloak/report-studio-realm.json` を取り込みます（public client `report-studio`、ユーザー `kc-admin` / `kc-user`、パスワード `changeme`）。この dev realm はクライアントの **Direct access grants を有効**にしているので、ブラウザなしでアクセストークンを取って Bearer 経路を試せます（本番クライアントでは無効にしてください）:

```bash
curl -s -d grant_type=password -d client_id=report-studio -d username=kc-admin -d password=changeme -d scope=openid \
  http://localhost:8180/realms/report-studio/protocol/openid-connect/token | jq -r .access_token
```

`APP_PORT` / `KEYCLOAK_PORT` を変える場合は、realm の `redirectUris`（8080 / 5173 固定）と `OIDC_ISSUER` も合わせて変更してください。CI では `e2e-oidc` ジョブが同じ realm を取り込んだ Keycloak コンテナに対して `e2e/oidc.spec.ts` を実行します（`OIDC_ISSUER` 未設定ならスキップ）。http://localhost:8080 を開くとログインモーダルに「Keycloak でログイン」が表示され、`kc-admin` でログインすると管理タブが使えます。

### ローカル開発（Vite + gradle）で使う場合

Vite が `/api` を 8080 へプロキシするため、コールバックは Vite のオリジンで受けます。`OIDC_*` はバックエンド（gradle）の環境変数です。`.env` は Vite しか読まないので、シェルで export するか下記のようにコマンドに前置してください:

```bash
OIDC_ISSUER=http://localhost:8180/realms/report-studio \
OIDC_CLIENT_ID=report-studio \
OIDC_REDIRECT_URI=http://localhost:5173/api/v1/auth/oidc/callback \
npm run dev:backend
```

（Keycloak だけを `docker compose --profile keycloak up keycloak` で起動しておきます。realm にはこの URI も登録済みです。）

### 本番 Keycloak に接続する場合

1. Keycloak の realm にクライアントを作成（Standard flow、PKCE S256、Valid redirect URIs に `OIDC_REDIRECT_URI` を完全一致で、Valid post logout redirect URIs に `OIDC_POST_LOGOUT_REDIRECT`。Direct access grants は無効）
2. realm ロール（既定 `report-studio-admin`）を作り、管理者に付与。全社共通 realm では `OIDC_USER_ROLE` も設定し、対象ユーザーだけがログインできるようにする
3. `OIDC_INTERNAL_ISSUER` を使う場合も、JWKS と token endpoint への経路は TLS（https）にする。平文 HTTP は署名検証の信頼をネットワークに委ねることになる
4. サーバに `OIDC_ISSUER` / `OIDC_CLIENT_ID`（confidential なら `OIDC_CLIENT_SECRET` も）と `ALLOWED_ORIGIN` を設定
5. Keycloak 専用運用にする場合は `AUTH_MODE=oidc`（`admin` のローカルアカウントは残るので、緊急時は `AUTH_MODE=local` に戻せば復旧できます）

## サンプルデータの投入

サンプルの帳票テンプレート 6 種（請求書・見積書・発注書・納品書・領収書・売上明細一覧）と、そのバインド先となる ScalarDB テーブル・行データを投入できます。売上明細一覧は繰り返しバンドの継続ページ分割（バンドフロー）を実演するサンプルで、明細 40 行がサーバ PDF で 3 ページに分割されます。

```bash
# 1) テンプレート JSON と db-seed.json を生成（決定論的・べき等）
npm run build:samples

# 2) バックエンド起動中に、テーブル作成・行 upsert・テンプレート保存を実行
npm run seed:samples
```

- `build:samples`（`scripts/sample-forms/build.mjs`）: `scripts/sample-forms/templates/` に 6 種のテンプレートと `db-seed.json` を生成。ID は SHA1 由来で決定論的なため何度実行しても同じ結果になります。
- `seed:samples`（`scripts/sample-forms/seed.mjs`、要バックエンド `:8080`）: ①`/api/v1/auth/login` でログイン、②HTTP API 経由で ScalarDB テーブルを作成・行を投入（生の SQLite 書き込みは不可、ScalarDB トランザクション層を通す）、③各テンプレートを admin 所有の公開テンプレートとして保存。作成した ID は `server/data/sample-form-ids.json` に記録され、再実行時は上書き（べき等）。
  - 環境変数: `API_BASE`（既定 `http://localhost:8080`）、`API_ORIGIN`（既定 `http://localhost:5173` — CSRF ガード用の Origin ヘッダ。サーバ自身のオリジンは CORS で拒否されるため Vite dev オリジンを送る）、`ADMIN_USER`（既定 `admin`）、`ADMIN_PASSWORD`（既定 `changeme`）。レートリミット（rows API 60 req/分）に当たった場合は 429 を自動リトライします。
  - テーブルは `demo.*` 名前空間（例: `demo.invmod_header`、`demo.delivery_items`）に作成されます。

> 別系統として `npm run seed`（Gradle の `SeedData`）もあります。こちらは Java からサンプルテーブル・データを投入します。

---

## スキーマ生成

テンプレート定義の JSON Schema は Zod スキーマから自動生成します。

```bash
npm run generate:schema
```

- `schemas/report-definition.schema.json`（JSON Schema draft 2020-12）を `src/lib/schemas/reportDefinition.ts` の Zod スキーマから再生成します。**手で編集しないでください。**
- 構造上限の単一ソースは `schemas/report-definition-limits.json`（手書き）で、フロントエンド（`src/lib/schemas/limits.ts`）とバックエンド（ビルド時に `processResources` でバンドル）の双方が同じ値を参照します。
- 生成物とのドリフトはテストで検出されます（`src/lib/schemas/jsonSchema.test.ts`、バックエンドの `ReportDefinitionValidatorTest`）。スキーマバインド系の変更後は `npm run generate:schema` を実行してコミットしてください。

---

## CLI

`scripts/cli/report-studio.mjs` は依存ゼロ（Node のグローバル `fetch` + 標準ライブラリのみ。前提条件どおり Node 20 以上を推奨、`fetch` 内蔵の 18 でも動作）の CLI です。GUI と同じサーバー API を叩くため、GUI と CLI を混在させたワークフローが可能です。

```bash
# 実行形式
node scripts/cli/report-studio.mjs <command> [options]
# または
npm run cli -- <command> [options]
```

- グローバルオプション: `--url <base>`（既定 `$REPORT_STUDIO_URL` または `http://localhost:8080`）、`--json`（機械可読出力）、`--help`。
- セッション Cookie は `~/.report-studio/cookies` に保存（`$REPORT_STUDIO_HOME` で変更可）。
- 状態変更コマンドは PAT（`tokens create` → `login --token <t>` または `$REPORT_STUDIO_TOKEN`）で認証してください。CLI は Origin ヘッダを送らないため、Cookie セッションでは `/api/v1/auth/*` 以外の書き込みが CSRF チェックで 403 になります。

### コマンド一覧

| カテゴリ | コマンド | 説明 |
|---------|---------|------|
| 認証 | `login [--user admin] [--password changeme]` | ログインしてセッションを保存 |
| 認証 | `login --token <t>` | PAT で認証（`$REPORT_STUDIO_TOKEN` でも可。書き込みはこちら） |
| 認証 | `whoami` | 現在のユーザー / ロールを表示 |
| 認証 | `tokens list` / `tokens create --label <用途>` / `tokens revoke <id>` | PAT の一覧 / 発行 / 失効（#195） |
| テンプレート | `templates list` | テンプレート一覧（id, name, visibility, updatedAt） |
| テンプレート | `templates summary <id>` | 概要（ページ数・要素種別ごとの件数・スキーマ・ルール）— まずこれ |
| テンプレート | `templates outline <id> [--page N]` | 要素一覧 TSV + 短縮ハンドル（`e1`, `e2`, …） |
| テンプレート | `templates get <id> [--out <file>] [--force]` | 定義 JSON の全文（40 KB 超は `--force` か `--out` が必要） |
| テンプレート | `templates create <name> [--from <id>] [--import <file>]` | 新規作成（`--from` で複製、`--import` で `.rds2.json` 読込） |
| テンプレート | `templates edit <id> --ops <ops.json> [--dry-run] [--expect-updated-at <iso>] [--no-snapshot]` | op ベースの部分編集（既定で編集前にスナップショット） |
| テンプレート | `templates validate <id> [--data <d.json>]` | 保存前検証（ローカル不変条件 + 検証ルール） |
| テンプレート | `templates thumbnail <id> [--out <file.jpg>]` | サムネイル JPEG を書き出し |
| テンプレート | `templates versions list <id>` / `versions snapshot <id>` / `versions restore <id> <vid>` | バージョン一覧 / 手動スナップショット / 復元（`edit` の undo） |
| テンプレート | `templates export <id> [--out <file>]` | エクスポート（既定 `<id>.rds2.json`） |
| テンプレート | `templates import <file>` | インポート |
| テンプレート | `templates delete <id> --yes` | 削除（完全削除・取り消し不可のため `--yes` 必須） |
| 診断 | `evaluate <id> --data <d.json>` | 計算ルールを評価（JEXL デバッグ） |
| 診断 | `bindings resolve <id> [--keys <keys.json>]` | ScalarDB バインドを解決（部分成功は HTTP 207） |
| 診断 | `schema list` / `schema infer --data <sample.json>` | スキーマライブラリ一覧 / サンプル JSON からスキーマ推論 |
| 出力 | `pdf <id> [--data <data.json>] [--out <file.pdf>]` | 単票 PDF を生成しファイルに保存 |
| 出力 | `batch <id> --csv <rows.csv> [--out <dir>] [--filename-template "{col}_{date}.pdf" \| --name <col>]` | CSV 1 行につき 1 PDF を生成（ヘッダはドット記法で入れ子に展開） |
| 回答 | `responses list <templateId>` | 回答一覧（id, status, submittedBy, summary） |
| 回答 | `responses status <templateId> <responseId> <draft\|issued\|sent\|void>` | 単一回答のステータス変更 |
| 回答 | `responses set-status <templateId> <status> (--ids a,b,c \| --status-from <old>)` | 複数回答の一括ステータス変更 |
| ジョブ | `jobs list` / `jobs status <jobId>` / `jobs cancel <jobId>` | ジョブ一覧（全種別）/ 詳細 / キャンセル・削除 |
| DB | `db tables` / `db rows <ns.table>` | ScalarDB の名前空間・テーブル一覧 / テーブルをスキャンして行を表示 |

詳細な使用例は `scripts/cli/README.md` を参照してください。

---

## CI/CD

`.github/workflows/ci.yml`（唯一のワークフロー）。トリガー: `main` への push、および全 PR。

4 ジョブ構成（Actions は SHA ピン + `permissions: contents: read`）:

- **frontend ジョブ**: Node 22 → `npm ci` → `npm run lint` → `npm run build`（型チェック + ビルド）→ `npm run typecheck:native`（TS7 native、tsconfig ごと）→ `npm audit --omit=dev --audit-level=high`（本番依存の high 以上で失敗）→ `npx vitest run --coverage --reporter=default`（カバレッジラチェット）→ `npm run build-storybook`。
- **backend ジョブ**: Temurin 21 → `cp server/scalardb.properties.example server/scalardb.properties` → `./gradlew spotlessCheck`（google-java-format AOSP）→ `./gradlew test jacocoTestCoverageVerification`（JUnit + ゴールデン PDF 回帰 + カバレッジラチェット）。失敗時はテストレポートをアーティファクトとしてアップロード。
- **e2e ジョブ**: Node 22 + Temurin 21 → Playwright（chromium）→ `npx playwright test`（`playwright.config.ts` がバックエンド :8080 と Vite :5173 を起動し、`admin`/`changeme` でログインするスモーク）。失敗時は Playwright レポートをアップロード。
- **e2e-oidc ジョブ**: `quay.io/keycloak/keycloak:26.3` を `docker run` で起動（`docker/keycloak` の realm を import）→ `AUTH_MODE=both` + `OIDC_*` を環境に与えて `npx playwright test e2e/oidc.spec.ts`（`OIDC_ISSUER` 未設定時はテスト側でスキップ）。

デプロイ/リリース用のワークフローは現時点で存在しません。
