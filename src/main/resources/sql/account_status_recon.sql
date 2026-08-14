-- =============================================================================
-- Account status reconciliation: OM vs C360 vs BRIM.
--
-- This is the query that used to be materialised into `<project>.recon.account_status`
-- and read back as a table. The first seven output columns are that table's schema,
-- in the same order, so the four configured column names still resolve:
--   bigquery.accountStatus.banColumn   = Billing_Account_Number
--   bigquery.accountStatus.omColumn    = OM_Account_Status
--   bigquery.accountStatus.c360Column  = C360_Account_Status
--   bigquery.accountStatus.brimColumn  = BRIM_Account_Status
-- The columns after those seven are additional context this query provides (invoices,
-- contracts, network type). They are additive: the console's compact view shows the
-- BAN, Account_Type and the *_Status columns, so they only appear under "Show all columns".
--
-- Parameters
--   @bans  ARRAY<STRING>  the requested account numbers, already trimmed, de-duplicated
--                         and upper-cased by the caller when bigquery.banMatchMode=NORMALIZED.
--
-- {{BAN_KEY:<expr>}} is expanded by SqlTemplate into the BAN comparison expression that
-- matches the configured bigquery.banMatchMode. The filter is pushed into the three CTEs
-- that would otherwise scan a whole source table; boss_om, brim and AggregatedInvoices
-- already restrict themselves to the BANs in filtered_accounts.
-- =============================================================================

