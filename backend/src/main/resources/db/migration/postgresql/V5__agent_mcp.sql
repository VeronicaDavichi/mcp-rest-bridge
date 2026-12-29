ALTER TABLE mcp_client_token
    ADD COLUMN token_type VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'CLIENT';

CREATE INDEX idx_token_type ON mcp_client_token (tenant_id, token_type, status);

CREATE TABLE mcp_agent_audit (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    token_id BIGINT NOT NULL,
    tool_name VARCHAR(64) COLLATE "C" NOT NULL,
    target_type VARCHAR(20) COLLATE "C" NULL,
    target_id BIGINT NULL,
    action VARCHAR(20) COLLATE "C" NOT NULL,
    result VARCHAR(20) COLLATE "C" NOT NULL,
    error_code INT NULL,
    request_digest CHAR(64) COLLATE "C" NULL,
    client_info VARCHAR(200) COLLATE "C" NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    PRIMARY KEY (id)
);
CREATE INDEX idx_agent_audit_tenant_time ON mcp_agent_audit (tenant_id, created_at);
CREATE INDEX idx_agent_audit_token ON mcp_agent_audit (tenant_id, token_id, created_at);
