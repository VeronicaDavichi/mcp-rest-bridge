CREATE TABLE mcp_client_token (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) COLLATE "C" NOT NULL,
    token_prefix VARCHAR(32) COLLATE "C" NOT NULL,
    token_hash CHAR(64) COLLATE "C" NOT NULL,
    status VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'ACTIVE',
    scope_mode VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'ALL',
    expires_at TIMESTAMPTZ(3) NULL,
    last_used_at TIMESTAMPTZ(3) NULL,
    last_used_ip VARCHAR(45) COLLATE "C" NULL,
    description VARCHAR(500) COLLATE "C" NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_token UNIQUE (tenant_id, token_hash, deleted_seq)
);
CREATE INDEX idx_token_hash ON mcp_client_token (token_hash);
CREATE INDEX idx_token_user ON mcp_client_token (tenant_id, user_id);
CREATE INDEX idx_token_status ON mcp_client_token (tenant_id, status);

CREATE TABLE mcp_token_service_scope (
    tenant_id BIGINT NOT NULL,
    token_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    PRIMARY KEY (tenant_id, token_id, service_id)
);
CREATE INDEX idx_tss_service ON mcp_token_service_scope (tenant_id, service_id);

CREATE TABLE mcp_change_request (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    target_type VARCHAR(20) COLLATE "C" NOT NULL,
    action VARCHAR(10) COLLATE "C" NOT NULL,
    target_id BIGINT NULL,
    target_name_norm VARCHAR(120) COLLATE "C" NULL,
    parent_service_id BIGINT NULL,
    base_version INT NULL,
    draft_json JSONB NOT NULL,
    status VARCHAR(12) COLLATE "C" NOT NULL DEFAULT 'PENDING',
    dedup_key VARCHAR(160) COLLATE "C" NOT NULL,
    requester_user_id BIGINT NOT NULL,
    requester_name VARCHAR(64) COLLATE "C" NOT NULL,
    reviewer_user_id BIGINT NULL,
    reviewed_at TIMESTAMPTZ(3) NULL,
    review_comment VARCHAR(500) COLLATE "C" NULL,
    applied_at TIMESTAMPTZ(3) NULL,
    applied_object_id BIGINT NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_request_dedup UNIQUE (tenant_id, dedup_key)
);
CREATE INDEX idx_request_status ON mcp_change_request (tenant_id, status, created_at);
CREATE INDEX idx_request_requester ON mcp_change_request (tenant_id, requester_user_id, created_at);
CREATE INDEX idx_request_target ON mcp_change_request (tenant_id, target_type, target_id);
CREATE INDEX idx_request_parent ON mcp_change_request (tenant_id, parent_service_id, status);

CREATE TABLE mcp_user_notification (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    type VARCHAR(30) COLLATE "C" NOT NULL,
    title VARCHAR(200) COLLATE "C" NOT NULL,
    body VARCHAR(500) COLLATE "C" NULL,
    target_type VARCHAR(20) COLLATE "C" NULL,
    target_id BIGINT NULL,
    target_name VARCHAR(200) COLLATE "C" NULL,
    actor_user_id BIGINT NULL,
    actor_name VARCHAR(64) COLLATE "C" NULL,
    request_id BIGINT NULL,
    read_at TIMESTAMPTZ(3) NULL,
    dismissed_at TIMESTAMPTZ(3) NULL,
    expire_at TIMESTAMPTZ(3) NOT NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX idx_notif_user ON mcp_user_notification (tenant_id, user_id, dismissed_at, created_at);
CREATE INDEX idx_notif_expire ON mcp_user_notification (expire_at);

CREATE TABLE mcp_operation_log (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    source VARCHAR(10) COLLATE "C" NOT NULL,
    action VARCHAR(50) COLLATE "C" NOT NULL,
    user_id BIGINT NULL,
    user_name VARCHAR(64) COLLATE "C" NULL,
    token_id BIGINT NULL,
    token_name VARCHAR(100) COLLATE "C" NULL,
    target_type VARCHAR(20) COLLATE "C" NULL,
    target_id BIGINT NULL,
    target_name VARCHAR(200) COLLATE "C" NULL,
    service_id BIGINT NULL,
    tool_id BIGINT NULL,
    resource_id BIGINT NULL,
    request_id VARCHAR(64) COLLATE "C" NULL,
    method VARCHAR(100) COLLATE "C" NULL,
    result VARCHAR(10) COLLATE "C" NOT NULL,
    error_code VARCHAR(20) COLLATE "C" NULL,
    error_message VARCHAR(500) COLLATE "C" NULL,
    duration_ms INT NULL,
    client_ip VARCHAR(45) COLLATE "C" NULL,
    user_agent VARCHAR(300) COLLATE "C" NULL,
    detail_json JSONB NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    PRIMARY KEY (id)
);
CREATE INDEX idx_log_created ON mcp_operation_log (tenant_id, created_at);
CREATE INDEX idx_log_service ON mcp_operation_log (tenant_id, service_id, created_at);
CREATE INDEX idx_log_tool ON mcp_operation_log (tenant_id, tool_id, created_at);
CREATE INDEX idx_log_target ON mcp_operation_log (tenant_id, target_type, target_id, created_at);
CREATE INDEX idx_log_token ON mcp_operation_log (tenant_id, token_id, created_at);
CREATE INDEX idx_log_user ON mcp_operation_log (tenant_id, user_id, created_at);

CREATE TABLE mcp_artifact (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    storage_type VARCHAR(10) COLLATE "C" NOT NULL,
    storage_key VARCHAR(500) COLLATE "C" NOT NULL,
    file_name VARCHAR(255) COLLATE "C" NULL,
    content_type VARCHAR(100) COLLATE "C" NULL,
    size_bytes BIGINT NULL,
    sha256 CHAR(64) COLLATE "C" NULL,
    service_id BIGINT NULL,
    tool_id BIGINT NULL,
    token_id BIGINT NULL,
    expires_at TIMESTAMPTZ(3) NOT NULL,
    download_count INT NOT NULL DEFAULT 0,
    last_download_at TIMESTAMPTZ(3) NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX idx_artifact_expire ON mcp_artifact (expires_at);
CREATE INDEX idx_artifact_tool ON mcp_artifact (tenant_id, tool_id, created_at);
CREATE INDEX idx_artifact_token ON mcp_artifact (tenant_id, token_id, created_at);

CREATE TABLE mcp_session (
    session_id VARCHAR(64) COLLATE "C" NOT NULL,
    tenant_id BIGINT NOT NULL,
    token_id BIGINT NOT NULL,
    transport VARCHAR(20) COLLATE "C" NOT NULL,
    negotiated_version VARCHAR(20) COLLATE "C" NOT NULL,
    client_info_json JSONB NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    last_seen_at TIMESTAMPTZ(3) NOT NULL,
    expires_at TIMESTAMPTZ(3) NOT NULL,
    PRIMARY KEY (session_id)
);
CREATE INDEX idx_session_expire ON mcp_session (expires_at);
CREATE INDEX idx_session_token ON mcp_session (tenant_id, token_id);

CREATE TABLE mcp_negotiated_version (
    token_id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    protocol_version VARCHAR(20) COLLATE "C" NOT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    expires_at TIMESTAMPTZ(3) NOT NULL,
    PRIMARY KEY (token_id)
);
CREATE INDEX idx_negotiated_expire ON mcp_negotiated_version (expires_at);
