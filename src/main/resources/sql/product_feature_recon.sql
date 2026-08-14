-- =============================================================================
-- Product / feature reconciliation: OM (ServiceNow C360) vs BRIM.
--
-- This is the query that used to be materialised into `<project>.recon.Prod_id_feat_mismatch`
-- and read back as a table. The SELECT list below is that table's schema, column for
-- column and in the same order, so everything above the repository sees exactly what
-- it saw before -- including `BAN` (bigquery.banColumn) and `Verdict` (bigquery.verdictColumn).
--
-- Parameters
--   @bans  ARRAY<STRING>  the requested account numbers, already trimmed, de-duplicated
--                         and upper-cased by the caller when bigquery.banMatchMode=NORMALIZED.
--
-- {{BAN_KEY:<expr>}} is expanded by SqlTemplate into the BAN comparison expression that
-- matches the configured bigquery.banMatchMode. The BAN filter is applied inside both
-- branches of the FULL OUTER JOIN as well as on the joined result: the join is an
-- equi-join on BAN, so filtering each side first returns the same rows while stopping
-- BigQuery from scanning the whole warehouse to answer for a handful of accounts.
-- =============================================================================

SELECT
    COALESCE(om.BAN, brim.BAN)                            AS BAN,
    COALESCE(om.OM_Account_Type, brim.BRIM_Account_Type)  AS Effective_Account_Type,
    om.Product_ID                                         AS OM_Product_ID,
    om.Associated_Product_ID                              AS Associated_Product_ID,
    om.OM_Effective_Product_ID                            AS OM_Effective_Product_ID,
    brim.Product_ID                                       AS BRIM_Product_ID,
    om.Feature_Code                                       AS OM_Feature_Code,
    brim.Feature_Code                                     AS BRIM_Feature_Code,
    CASE
        WHEN om.Feature_Code IS NOT NULL AND brim.Feature_Code IS NOT NULL THEN 'In Both (OM & BRIM)'
        WHEN om.Feature_Code IS NOT NULL THEN 'OM Only'
        ELSE 'BRIM Only'
    END                                                   AS Data_Source_Match,
    CASE
        -- i) C360-only account: BAN is present only on C360 (OM)
        WHEN om.BAN IS NOT NULL AND brim.BAN IS NULL THEN 'Additional Product in C360'

        -- ii) BRIM-only account: BAN is present only on BRIM
        WHEN om.BAN IS NULL AND brim.BAN IS NOT NULL THEN 'Additional Product in BRIM'

        -- iii) 100% Account, product, feature matches
        WHEN om.BAN = brim.BAN
             AND om.OM_Effective_Product_ID = brim.Product_ID
             AND om.Feature_Code = brim.Feature_Code
             THEN '100% Account, product, feature matches'

        WHEN om.ban = brim.ban
             AND om.om_effective_product_id != brim.product_id
             THEN 'Product ID Mismatch'

        -- iv) Product ID matches but Feature Code is incorrect/mismatched
        WHEN om.OM_Effective_Product_ID = brim.Product_ID
             AND (om.Feature_Code != brim.Feature_Code OR om.Feature_Code IS NULL OR brim.Feature_Code IS NULL) THEN 'Product ID is match but Feature Code is Incorrect'

        -- v) Feature Code matches but Product ID is incorrect/mismatched
        WHEN om.Feature_Code = brim.Feature_Code
             AND (om.OM_Effective_Product_ID != brim.Product_ID OR om.OM_Effective_Product_ID IS NULL OR brim.Product_ID IS NULL) THEN 'Feature Code is match but Product ID is incorrect'

        ELSE 'Other Mismatch / Partial Match'
    END                                                   AS Verdict,

    om.AMS_ID                                             AS AMS_ID,
    om.OM_Account_Type                                    AS OM_Account_Type,
    om.Network_Type                                       AS Network_Type,
    om.OM_Account_Status                                  AS OM_Account_Status,
    om.Feature_Name                                       AS OM_Feature_Name,
    om.FC_STATE                                           AS FC_State,
    om.FC_Status_Clean                                    AS FC_Status_Clean,
    brim.Contract_ID                                      AS BRIM_Contract_ID,
    brim.Activation_Status                                AS BRIM_Activation_Status,
    brim.Recurring_Type                                   AS BRIM_Recurring_Type,
    brim.BRIM_Feature_Description                         AS BRIM_Feature_Description,
    brim.BRIM_Account_Type                                AS BRIM_Account_Type,
    brim.BRIM_Account_Status                              AS BRIM_Account_Status

