# Data Recon — Java Backend

Java 21 + Maven backend that reconciles BANs against Google BigQuery and returns **only the
discrepancies** to the UI. No Spring Boot: HTTP is served by the JDK's built-in
`com.sun.net.httpserver.HttpServer`.

```
Frontend (React / Vite)
        │  POST /api/check-bans  {"bans":[...]}
        ▼
Java backend  ──►  Google BigQuery Java SDK  ──►  BigQuery
        │                                          │
        │                                          ├─ sql/product_feature_recon.sql
        │                                          └─ sql/account_status_recon.sql
        │
        └─ rows where Verdict = 100%  →  counted, then discarded (never serialised)
           rows where Verdict ≠ 100%  →  returned as `data`
```

Both checks run their reconciliation **live** against the OM / BRIM / C360 source tables in the
warehouse. Nothing is read from a pre-built `recon.*` table; the two queries under
[`src/main/resources/sql/`](src/main/resources/sql/) produce exactly the column names, in the same
order, that `recon.Prod_id_feat_mismatch` and `recon.account_status` used to hold, so the API
response is unchanged.

---

## 1. What you must supply

Three values, all in [`application.properties`](application.properties) in this folder.

| Setting | Example | Notes |
|---|---|---|
| `bigquery.projectId` | `chatbot-496406` | The project the query **jobs** run in and are billed to. The tables they read live in other projects and are named in the SQL |
| `bigquery.location` | `US` | The **region** the query runs in; it must match the source datasets' region |
| `bigquery.credentialsPath` | `C:/Users/you/.gcp/recon-sa.json` | Absolute path to the service-account JSON key |

`bigquery.dataset` and `bigquery.table` are still present but no longer used by the API — only by
`tools/AccountStatusTableLoader`, the one-off CSV loader.

The two column names the service classifies on are produced by
`sql/product_feature_recon.sql`:

| Setting | Value |
|---|---|
| `bigquery.banColumn` | `BAN` (STRING) |
| `bigquery.verdictColumn` | `Verdict` (STRING) |

**You do not need to know the rest of the schema.** Rows are mapped dynamically from the query's
result schema, so whatever the SELECT list returns is what the UI renders.

### Service account permissions

Two roles, but `dataViewer` now has to cover the source datasets in the warehouse projects — not a
dataset in your own project:

| Role | Scope |
|---|---|
| `roles/bigquery.jobUser` | `bigquery.projectId` (e.g. `chatbot-496406`) |
| `roles/bigquery.dataViewer` | `da-prod-dwh-dw01`: `DP_BASE_SNOW_V`, `DP_BASE_SNOW_CM_V`, `DP_BASE_C360_V` |
| `roles/bigquery.dataViewer` | `da-prod-rpt-finance`: `AV_BRSPD_DS_RAR`, `BRSPD_DS_RAR` |

The individual tables are listed by `GET /health` under `sourceTables`, and in
`BigQueryRepository.SOURCE_TABLES`. Without these grants every request answers:

```json
{"error":"Need access to the BigQuery. The service account used by this backend cannot read the OM / BRIM / C360 source tables ...","code":"BIGQUERY_ERROR"}
```

`bigquery.verifyOnStartup=true` dry-runs both queries at boot, so a missing grant is in the log and
on `/health` before anyone clicks anything. A dry run validates the SQL and every table permission
without scanning a byte.

Keep the key file **outside this repository**. `.gitignore` already blocks the common filenames,
but the safest place is somewhere like `C:\Users\<you>\.gcp\`.

### Changing the reconciliation logic

Edit the `.sql` files and restart — they are read from the classpath at startup, not compiled in.
Each writes its BAN filter as `{{BAN_KEY:<expression>}} IN UNNEST(@bans)`; `SqlTemplate` expands
that token according to `bigquery.banMatchMode`, and the BAN values themselves always stay a bound
query parameter. A file that never mentions `@bans` is rejected at boot rather than run unfiltered.

If a query stops returning a configured column, the API says so and lists the real ones:

```json
{"error":"Column 'BAN' (bigquery.banColumn) is not returned by the reconciliation query (src/main/resources/sql/product_feature_recon.sql). Available columns: ...","code":"CONFIGURATION_ERROR"}
```

---

## 2. Run it

```bash
cd Backend
mvn package                                   # produces target/data-recon-backend.jar (~51 MB, all deps included)
java -jar target/data-recon-backend.jar
```

On success:

```
============================================================
 Data Recon backend is ready
   POST  http://127.0.0.1:8787/check-bans
   GET   http://127.0.0.1:8787/health
