CREATE TABLE mcp_service (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    name VARCHAR(100) COLLATE "C" NOT NULL,
    name_norm VARCHAR(100) COLLATE "C" NOT NULL,
    short_name VARCHAR(8) COLLATE "C" NOT NULL,
    url_prefix VARCHAR(500) COLLATE "C" NOT NULL,
    description VARCHAR(500) COLLATE "C" NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_service_name UNIQUE (tenant_id, name_norm, deleted_seq)
);
CREATE INDEX idx_service_enabled_updated ON mcp_service (tenant_id, enabled, updated_at);

CREATE TABLE mcp_service_auth_param (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL,
    location VARCHAR(20) COLLATE "C" NOT NULL,
    origin_name VARCHAR(100) COLLATE "C" NOT NULL,
    mcp_name VARCHAR(100) COLLATE "C" NOT NULL,
    description VARCHAR(500) COLLATE "C" NULL,
    relation VARCHAR(3) COLLATE "C" NOT NULL DEFAULT 'AND',
    seq INT NOT NULL,
    value VARCHAR(1000) COLLATE "C" NULL,
    required BOOLEAN NOT NULL DEFAULT TRUE,
    non_empty BOOLEAN NOT NULL DEFAULT FALSE,
    overridable BOOLEAN NOT NULL DEFAULT TRUE,
    is_sensitive BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_auth_service_mcpname UNIQUE (tenant_id, service_id, mcp_name, deleted_seq)
);
CREATE INDEX idx_auth_service ON mcp_service_auth_param (tenant_id, service_id, seq);
CREATE INDEX idx_auth_location ON mcp_service_auth_param (tenant_id, location);

CREATE TABLE mcp_tag (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    name VARCHAR(50) COLLATE "C" NOT NULL,
    name_norm VARCHAR(50) COLLATE "C" NOT NULL,
    color VARCHAR(20) COLLATE "C" NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_tag_name UNIQUE (tenant_id, name_norm, deleted_seq)
);

CREATE TABLE mcp_service_tag (
    tenant_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL,
    tag_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    PRIMARY KEY (tenant_id, service_id, tag_id)
);
CREATE INDEX idx_st_tag ON mcp_service_tag (tenant_id, tag_id);

CREATE TABLE mcp_tool (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL,
    name VARCHAR(100) COLLATE "C" NOT NULL,
    name_norm VARCHAR(100) COLLATE "C" NOT NULL,
    description VARCHAR(1000) COLLATE "C" NULL,
    http_method VARCHAR(10) COLLATE "C" NOT NULL,
    origin_path VARCHAR(1000) COLLATE "C" NOT NULL,
    mcp_path VARCHAR(1000) COLLATE "C" NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    request_json JSONB NULL,
    response_json JSONB NULL,
    param_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_tool_name UNIQUE (tenant_id, name_norm, deleted_seq)
);
CREATE INDEX idx_tool_service ON mcp_tool (tenant_id, service_id, deleted_seq);
CREATE INDEX idx_tool_enabled ON mcp_tool (tenant_id, enabled, deleted_seq);
CREATE INDEX idx_tool_method ON mcp_tool (tenant_id, http_method);

CREATE TABLE mcp_import_session (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL,
    status VARCHAR(20) COLLATE "C" NOT NULL,
    file_name VARCHAR(255) COLLATE "C" NOT NULL,
    file_size BIGINT NOT NULL,
    file_sha256 CHAR(64) COLLATE "C" NULL,
    file_path VARCHAR(500) COLLATE "C" NOT NULL,
    parsed_json JSONB NULL,
    item_total INT NOT NULL DEFAULT 0,
    warning_count INT NOT NULL DEFAULT 0,
    expires_at TIMESTAMPTZ(3) NOT NULL,
    committed_at TIMESTAMPTZ(3) NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX idx_import_service_status ON mcp_import_session (tenant_id, service_id, status);
CREATE INDEX idx_import_expire ON mcp_import_session (expires_at);