WITH filtered_accounts AS (
  WITH base_data_q2 AS (
    SELECT a.sn_tmt_core_external_id AS `Billing Account Number`, LOC.sn_ind_tsm_core_external_id AS `OM AMS ID`, LOC.u_network_type AS `Network_Type`, a.U_ACCOUNT_STATUS AS `OM Account Status`, a.U_ACCOUNT_CLASSIFICATION AS `Account Type`
    FROM `da-prod-dwh-dw01.DP_BASE_SNOW_V.CUSTOMER_ACCOUNT_V` AS a
    LEFT JOIN `da-prod-dwh-dw01.DP_BASE_SNOW_CM_V.CMN_LOCATION_V` AS LOC
      ON a.U_SERVICE_ADDRESS1_VALUE = LOC.SYS_ID
    WHERE a.IS_DELETED = FALSE
      AND TRIM(a.SN_TMT_CORE_EXTERNAL_ID) != ''
      AND a.u_billing_system != 'Zuora'
      -- only the requested accounts; everything downstream keys off filtered_accounts
      AND {{BAN_KEY:a.SN_TMT_CORE_EXTERNAL_ID}} IN UNNEST(@bans)
  ),
  c360_fallback_lookup_q2 AS (
    SELECT billingaccountNumber, CURRENTSTATUS, addressID
    FROM (
      SELECT billingaccountNumber, CURRENTSTATUS, addressID, ROW_NUMBER() OVER (PARTITION BY billingaccountNumber ORDER BY addressID) AS rn
      FROM `da-prod-dwh-dw01.DP_BASE_C360_V.CUSTOMER360_V`
      WHERE billingaccountNumber IS NOT NULL
        -- safe to push down: the window partitions BY billingaccountNumber
        AND {{BAN_KEY:billingaccountNumber}} IN UNNEST(@bans)
    )
    WHERE rn = 1
  ),
  brim_lookup_q2 AS (
    SELECT sub.BAN, CASE WHEN COUNTIF(sub.crm_status = 'INACTIVE' AND (sub.FEATURE_CODE NOT IN ('LTPYM', 'NA', 'ADMFEECGF', 'LTPYI') OR sub.FEATURE_CODE IS NULL)) = COUNTIF(sub.FEATURE_CODE NOT IN ('LTPYM', 'NA', 'ADMFEECGF', 'LTPYI') OR sub.FEATURE_CODE IS NULL) THEN 'INACTIVE' ELSE 'ACTIVE' END AS brim_status_description
    FROM `da-prod-rpt-finance.AV_BRSPD_DS_RAR.BRIM_PROD_SUBSCRIPTIONS` sub
    LEFT JOIN `da-prod-rpt-finance.BRSPD_DS_RAR.DFKK_VT_I` vt
      ON sub.VTKEY = vt.Vtkey
      AND sub.FEATURE_CODE = vt.zzfeatcd_pco
    WHERE vt.recurr_service_type IN ('ZREC', 'ZUSG')
      -- safe to push down: the GROUP BY is on sub.BAN, and the join below matches a BRIM
      -- row either on the BAN as-is or on its zero-padded form, so both are kept
      AND (
        {{BAN_KEY:sub.BAN}} IN UNNEST(@bans)
        OR LPAD({{BAN_KEY:sub.BAN}}, 10, '0') IN (SELECT LPAD(b, 10, '0') FROM UNNEST(@bans) AS b)
      )
    GROUP BY sub.BAN
  )
  SELECT bd.`Billing Account Number`, bd.`OM AMS ID`, COALESCE(bd.`OM Account Status`, 'NOT IN OM') AS `OM Account Status`, COALESCE(c360_exact.CURRENTSTATUS, c360_fallback.CURRENTSTATUS, 'NOT IN C360') AS `C360 Account Status`, COALESCE(c360_exact.addressID, c360_fallback.addressID, 'NOT IN C360') AS `C360 AMS ID`, COALESCE(bl.brim_status_description, 'NOT IN BRIM') AS `BRIM Account Status`
  FROM base_data_q2 AS bd
  LEFT JOIN `da-prod-dwh-dw01.DP_BASE_C360_V.CUSTOMER360_V` AS c360_exact
    ON bd.`Billing Account Number` = c360_exact.billingaccountNumber
    AND bd.`OM AMS ID` = c360_exact.addressID
  LEFT JOIN c360_fallback_lookup_q2 AS c360_fallback
    ON bd.`Billing Account Number` = c360_fallback.billingaccountNumber
  LEFT JOIN brim_lookup_q2 AS bl
    ON bd.`Billing Account Number` = bl.BAN
    OR LPAD(bd.`Billing Account Number`, 10, '0') = LPAD(bl.BAN, 10, '0')
),
boss_om AS (
  SELECT LTRIM(TRIM(a.SN_TMT_CORE_EXTERNAL_ID), '0') AS Clean_BAN, a.SN_TMT_CORE_EXTERNAL_ID AS Billing_Account_Number, MAX(a.U_ACCOUNT_CLASSIFICATION) AS `Account Type`, DATE(MAX(a.sys_updated_on)) AS `Account Last Updated Date`, MAX(loc.u_network_type) AS `Network Type`, MAX(a.u_billing_system) AS `Billing Type`
  FROM `da-prod-dwh-dw01.DP_BASE_SNOW_V.CUSTOMER_ACCOUNT_V` AS a
  LEFT JOIN `da-prod-dwh-dw01.DP_BASE_SNOW_V.CMN_LOCATION_V` AS loc
    ON a.U_SERVICE_ADDRESS1_VALUE = loc.SYS_ID
  WHERE a.IS_DELETED = FALSE
    AND a.SN_TMT_CORE_EXTERNAL_ID IN (SELECT DISTINCT `Billing Account Number` FROM filtered_accounts)
    AND a.u_billing_system = 'BRIM'
  GROUP BY 1, 2
),
brim AS (
  SELECT LTRIM(TRIM(SUB.BAN), '0') AS Clean_BAN, SUB.BAN AS Billing_Account_Number, STRING_AGG(DISTINCT CASE WHEN sub.crm_status = 'ACTIVE' AND vt.recurr_service_type IN ('ZREC', 'ZUSG') THEN CONCAT(SUB.FEATURE_CODE, ' - ', SUB.FEATURE_DESC) ELSE NULL END, ', ') AS `All active contracts`, CASE WHEN LOGICAL_OR(sub.crm_status = 'ACTIVE' AND vt.recurr_service_type IN ('ZREC', 'ZUSG')) THEN 'found active contracts' WHEN COUNT(*) > 0 THEN 'all inactive' ELSE 'no contract found' END AS contract_disposition
  FROM `da-prod-rpt-finance.AV_BRSPD_DS_RAR.BRIM_PROD_SUBSCRIPTIONS` AS SUB
  LEFT JOIN `da-prod-rpt-finance.BRSPD_DS_RAR.DFKK_VT_I` AS vt
    ON SUB.VTKEY = vt.Vtkey
    AND SUB.FEATURE_CODE = vt.zzfeatcd_pco
  WHERE SUB.BAN IN (SELECT DISTINCT `Billing Account Number` FROM filtered_accounts)
    AND SUB.FEATURE_CODE NOT IN ('LTPYM', 'NA', 'ADMFEECGF', 'LTPYI')
  GROUP BY 1, 2
),
AggregatedInvoices AS (
  SELECT BAN, STRING_AGG(CONCAT(Invdocno, ' (', FORMAT_DATE('%b %Y', tx_date), '): $', CAST(invoice_amount AS STRING)), ' | ' ORDER BY tx_date DESC) AS last_5_invoices, MAX(tx_date) AS last_invoice_date, ARRAY_AGG(invoice_amount ORDER BY tx_date DESC LIMIT 1)[OFFSET(0)] AS last_invoice_amount
  FROM (
    SELECT LTRIM(gpart_a, '0') AS BAN, Invdocno, SUM(DISTINCT betrw) AS invoice_amount, CASE WHEN txdat = '00000000' OR txdat IS NULL THEN NULL ELSE SAFE.PARSE_DATE('%Y%m%d', txdat) END AS tx_date, ROW_NUMBER() OVER (PARTITION BY gpart_a ORDER BY txdat DESC) AS rn
    FROM `da-prod-rpt-finance.BRSPD_DS_RAR.DFKKINVDOC_I`
    WHERE LTRIM(gpart_a, '0') IN (SELECT DISTINCT LTRIM(`Billing Account Number`, '0') FROM filtered_accounts)
    GROUP BY gpart_a, Invdocno, txdat
  )
  WHERE rn <= 5
  GROUP BY BAN
)
SELECT
  fa.`Billing Account Number`                                   AS Billing_Account_Number,
  om.`Account Type`                                             AS Account_Type,
  fa.`OM AMS ID`                                                AS OM_AMS_ID,
  fa.`C360 AMS ID`                                              AS C360_Address_ID,
  fa.`OM Account Status`                                        AS OM_Account_Status,
  fa.`C360 Account Status`                                      AS C360_Account_Status,
  fa.`BRIM Account Status`                                      AS BRIM_Account_Status,
  inv.last_invoice_date                                         AS Last_Invoice_Date,
  inv.last_invoice_amount                                       AS Last_Invoice_Amount,
  brim.`All active contracts`                                   AS All_Active_Contracts,
  COALESCE(brim.contract_disposition, 'no contract found')      AS Contract_Disposition,
  inv.last_5_invoices                                           AS Last_5_Invoices,
  om.`Network Type`                                             AS Network_Type,
  om.`Account Last Updated Date`                                AS Account_Last_Update
FROM filtered_accounts AS fa
LEFT JOIN boss_om AS om
  ON fa.`Billing Account Number` = om.Billing_Account_Number
LEFT JOIN brim
  ON fa.`Billing Account Number` = brim.Billing_Account_Number
LEFT JOIN AggregatedInvoices AS inv
  ON LTRIM(fa.`Billing Account Number`, '0') = inv.BAN
WHERE NOT (
  UPPER(TRIM(fa.`OM Account Status`)) = 'INACTIVE'
  AND UPPER(TRIM(fa.`C360 Account Status`)) = 'INACTIVE'
  AND UPPER(TRIM(fa.`BRIM Account Status`)) = 'INACTIVE'
)
AND NOT (
  UPPER(TRIM(fa.`OM Account Status`)) = 'ACTIVE'
  AND UPPER(TRIM(fa.`C360 Account Status`)) = 'ACTIVE'
  AND UPPER(TRIM(fa.`BRIM Account Status`)) = 'ACTIVE'
)
