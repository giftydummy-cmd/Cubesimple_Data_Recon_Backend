# Data Recon — Java Backend

Java 21 + Spring Boot backend that reconciles BANs against Google BigQuery and returns **only the
discrepancies** to the UI.

Everything comes from **one table**. Each of its rows is tested against three rules, and a row can
raise more than one — a row whose product did not match usually has an empty BRIM feature code
too, so it is reported under both issues.

```
Frontend (React / Vite)
        │  POST /api/check-bans  {"bans":[...]}
        ▼
Java backend  ──►  Google BigQuery Java SDK  ──►  recon.updated_three_issues
        │
        ├─ 1. Product ID mismatch          Status is not "Match Found"
        ├─ 2. Feature code state mismatch  FC_Status_Clean  != Brim_FC_State
        ├─ 3. Feature code mismatch        OM_Feature_Code  != BRIM_Feature_Code
        │
        └─ rows raising none of the three  →  counted, then discarded (never serialised)
           rows raising one or more        →  returned under each issue they raised
```

---

## 1. What you must supply

Five values, all in [`application.properties`](application.properties) in this folder.

| Setting | Example | Notes |
|---|---|---|
| `bigquery.projectId` | `chatbot-496406` | GCP project id |
| `bigquery.dataset` | `recon` | Dataset holding the table |
| `bigquery.table` | `updated_three_issues` | Table or view — the **only** table this backend reads |
| `bigquery.location` | `US` | The dataset's **region**. A wrong value gives `Not found: Dataset` even when the table exists |
| `bigquery.credentialsPath` | `C:/Users/you/.gcp/recon-sa.json` | Absolute path to the service-account JSON key |

These are already filled in for `chatbot-496406.recon.updated_three_issues`; only the credentials
path needs to point at a key file that exists.

The column names the rules read are confirmed correct against that table (all STRING):

| Setting | Value |
|---|---|
| `bigquery.banColumn` | `BAN` |
| `bigquery.issue.statusColumn` | `Status` |
| `bigquery.issue.fcStatusColumn` | `FC_Status_Clean` |
| `bigquery.issue.brimFcStateColumn` | `Brim_FC_State` |
| `bigquery.issue.omFeatureCodeColumn` | `OM_Feature_Code` |
| `bigquery.issue.brimFeatureCodeColumn` | `BRIM_Feature_Code` |

To load or reload that table from a CSV export:

```bash
mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
    -Dexec.mainClass=com.brightspeed.datarecon.tools.CsvTableLoader \
    -Dexec.args="updated_three_issues bquxjob_4fba1c78_1a000c02795.csv"
```

The loader declares every column as STRING and rewrites spaced header names to underscores.
Both are deliberate: autodetect would type `BRIM Contract ID` as INTEGER and strip its leading
zeros. It uses `WRITE_TRUNCATE`, so re-running replaces the table rather than appending.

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
{"error":"Columns Status, FC_Status_Clean are not in proj.ds.tbl. Check the bigquery.banColumn / bigquery.issue.* settings. Available columns: BAN, ...","code":"CONFIGURATION_ERROR"}
```

This check exists because the failure it catches is silent: a column the table does not have reads
as null on *both* sides of a comparison, so a mis-pointed rule would report every row as clean.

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

`POST /check-bans` runs all three rules over every row the submitted BANs have in `bigquery.table`,
and returns one section per issue that actually fired.

### `POST /check-bans`  (alias: `POST /api/check-bans`)

The `/api` alias exists so the Vite dev-server proxy works unchanged.

**Request**

```json
{ "bans": ["302483233", "7000011901", "313497356", "999999999"] }
```

**Response — discrepancies found**

```json
{
  "totalScanned": 4,
  "totalIssues": 4,
  "affectedBans": 2,
  "cleanRows": 2,
  "rowsReturned": 4,
  "missingBans": ["999999999"],
  "banColumn": "BAN",
  "columns": ["BAN", "Effective_Account_Type", "OM_Product_ID", "…all 28…"],
  "issues": [
    {
      "code": "PRODUCT_ID_MISMATCH",
      "title": "Product ID mismatch",
      "summary": "The product could not be matched between OM and BRIM.",
      "rule": "Status is not \"Match Found\"",
      "severity": "High",
      "columns": ["BAN", "Service_Indentifier", "OM_Product_ID", "BRIM_Product_ID", "Match_Source", "Status"],
      "rowCount": 1,
      "banCount": 1,
      "data": [
        { "BAN": "302483233", "Status": "No Match Found", "…": "…",
          "_issues": ["PRODUCT_ID_MISMATCH", "FEATURE_CODE_STATE_MISMATCH", "FEATURE_CODE_MISMATCH"] }
      ]
    }
  ],
  "sql": "SELECT *\nFROM `proj.ds.tbl`\nWHERE UPPER(TRIM(CAST(`BAN` AS STRING))) IN UNNEST(@bans)",
  "jobId": "data-recon-6f1c…",
  "elapsedMs": 812,
  "truncated": false,
  "message": "2 accounts have 3 kinds of issue: 1 x Product ID mismatch, 2 x Feature code state mismatch, 1 x Feature code mismatch. 2 clean rows were filtered out. 1 BAN was not found in the reconciliation table: 999999999."
}
```

Points worth knowing about this shape:

- Entries in `data` are the **source rows** — keys are your real BigQuery column names, which is
  what lets the UI render the table without a code change. `banColumn` says which key holds the
  account number.
- `_issues` is the one added key: every issue code *that same row* raised. A row appears once per
  issue it raised, so `_issues` is how the UI can show, under "Product ID mismatch", that the row
  in front of you also has the other two problems.
- Each group's `columns` is the compact subset worth showing by default; the top-level `columns`
  is the full schema, behind the UI's "Show all columns" toggle.
- `totalIssues` counts issue *rows* (a row raising three issues contributes three);
  `affectedBans` counts distinct accounts. They are not meant to agree.
- Issue types nobody has are **omitted** from `issues` rather than sent as empty sections.

**Response — everything reconciled**

```json
{
  "totalScanned": 3,
  "totalIssues": 0,
  "affectedBans": 0,
  "cleanRows": 3,
  "issues": [],
  "message": "No discrepancies found. 3 rows are fully reconciled across all three checks."
}
```

Clean rows are dropped inside the service layer, so a fully reconciled row is never serialised and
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
  "issueRules": "PRODUCT_ID_MISMATCH: Status is not \"Match Found\" | FEATURE_CODE_STATE_MISMATCH: FC_Status_Clean != Brim_FC_State (case-insensitive) | FEATURE_CODE_MISMATCH: OM_Feature_Code != BRIM_Feature_Code (case-insensitive)"
}
```

