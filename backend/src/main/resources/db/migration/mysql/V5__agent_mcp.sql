ALTER TABLE mcp_client_token
    ADD COLUMN token_type VARCHAR(10) COLLATE utf8mb4_0900_bin NOT NULL DEFAULT 'CLIENT' AFTER scope_mode;

CREATE INDEX idx_token_type ON mcp_client_token (tenant_id, token_type, status);

CREATE TABLE mcp_agent_audit (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    token_id BIGINT NOT NULL,
    tool_name VARCHAR(64) COLLATE utf8mb4_0900_bin NOT NULL,
    target_type VARCHAR(20) COLLATE utf8mb4_0900_bin NULL,
    target_id BIGINT NULL,
    action VARCHAR(20) COLLATE utf8mb4_0900_bin NOT NULL,
    result VARCHAR(20) COLLATE utf8mb4_0900_bin NOT NULL,
    error_code INT NULL,
    request_digest CHAR(64) COLLATE utf8mb4_0900_bin NULL,
    client_info VARCHAR(200) COLLATE utf8mb4_0900_bin NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_agent_audit_tenant_time (tenant_id, created_at),
    KEY idx_agent_audit_token (tenant_id, token_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