============================================================
```

During development you can skip the packaging step:

```bash
mvn spring-boot:run
```

Then start the UI in a second terminal:

```bash
cd Frontend
npm install
npm run dev            # http://localhost:5173, proxies /api to :8787
```

Alternatively, build the UI once (`npm run build` in `Frontend`) and the backend will serve it
directly from `../Frontend/dist` — open <http://localhost:8787> and everything runs on one port.

---

## 3. API

Interactive Swagger documentation is available while the server is running:
<http://localhost:8787/swagger-ui.html> (OpenAPI JSON at `/v3/api-docs`).

`POST /check-bans` runs two independent checks on the submitted BANs:

1. **Feature reconciliation** (the original check) — `sql/product_feature_recon.sql`, one row per
   BAN/product/feature across OM and BRIM. Rows whose Verdict is not the healthy value are
   returned in `data`.
2. **Account status reconciliation** — `sql/account_status_recon.sql`, one row per BAN with its
   status in OM, C360 and BRIM. Accounts where the three disagree (after normalising each system's
   vocabulary, e.g. BRIM's `Z003-INACVOLNDISCNCT` counts as *inactive*) are returned in
   `accountStatus.data`. Set `bigquery.accountStatusTable=` (blank) to turn this check off.

### `POST /check-bans`  (alias: `POST /api/check-bans`)

The `/api` alias exists so the Vite dev-server proxy works unchanged.

**Request**

```json
{ "bans": ["BAN001", "BAN002", "BAN003"] }
```

**Response — discrepancies found**

```json
{
  "totalScanned": 3,
  "totalDiscrepancies": 1,
  "totalHealthy": 2,
  "rowsReturned": 3,
  "missingBans": [],
  "banColumn": "BAN",
  "verdictColumn": "Verdict",
  "columns": ["BAN", "Verdict", "billed_service", "provisioned_service"],
  "data": [
    { "BAN": "BAN002", "Verdict": "85%", "billed_service": "Fiber 1G", "provisioned_service": "Fiber 500M" }
  ],
  "sql": "SELECT *\nFROM `proj.ds.tbl`\nWHERE UPPER(TRIM(CAST(`BAN` AS STRING))) IN UNNEST(@bans)",
  "jobId": "data-recon-6f1c…",
  "elapsedMs": 812,
  "truncated": false,
  "message": "1 discrepancy found. 2 healthy rows were filtered out."
}
```

Entries in `data` are the **source rows verbatim** — keys are your real BigQuery column names.
`banColumn` and `verdictColumn` tell the frontend which of those keys to treat specially, which is
what lets the UI render an unknown table without a code change.

**Response — everything reconciled**

```json
{
  "totalScanned": 3,
  "totalDiscrepancies": 0,
  "totalHealthy": 3,
  "data": [],
  "message": "No discrepancies found. 3 accounts are fully reconciled (Verdict 100%)."
}
```

Healthy rows are dropped inside the service layer, so a 100% account is never serialised and
cannot reach the browser.

**Errors** — always JSON, never a stack trace:

```json
{ "error": "Provide at least one BAN in the \"bans\" array.", "code": "INVALID_REQUEST" }
```

| Status | `code` | Cause |
|---|---|---|
| 400 | `INVALID_REQUEST` | empty/oversized BAN list, malformed JSON |
| 405 | `METHOD_NOT_ALLOWED` | wrong HTTP verb |
| 500 | `CONFIGURATION_ERROR` | missing setting, wrong column name, unreadable key file |
| 502 | `BIGQUERY_ERROR` | BigQuery rejected, failed, or timed out |

### `GET /health`  (alias: `GET /api/health`)

Echoes the live wiring — usually the fastest way to answer "why is it returning nothing?":

```json
{
  "status": "UP",
  "bigQuery": "CONNECTED",
  "table": "proj.ds.tbl",
  "location": "US",
  "banColumn": "BAN",
  "banMatchMode": "NORMALIZED",
  "verdictColumn": "Verdict",
  "verdictRule": "format=auto healthy='100%' nullIsHealthy=false"
}
```

---

## 4. How the Verdict rule works

`bigquery.verdictFormat` controls what counts as "fully reconciled":

| Mode | Healthy when | Use for |
|---|---|---|
| `AUTO` | value equals `bigquery.healthyVerdict` (`100%`), **or** parses numerically to 100 | `'100%'`, `'100 %'`, `'100'`, `100`, `100.0` |
| `PREFIX` **← this query** | value *starts with* `bigquery.healthyVerdict` | `'100% Account, product, feature matches'` |
| `LITERAL` | exact string match only | strict string columns |
| `PERCENT` | numeric value == 100 | `FLOAT64`/`NUMERIC` percentages |
| `FRACTION` | numeric value == 1.0 | columns storing a ratio (`0.85`, `1.0`) |

### Why this project uses `PREFIX`

`sql/product_feature_recon.sql` builds `Verdict` as a sentence, not a bare percentage — the healthy
branch is the literal `'100% Account, product, feature matches'`, and the other branches are
sentences like `'Additional Product in C360'` or `'Product ID Mismatch'`.

The literal rule from the original spec, `Verdict != '100%'`, would therefore match **every row** and
filter nothing. `verdictFormat=PREFIX` with `healthyVerdict=100%` implements the intended rule —
"the verdict says 100%" — against the data as it actually is.

To pin it to the exact sentence instead, use:

```properties
bigquery.healthyVerdict=100% Account, product, feature matches
bigquery.verdictFormat=LITERAL
```

Two deliberate choices worth knowing:

- **`AUTO` never treats `1.0` as healthy.** A column storing ratios and a column storing percentages
  are indistinguishable from one row, and guessing wrong would make a genuine 1% account vanish.
  The server logs a one-time warning telling you to set `FRACTION` if it sees such a value.
- **A NULL or empty verdict is a discrepancy**, not a pass (`bigquery.nullVerdictIsHealthy=false`).
  Showing an extra row is a nuisance; hiding a broken account is a defect.

## 5. How BANs are matched

`bigquery.banMatchMode`:

- `NORMALIZED` *(default)* — compares `UPPER(TRIM(CAST(col AS STRING)))`, so pasted BANs match
  regardless of case or stray whitespace.
- `EXACT` — compares the column as stored. Preserves partition/cluster pruning; use this on very
  large tables where the normalised form would force a full scan.

The BAN list is always bound as an `ARRAY<STRING>` query parameter and expanded with `UNNEST` —
never string-concatenated — so a BAN containing a quote cannot alter the statement.

BANs with no matching row are reported in `missingBans` and surfaced in the UI as a notice. They
are **not** injected into the discrepancy table, because the backend has no row to show for them.

---

## 6. Configuration reference

Precedence, first hit wins:

```
-Dsystem.property   >   ENV_VAR   >   ./application.properties   >   jar defaults
```

Environment names are the key upper-cased with `.` → `_`, e.g. `bigquery.projectId` becomes
`BIGQUERY_PROJECT_ID`. That means the packaged jar never has to be rebuilt to bill its jobs to a
different project:

```bash
java -Dbigquery.projectId=other-project -jar target/data-recon-backend.jar
```

| Key | Default | Purpose |
|---|---|---|
| `server.host` | `127.0.0.1` | Bind address; use `0.0.0.0` to accept remote connections |
| `server.port` | `8787` | Matches the Vite proxy in `Frontend/vite.config.ts` |
| `server.threads` | `16` | HTTP worker pool |
| `server.stopDelaySeconds` | `5` | Drain window on shutdown |
| `cors.allowedOrigins` | `*` | Comma-separated origins, or `*`. Unused when going through the Vite proxy |
| `static.dir` | `../Frontend/dist` | Built UI to serve at `/`; ignored if absent |
| `bigquery.projectId` | — | **required** — project the query jobs run in and are billed to |
| `bigquery.dataset` | — | Unused by the API; only `tools/AccountStatusTableLoader` reads it |
| `bigquery.table` | — | Unused by the API; only `tools/AccountStatusTableLoader` reads it |
| `bigquery.location` | `US` | Region the query runs in; must match the source datasets |
| `bigquery.credentialsPath` | `$GOOGLE_APPLICATION_CREDENTIALS` | Service-account JSON key |
| `bigquery.banColumn` | `BAN` | Account-number column in the query's output |
| `bigquery.banMatchMode` | `NORMALIZED` | `NORMALIZED` or `EXACT`; drives the `{{BAN_KEY:…}}` expansion in the SQL |
| `bigquery.verdictColumn` | `Verdict` | Verdict column in the query's output |
| `bigquery.healthyVerdict` | `100%` | Value meaning "fully reconciled" |
| `bigquery.verdictFormat` | `AUTO` (set to `PREFIX` here) | `AUTO`, `PREFIX`, `LITERAL`, `PERCENT`, `FRACTION` |
| `bigquery.nullVerdictIsHealthy` | `false` | Whether NULL passes |
| `bigquery.accountStatusTable` | `account_status` | Non-blank enables the account-status check; blank disables it |
| `bigquery.verifyOnStartup` | `true` | Dry-runs both queries at boot to catch missing grants, region and SQL errors early |
| `query.maxBans` | `1000` | Request-size guard |
| `query.maxRows` | `10000` | Result-size guard; sets `truncated` when hit |
| `query.timeoutSeconds` | `120` | Job timeout |

Logs go to the console and to `logs/data-recon-backend.log` (14-day rotation), configured in
`src/main/resources/logback-spring.xml`.

---

## 7. Project layout

```
Backend/
├── application.properties              ← the file you edit
├── pom.xml
├── README.md
└── src/main/
    ├── java/com/brightspeed/datarecon/
    │   ├── DataReconApplication.java   Spring Boot entry point
    │   ├── config/
    │   │   ├── AppConfig.java          layered config + identifier whitelisting
    │   │   ├── BigQueryClientFactory.java   AppConfig + BigQuery client beans
    │   │   ├── BigQueryStartupCheck.java    boot-time connectivity probe for /health
    │   │   ├── WebConfig.java          CORS + serves Frontend/dist with SPA fallback
    │   │   └── RequestLoggingFilter.java    per-request access log, Cache-Control
    │   ├── controller/
    │   │   ├── BanCheckController.java POST /check-bans
    │   │   └── HealthController.java   GET /health
    │   ├── service/
    │   │   ├── ReconciliationService.java   service interface
    │   │   └── impl/ReconciliationServiceImpl.java  the Verdict rule; drops healthy rows
    │   ├── repository/
    │   │   └── BigQueryRepository.java parameterised query, job execution, error mapping
    │   ├── model/  QueryOutcome, ReconRecord
    │   ├── dto/    CheckBansRequest, CheckBansResponse, ErrorResponse
    │   ├── util/   JsonUtil, BanUtil, RowMapper, VerdictEvaluator
    │   └── exception/  ApiException, ValidationException, ConfigurationException,
    │                   DataAccessException, GlobalExceptionHandler
    └── resources/
        ├── application.properties      bundled defaults
        ├── application-dev.properties  dev profile (verbose logging)
        ├── application-prod.properties prod profile
        └── logback-spring.xml
