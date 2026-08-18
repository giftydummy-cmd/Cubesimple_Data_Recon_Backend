# Data Recon Backend

A Python 3 BigQuery reconciliation API. It takes a list of BANs, checks them against a
reconciliation table, and returns **only the rows with a discrepancy**, grouped by issue — rows
where every rule passes are counted and then discarded server-side, so they can never reach the
browser.

Every request runs **three rules over the main table**, plus one independent second check:

| # | Issue | Severity | Raised when |
|---|-------|----------|-------------|
| 1 | Product ID mismatch | High | `Status` is not `Match Found` |
| 2 | Feature code state mismatch | Medium | `FC_Status_Clean` != `Brim_FC_State` |
| 3 | Feature code mismatch | High | `OM_Feature_Code` != `BRIM_Feature_Code` |
| — | Account status mismatch | High | OM, C360 and BRIM disagree on the account's status |

A single row can raise none, one, two or all three of the first group, and is reported under each
issue it raises — the operator works one issue at a time, so an account with two problems has to
appear under both. Comparisons are case-insensitive and whitespace-trimmed, because OM writes
`Active` where BRIM writes `ACTIVE`.

Built with FastAPI, uvicorn and the official `google-cloud-bigquery` client.

---

## Quick start

```powershell
cd Data_Recon_Backend

python -m venv .venv
.venv\Scripts\pip install -r requirements.txt

# Put your service-account key where application.properties expects it
#   credentials\telecom-ai-agent-key.json
# ...then edit application.properties if your project/dataset/table differ.

.venv\Scripts\python run.py
```

On Linux/macOS use `.venv/bin/pip` and `.venv/bin/python`.

The server prints its wiring at boot, runs one `COUNT(*)` to prove the credentials and region are
right, and then listens on <http://127.0.0.1:8787>:

```
============================================================
 Data Recon backend is ready
   POST  http://127.0.0.1:8787/api/check-bans
   GET   http://127.0.0.1:8787/health
   DOCS  http://127.0.0.1:8787/docs
============================================================
```

Interactive API docs (Swagger UI) are at **/docs**; `/swagger-ui.html` redirects there. The raw
OpenAPI schema is at `/openapi.json`.

### Running with the frontend

The Vite dev server proxies `/api` to port 8787, so just start both:

```powershell
# terminal 1
cd Data_Recon_Backend ; .venv\Scripts\python run.py

# terminal 2
cd Data_Recon_Frontend ; npm run dev
```

If `../Data_Recon_Frontend/dist` exists (i.e. you ran `npm run build`), the backend also serves the
built UI itself at `/`, with a single-page-app fallback to `index.html`. Otherwise it logs
"API-only mode" and serves the API alone.

---

## Configuration

Settings live in **`application.properties`** in this folder. Resolution order, first hit wins:

| # | Source | Example |
|---|--------|---------|
| 1 | Command-line override | `python run.py --bigquery.table=other_table` |
| 2 | Environment variable | `$env:BIGQUERY_TABLE = "other_table"` |
| 3 | `./application.properties` | the file you edit |
| 4 | `app/resources/application.properties` | bundled defaults, don't edit |

Environment variable names are the key upper-cased with dots and camel-case humps becoming
underscores: `bigquery.banColumn` → `BIGQUERY_BAN_COLUMN`.

`-Dkey=value` is accepted as a synonym for `--key=value`, so command lines written for the previous
Maven build keep working.

### The settings that matter

| Key | Meaning |
|-----|---------|
| `bigquery.projectId` / `.dataset` / `.table` | which table to query — **required** |
| `bigquery.location` | the dataset's region (`US`, `EU`, `us-central1`, …). A wrong value gives "Not found: Dataset" even when the table exists |
| `bigquery.credentialsPath` | path to the service-account JSON key; falls back to `GOOGLE_APPLICATION_CREDENTIALS` |
| `bigquery.banColumn` | the real account-number column, case-sensitive |
| `bigquery.issue.statusColumn` / `.statusMatchValue` | rule 1: the column, and the value meaning "matched" |
| `bigquery.issue.fcStatusColumn` / `.brimFcStateColumn` | rule 2: the two feature-state columns compared |
| `bigquery.issue.omFeatureCodeColumn` / `.brimFeatureCodeColumn` | rule 3: the two feature-code columns compared |
| `bigquery.banMatchMode` | `NORMALIZED` (case/whitespace-insensitive) or `EXACT` (preserves partition pruning) |
| `bigquery.accountStatusTable` | the OM/C360/BRIM status table; blank disables that check |
| `query.maxBans` / `.maxRows` / `.timeoutSeconds` | request and result limits |
| `server.host` / `.port` | bind address, default `127.0.0.1:8787` |
| `cors.allowedOrigins` | comma-separated origins, or `*` |
| `static.dir` | the frontend build to serve at `/` |

#### Repointing at a different table

The rules are evaluated in Python rather than pushed into the `WHERE` clause. That keeps each rule
defined exactly once, and it keeps the "clean rows" and "BAN not in the table" counts honest — a
filtering query would destroy both.

The consequence is that a missing column would read as null on *both* sides of a comparison and
quietly report every row as clean. So all six rule columns are checked against the real schema on
every request, and a mismatch fails loudly with the actual column list:

```json
{
  "error": "Columns FC_Status_Clean, Brim_FC_State are not in chatbot-496406.recon.some_table.
            Check the bigquery.banColumn / bigquery.issue.* settings.
            Available columns: BAN, Status, ...",
  "code": "CONFIGURATION_ERROR"
}
```

