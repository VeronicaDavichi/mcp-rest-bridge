CREATE TABLE mcp_tenant (
    id BIGINT NOT NULL,
    code VARCHAR(50) COLLATE "C" NOT NULL,
    name VARCHAR(100) COLLATE "C" NOT NULL,
    name_norm VARCHAR(100) COLLATE "C" NOT NULL,
    status VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMPTZ(3) NULL,
    route_mode VARCHAR(20) COLLATE "C" NOT NULL DEFAULT 'SHARED_TABLE',
    schema_name VARCHAR(64) COLLATE "C" NULL,
    ds_key VARCHAR(64) COLLATE "C" NULL,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NOT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_tenant_code UNIQUE (code, deleted_seq),
    CONSTRAINT uk_tenant_name UNIQUE (name_norm, deleted_seq)
);
CREATE INDEX idx_tenant_status ON mcp_tenant (status);

CREATE TABLE mcp_user (
    id BIGINT NOT NULL,
    tenant_id BIGINT NOT NULL,
    username VARCHAR(64) COLLATE "C" NOT NULL,
    display_name VARCHAR(64) COLLATE "C" NULL,
    role VARCHAR(20) COLLATE "C" NOT NULL DEFAULT 'USER',
    status VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'ACTIVE',
    email VARCHAR(128) COLLATE "C" NULL,
    password_hash VARCHAR(255) COLLATE "C" NULL,
    failed_attempts INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ(3) NULL,
    auth_source VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'LOCAL',
    external_id VARCHAR(128) COLLATE "C" NULL,
    external_provider VARCHAR(32) COLLATE "C" NULL,
    last_login_at TIMESTAMPTZ(3) NULL,
    last_login_ip VARCHAR(45) COLLATE "C" NULL,
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    deleted_seq BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_username UNIQUE (tenant_id, username, deleted_seq),
    CONSTRAINT uk_user_external UNIQUE (tenant_id, external_provider, external_id, deleted_seq)
);
CREATE INDEX idx_user_role ON mcp_user (tenant_id, role, status);

CREATE TABLE mcp_config (
    id BIGINT NOT NULL,
    scope VARCHAR(10) COLLATE "C" NOT NULL,
    tenant_id BIGINT NOT NULL DEFAULT 0,
    config_key VARCHAR(80) COLLATE "C" NOT NULL,
    value VARCHAR(500) COLLATE "C" NOT NULL,
    value_type VARCHAR(10) COLLATE "C" NOT NULL DEFAULT 'STRING',
    created_at TIMESTAMPTZ(3) NOT NULL,
    created_by BIGINT NULL,
    updated_at TIMESTAMPTZ(3) NOT NULL,
    updated_by BIGINT NULL,
    version INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_config UNIQUE (scope, tenant_id, config_key)
);