```

---

## 8. Troubleshooting

| Symptom | Fix |
|---|---|
| `Missing required setting 'bigquery.projectId'` | Fill in `Backend/application.properties`. |
| `Not found: Dataset …` | `bigquery.location` doesn't match the dataset's region. |
| `accessDenied` | Grant `roles/bigquery.dataViewer` on the dataset and `roles/bigquery.jobUser` on the project. |
| `Could not parse the service-account key` | The file must be a **service account** JSON key from the Cloud console, not an OAuth client id. |
| `Column 'X' … is not in …` | The error lists the table's real columns; copy the right name into `bigquery.banColumn` / `bigquery.verdictColumn`. |
| Table renders but everything is "not found" | Your BANs are stored in a different format than pasted. Check a raw value in BigQuery, and consider `bigquery.banMatchMode=NORMALIZED`. |
| Rows you expect to be hidden are shown | Your verdict values aren't literally `100%`. Check `/health` → `verdictRule`, then set `bigquery.healthyVerdict` / `bigquery.verdictFormat`. |
| `Port 8787 … is already in use` | Set `server.port`, and update the proxy target in `Frontend/vite.config.ts` to match. |
| UI shows "Cannot reach the Java backend" | The backend isn't running, or it's on a different port than the Vite proxy expects. |
