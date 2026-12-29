INSERT INTO mcp_tenant (
    id, code, name, name_norm, status, expires_at, route_mode, schema_name, ds_key,
    created_at, created_by, updated_at, updated_by, version, deleted_seq
)
SELECT
    1, 'default', '默认租户', '默认租户', 'ACTIVE', NULL, 'SHARED_TABLE', NULL, NULL,
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', 0,
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL, 0, 0
FROM (VALUES (1)) AS seed(anchor)
WHERE NOT EXISTS (SELECT 1 FROM mcp_tenant WHERE id = 1);

INSERT INTO mcp_tag (
    id, tenant_id, name, name_norm, color,
    created_at, created_by, updated_at, updated_by, version, deleted_seq
)
SELECT
    1, 1, '示例', '示例', '#1677FF',
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL,
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL, 0, 0
FROM (VALUES (1)) AS seed(anchor)
WHERE NOT EXISTS (SELECT 1 FROM mcp_tag WHERE id = 1);

INSERT INTO mcp_tag (
    id, tenant_id, name, name_norm, color,
    created_at, created_by, updated_at, updated_by, version, deleted_seq
)
SELECT
    2, 1, '内部', '内部', '#52C41A',
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL,
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL, 0, 0
FROM (VALUES (1)) AS seed(anchor)
WHERE NOT EXISTS (SELECT 1 FROM mcp_tag WHERE id = 2);

INSERT INTO mcp_tag (
    id, tenant_id, name, name_norm, color,
    created_at, created_by, updated_at, updated_by, version, deleted_seq
)
SELECT
    3, 1, '公开', '公开', '#FA8C16',
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL,
    TIMESTAMPTZ '2026-01-01 00:00:00.000+00', NULL, 0, 0
FROM (VALUES (1)) AS seed(anchor)
WHERE NOT EXISTS (SELECT 1 FROM mcp_tag WHERE id = 3);