FROM (
    SELECT
        a.SN_TMT_CORE_EXTERNAL_ID AS BAN,
        loc.sn_ind_tsm_core_external_id AS AMS_ID,
        a.U_ACCOUNT_CLASSIFICATION AS OM_Account_Type,
        loc.u_network_type AS Network_Type,
        a.u_account_status AS OM_Account_Status,
        CAST(inv.U_SERVICE_INSTANCE_ID_NEW AS STRING) AS Product_ID,
        NULLIF(TRIM(char_val.CHARACTERISTIC_VALUE_REF), '') AS Associated_Product_ID,
        COALESCE(
            NULLIF(TRIM(char_val.CHARACTERISTIC_VALUE_REF), ''),
            CAST(inv.U_SERVICE_INSTANCE_ID_NEW AS STRING)
        ) AS OM_Effective_Product_ID,
        off.NAME AS Feature_Name,
        off.external_id AS Feature_Code,
        inv.state AS FC_STATE,
        CASE
            WHEN LOWER(TRIM(inv.state)) IN ('active', 'inactivation_pending', 'inactivation pending', 'suspended', 'suspend_pending', 'change pending', 'change_pending', 'restore_pending') THEN 'Active'
            ELSE 'Inactive'
        END AS FC_Status_Clean
    FROM `da-prod-dwh-dw01.DP_BASE_SNOW_V.CUSTOMER_ACCOUNT_V` a
    JOIN `da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_INVT_PRODUCT_INVENTORY_V` inv
        ON a.SYS_ID = inv.ACCOUNT_VALUE AND inv.is_deleted = FALSE
    JOIN `da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_PM_PRODUCT_OFFERING_V` off
        ON inv.PRD_OFFERING_VALUE = off.SYS_ID
    LEFT JOIN `da-prod-dwh-dw01.DP_BASE_SNOW_V.CMN_LOCATION_V` loc
        ON inv.SN_PRD_INVT_LOCATION_VALUE = loc.SYS_ID
    LEFT JOIN (
        SELECT cv.SOLD_PRODUCT_REF_VALUE_REF, cv.CHARACTERISTIC_VALUE_REF
        FROM `da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_INVT_PRODUCT_CHARACTERISTICS_V` cv
        JOIN `da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_PM_CHARACTERISTIC_V` cd
            ON cv.CHARACTERISTIC_REF_VALUE_REF = cd.SYS_ID AND cd.code = 'mm_product_id'
    ) char_val
        ON inv.SYS_ID = char_val.SOLD_PRODUCT_REF_VALUE_REF
    WHERE a.IS_DELETED = FALSE
        AND a.SN_TMT_CORE_EXTERNAL_ID IS NOT NULL
        AND TRIM(a.SN_TMT_CORE_EXTERNAL_ID) != ''
        -- pushed down from the outer WHERE; see the header note
        AND {{BAN_KEY:a.SN_TMT_CORE_EXTERNAL_ID}} IN UNNEST(@bans)
        AND CASE
            WHEN LOWER(TRIM(inv.state)) IN ('active', 'inactivation_pending', 'inactivation pending', 'suspended', 'suspend_pending', 'change pending', 'change_pending', 'restore_pending') THEN 'ACTIVE'
            ELSE 'INACTIVE'
        END = 'ACTIVE'
) om

FULL OUTER JOIN (
    SELECT DISTINCT
        sub.BAN,
        sub.VTKEY AS Contract_ID,
        sub.STAT_ACTIVATION AS Activation_Status,
        vt.recurr_service_type AS Recurring_Type,
        sub.Product_id AS Product_ID,
        sub.Feature_desc AS BRIM_Feature_Description,
        sub.FEATURE_CODE AS Feature_Code,
        bus.SEGMENT AS BRIM_Account_Type,
        sub.crm_status AS CRM_Status,
        CASE
            WHEN LOGICAL_AND(sub.crm_status = 'INACTIVE' OR sub.FEATURE_CODE IN ('LTPYM','NA','ADMFEECGF','LTPYI','ADMFEECGFV','1134IWFV')) OVER (PARTITION BY sub.BAN) THEN 'INACTIVE'
            ELSE 'ACTIVE'
        END AS BRIM_Account_Status
    FROM `da-prod-rpt-finance.AV_BRSPD_DS_RAR.BRIM_PROD_SUBSCRIPTIONS` sub
    LEFT JOIN `da-prod-rpt-finance.BRSPD_DS_RAR.DFKK_VT_I` vt
        ON sub.VTKEY = vt.Vtkey AND sub.FEATURE_CODE = vt.zzfeatcd_pco
    LEFT JOIN `da-prod-rpt-finance.AV_BRSPD_DS_RAR.BUSINESS_SEGMENT_V` bus
        ON sub.ban = bus.ban
    WHERE sub.crm_status = 'ACTIVE'
        -- pushed down from the outer WHERE; the window above partitions BY sub.BAN, so
        -- restricting the BAN set cannot change any surviving partition's value
        AND {{BAN_KEY:sub.BAN}} IN UNNEST(@bans)
        AND vt.recurr_service_type IN ('ZREC', 'ZUSG')
        AND sub.FEATURE_CODE NOT IN ('LTPYM','NA','ADMFEECGF','LTPYI','ADMFEECGFV','1134IWFV')
) brim
    ON om.BAN = brim.BAN
    AND om.OM_Effective_Product_ID = brim.Product_ID
    AND om.Feature_Code = brim.Feature_Code

WHERE {{BAN_KEY:COALESCE(om.BAN, brim.BAN)}} IN UNNEST(@bans)
    AND LOWER(TRIM(COALESCE(om.OM_Account_Type, brim.BRIM_Account_Type))) NOT IN ('small business', 'smb', 'business')