`issueRules` spells the three rules out against this table's real column names. It is the quickest
way to tell "the rules are pointed at the wrong columns" apart from "the data really is clean".

---

## 4. The three issue rules

All three run on every row of `bigquery.table`. They are evaluated in Java
(`util/IssueEvaluator.java`), not pushed into the `WHERE` clause, so the rules are defined exactly
once and the same result set still yields honest `cleanRows` and `missingBans` counts — a
filtering query would destroy both.

| # | Code | Fires when | Severity |
|---|---|---|---|
| 1 | `PRODUCT_ID_MISMATCH` | `Status` is anything other than `Match Found` | High |
| 2 | `FEATURE_CODE_STATE_MISMATCH` | `FC_Status_Clean` differs from `Brim_FC_State` | Medium |
| 3 | `FEATURE_CODE_MISMATCH` | `OM_Feature_Code` differs from `BRIM_Feature_Code` | High |

### Comparisons are trimmed and case-insensitive

This is load-bearing, not a nicety. OM writes `Active` into `FC_Status_Clean` while BRIM writes
`ACTIVE` into `Brim_FC_State` for the very same state, so a literal comparison reports **every one
of the 25,750 rows** as a state mismatch. Case-insensitively it reports the real 6,020.

### Blank on one side is a mismatch; blank on both is not

BRIM not carrying the feature OM provisioned is exactly the discrepancy this console exists to
surface, so `L40AFVGF` vs `""` is an issue. Two empty values are not: there is nothing for the two
systems to disagree about.

### One row can raise several issues

The three rules are independent, and in the current table they overlap heavily — when a product
cannot be matched, the feature columns on that row are empty too. Over all 25,750 rows:

| Row raises | Rows |
|---|---|
| nothing (clean) | 19,730 |
| all three issues | 5,518 |
| feature code state only | 502 |

Such a row is returned under **each** issue it raised, and carries `_issues` so the UI can say so.
5,773 of the table's 22,280 distinct BANs have at least one issue.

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
| `bigquery.issue.statusColumn` | `Status` | Issue 1: column compared against the match value |
| `bigquery.issue.statusMatchValue` | `Match Found` | The one value of that column meaning "matched" |
| `bigquery.issue.fcStatusColumn` | `FC_Status_Clean` | Issue 2: OM's feature state |
| `bigquery.issue.brimFcStateColumn` | `Brim_FC_State` | Issue 2: BRIM's feature state |
| `bigquery.issue.omFeatureCodeColumn` | `OM_Feature_Code` | Issue 3: OM's feature code |
| `bigquery.issue.brimFeatureCodeColumn` | `BRIM_Feature_Code` | Issue 3: BRIM's feature code |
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
    │   │   └── impl/ReconciliationServiceImpl.java  groups rows by issue; drops clean rows
    │   ├── repository/
    │   │   └── BigQueryRepository.java parameterised query, job execution, error mapping
    │   ├── tools/  CsvTableLoader — loads a CSV into a table (not a bean; run on demand)
    │   ├── model/  QueryOutcome, IssueType
    │   ├── dto/    CheckBansRequest, CheckBansResponse, IssueGroup, ErrorResponse
    │   ├── util/   JsonUtil, BanUtil, RowMapper, IssueEvaluator ← the three rules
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
| `Columns X, Y … are not in …` | The error lists the table's real columns; copy the right names into `bigquery.banColumn` / `bigquery.issue.*`. |
| Table renders but everything is "not found" | Your BANs are stored in a different format than pasted. Check a raw value in BigQuery, and consider `bigquery.banMatchMode=NORMALIZED`. |
| **Every** row is reported as a state mismatch | Almost certainly a case difference (`Active` vs `ACTIVE`) that a custom build stopped folding. Comparisons must stay case-insensitive; check `IssueEvaluator.canon`. |
| No issues at all, on BANs you know are broken | The rules are pointed at columns the table doesn't have, so both sides read null and compare equal. Check `/health` → `issueRules`. |
| `Port 8787 … is already in use` | Set `server.port`, and update the proxy target in `Frontend/vite.config.ts` to match. |
| UI shows "Cannot reach the Java backend" | The backend isn't running, or it's on a different port than the Vite proxy expects. |
