# Data Recon — Java Backend

Java 21 + Maven backend that reconciles BANs against Google BigQuery and returns **only the
discrepancies** to the UI. No Spring Boot: HTTP is served by the JDK's built-in
`com.sun.net.httpserver.HttpServer`.

```
Frontend (React / Vite)
        │  POST /api/check-bans  {"bans":[...]}
        ▼
Java backend  ──►  Google BigQuery Java SDK  ──►  BigQuery
        │
        └─ rows where Verdict = 100%  →  counted, then discarded (never serialised)
           rows where Verdict ≠ 100%  →  returned as `data`
```

---

## 1. What you must supply

Five values, all in [`application.properties`](application.properties) in this folder.

| Setting | Example | Notes |
|---|---|---|
| `bigquery.projectId` | `chatbot-496406` | GCP project id |
| `bigquery.dataset` | `recon` | Dataset holding the table |
| `bigquery.table` | `Prod_id_feat_mismatch` | Table or view |
| `bigquery.location` | `US` | The dataset's **region**. A wrong value gives `Not found: Dataset` even when the table exists |
| `bigquery.credentialsPath` | `C:/Users/you/.gcp/recon-sa.json` | Absolute path to the service-account JSON key |

These are already filled in for `chatbot-496406.recon.Prod_id_feat_mismatch`; only the credentials
path needs to point at a key file that exists.

The two column names are confirmed correct against that table:

| Setting | Value |
|---|---|
| `bigquery.banColumn` | `BAN` (STRING) |
| `bigquery.verdictColumn` | `Verdict` (STRING) |

**You do not need to know the rest of the schema.** The query is `SELECT *` and rows are mapped
dynamically, so whatever columns your table has are what the UI renders.

### Service account permissions

The key needs exactly two roles:

| Role | Scope | Why |
|---|---|---|
| `roles/bigquery.dataViewer` | the dataset | read the table |
| `roles/bigquery.jobUser` | the project | run query jobs |

Keep the key file **outside this repository**. `.gitignore` already blocks the common filenames,
but the safest place is somewhere like `C:\Users\<you>\.gcp\`.

### Don't know your column names?

Run this in the BigQuery console:

```sql
SELECT column_name, data_type
FROM `PROJECT.DATASET.INFORMATION_SCHEMA.COLUMNS`
WHERE table_name = 'YOUR_TABLE'
ORDER BY ordinal_position;
```

Or just start the server and send one request — if a configured column does not exist, the API
replies with the table's real column list:

```json
{"error":"Column 'BAN' (bigquery.banColumn) is not in proj.ds.tbl. Available columns: account_id, verdict_pct, ...","code":"CONFIGURATION_ERROR"}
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

1. **Feature reconciliation** (the original check) — rows from `bigquery.table` whose Verdict is
   not the healthy value, returned in `data`.
2. **Account status reconciliation** — rows from `bigquery.accountStatusTable` where OM, C360 and
   BRIM disagree on the account's status (after normalising each system's vocabulary, e.g. BRIM's
   `Z003-INACVOLNDISCNCT` counts as *inactive*), returned in `accountStatus.data`. Reload that
   table from a CSV with `tools/AccountStatusTableLoader`.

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
| `PREFIX` **← this table** | value *starts with* `bigquery.healthyVerdict` | `'100% Account, product, feature matches'` |
| `LITERAL` | exact string match only | strict string columns |
| `PERCENT` | numeric value == 100 | `FLOAT64`/`NUMERIC` percentages |
| `FRACTION` | numeric value == 1.0 | columns storing a ratio (`0.85`, `1.0`) |

### Why this project uses `PREFIX`

`chatbot-496406.recon.Prod_id_feat_mismatch` stores a sentence, not a bare percentage. Across its
2,000 rows the `Verdict` column has exactly two values:

| Value | Rows | Meaning |
|---|---|---|
| `100% Account, product, feature matches` | 1,662 | healthy — filtered out |
| `Additional Product in C360` | 338 | discrepancy — returned |

The literal rule from the original spec, `Verdict != '100%'`, would therefore match **every one of
the 2,000 rows** and filter nothing. `verdictFormat=PREFIX` with `healthyVerdict=100%` implements
the intended rule — "the verdict says 100%" — against the data as it actually is.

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
`BIGQUERY_PROJECT_ID`. That means the packaged jar never has to be rebuilt to point at a
different table:

```bash
java -Dbigquery.table=other_table -jar target/data-recon-backend.jar
```

| Key | Default | Purpose |
|---|---|---|
| `server.host` | `127.0.0.1` | Bind address; use `0.0.0.0` to accept remote connections |
| `server.port` | `8787` | Matches the Vite proxy in `Frontend/vite.config.ts` |
| `server.threads` | `16` | HTTP worker pool |
| `server.stopDelaySeconds` | `5` | Drain window on shutdown |
| `cors.allowedOrigins` | `*` | Comma-separated origins, or `*`. Unused when going through the Vite proxy |
| `static.dir` | `../Frontend/dist` | Built UI to serve at `/`; ignored if absent |
| `bigquery.projectId` | — | **required** |
| `bigquery.dataset` | — | **required** |
| `bigquery.table` | — | **required** |
| `bigquery.location` | `US` | Dataset region |
| `bigquery.credentialsPath` | `$GOOGLE_APPLICATION_CREDENTIALS` | Service-account JSON key |
| `bigquery.banColumn` | `BAN` | Account-number column |
| `bigquery.banColumnType` | `STRING` | Adds a `CAST` in `EXACT` mode when not a string |
| `bigquery.banMatchMode` | `NORMALIZED` | `NORMALIZED` or `EXACT` |
| `bigquery.verdictColumn` | `Verdict` | Verdict column |
| `bigquery.healthyVerdict` | `100%` | Value meaning "fully reconciled" |
| `bigquery.verdictFormat` | `AUTO` (set to `PREFIX` for this table) | `AUTO`, `PREFIX`, `LITERAL`, `PERCENT`, `FRACTION` |
| `bigquery.nullVerdictIsHealthy` | `false` | Whether NULL passes |
| `bigquery.verifyOnStartup` | `true` | Runs one `COUNT(*)` at boot to catch credential/region errors early |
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