A value that cannot be interpreted is treated as a **discrepancy**, never as clean. Showing an
extra row is a nuisance; silently hiding a broken account is a defect.

The service account needs `roles/bigquery.dataViewer` on the dataset and `roles/bigquery.jobUser`
on the project.

---

## API

### `POST /api/check-bans`

```json
{ "bans": ["BAN001", "BAN002", "BAN003"] }
```

Blanks and duplicates are removed server-side. Response:

```json
{
  "totalScanned": 13,
  "totalIssues": 42,
  "affectedBans": 13,
  "cleanRows": 0,
  "rowsReturned": 14,
  "missingBans": [],
  "banColumn": "BAN",
  "columns": ["BAN", "Effective_Account_Type", "..."],
  "issues": [
    {
      "code": "PRODUCT_ID_MISMATCH",
      "title": "Product ID mismatch",
      "summary": "The product could not be matched between OM and BRIM.",
      "rule": "Status is not \"Match Found\"",
      "severity": "High",
      "columns": ["BAN", "Service_Indentifier", "OM_Product_ID", "BRIM_Product_ID", "..."],
      "rowCount": 14,
      "banCount": 13,
      "data": [
        { "BAN": "477115905", "...": "...",
          "_issues": ["PRODUCT_ID_MISMATCH", "FEATURE_CODE_STATE_MISMATCH", "FEATURE_CODE_MISMATCH"] }
      ]
    }
  ],
  "sql": "SELECT *\nFROM `project.dataset.table`\nWHERE ... IN UNNEST(@bans)",
  "jobId": "data-recon-3e38d59d-...",
  "elapsedMs": 2929,
  "truncated": false,
  "message": "13 accounts have 3 kinds of issue: 14 x Product ID mismatch, ...",
  "accountStatus": {
    "mismatches": 0,
    "banColumn": "Billing_Account_Number",
    "columns": ["Billing_Account_Number", "..."],
    "data": [],
    "message": "No account status mismatches found."
  }
}
```

Each `data` entry is the source row **verbatim** — keys are the real BigQuery column names — so the
UI renders an unfamiliar table without a backend change. The one added key is `_issues`, every
issue code that row raised, which is how a row shown under one card can say it also failed the
others; it is deliberately absent from `columns` so it never renders as a column.

`columns` at the top level is the full schema for the "show all columns" view; `columns` inside a
group is the compact subset that issue's rule actually compared. `accountStatus` is `null` when
`bigquery.accountStatusTable` is blank; a failure in that second check is reported inside the
section and never takes down the primary result.

### `GET /health`

Reports process status, BigQuery connectivity from the startup probe, and the active wiring — the
fastest way to diagnose "why is it returning nothing?".

### Errors

Every failure returns the same shape, and the frontend shows `error` directly:

```json
{ "error": "…", "code": "INVALID_REQUEST", "detail": "…" }
```

| Status | Code | Cause |
|--------|------|-------|
| 400 | `INVALID_REQUEST` | empty body, malformed JSON, no BANs, too many BANs |
| 404 | `NOT_FOUND` | unknown path with no frontend build to fall back to |
| 405 | `METHOD_NOT_ALLOWED` | wrong HTTP method |
| 500 | `CONFIGURATION_ERROR` | wrong column names, bad credentials (the real column list is included) |
| 502 | `BIGQUERY_ERROR` | BigQuery rejected, failed, or timed out on the query |
| 500 | `INTERNAL_ERROR` | anything unforeseen |

---

## Project layout

```
app/
  main.py                     FastAPI app: lifespan, CORS, access log, SPA static files
  logging_config.py           console + day-rolling file in logs/, 14 days
  config/
    app_config.py             every setting, its precedence and its validation
    bigquery_client.py        service-account credentials -> BigQuery client
    container.py              the wired object graph, built once at startup
    startup_check.py          the boot-time connectivity probe
  controller/                 the HTTP endpoints
  dto/schemas.py              request/response bodies (camelCase on the wire)
  exception/                  error types and the handlers that render them as JSON
  model/domain.py             internal domain objects
  repository/                 all BigQuery access — SQL, jobs, schemas
  service/reconciliation.py   the reconciliation rule
  util/                       BAN/issue/status normalisation, row mapping, body parsing
  tools/                      one-off operational tools
  resources/                  bundled default configuration
tests/                        pytest suite
run.py                        launcher
```

### Security notes

* The BAN list is always passed as a named `ARRAY` parameter and expanded with `UNNEST`, never
  string-concatenated, so a BAN containing a quote cannot alter the statement.
* Table and column names *are* interpolated into SQL, so they are whitelisted against
  `[A-Za-z_][A-Za-z0-9_]*` at startup and the process refuses to start otherwise.
* Keys are read from disk at boot and never logged; only the service-account e-mail is.

---

## Development

```powershell
.venv\Scripts\pip install -r requirements-dev.txt
.venv\Scripts\python -m pytest          # unit + HTTP tests, no network
.venv\Scripts\python run.py --reload    # auto-restart on source changes
```

The test suite runs the real service over a fake repository, so the reconciliation rule, the JSON
contract and every error body are covered without touching BigQuery.

### Loading the account-status table

```powershell
.venv\Scripts\python -m app.tools.account_status_loader account_status bquxjob_680ea106_19fecb0b10c.csv
```

The schema is declared explicitly (all `STRING`) rather than autodetected: autodetect keeps the
CSV's spaced header names and turns id columns into `INTEGER`, which strips their leading zeros.
The table is replaced wholesale (`WRITE_TRUNCATE`), so re-running is safe.
