package com.veronicadavichi.mcprestbridge.mcp.session;

import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.mcp.session.mapper.McpSessionMapper;
import com.veronicadavichi.mcprestbridge.mcp.session.mapper.SessionRow;
import java.time.Clock;
import java.time.Instant;

/**
 * DB-backed session metadata. mcp_session has no user_id column, so userId is
 * not persisted; A1 still compares tenantId and tokenId (tokenId implies the
 * owner). Form 1 always negotiates 2024-11-05.
 */
public class DbMcpSessionStore implements McpSessionStore {

    private final McpSessionMapper mapper;
    private final Clock clock;

    public DbMcpSessionStore(McpSessionMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public void save(SessionRecord record) {
        TenantContext.runUnscoped(() -> {
            SessionRow existing = mapper.selectById(record.sessionId());
            if (existing == null) {
                SessionRow row = new SessionRow();
                row.setSessionId(record.sessionId());
                row.setTenantId(record.tenantId());
                row.setTokenId(record.tokenId());
                row.setTransport(record.transport());
                row.setNegotiatedVersion(record.negotiatedVersion());
                row.setClientInfoJson(null);
                row.setCreatedAt(record.createdAt());
                row.setLastSeenAt(record.lastSeenAt());
                row.setExpiresAt(record.expiresAt());
                mapper.insert(row);
            } else {
                mapper.updateTouch(record.sessionId(), record.lastSeenAt(), record.expiresAt());
            }
        });
    }

    @Override
    public SessionRecord find(String sessionId) {
        return TenantContext.callUnscoped(() -> {
            SessionRow row = mapper.selectById(sessionId);
            if (row == null) {
                return null;
            }
            SessionRecord record = new SessionRecord(
                    row.getSessionId(),
                    row.getTenantId() == null ? 0L : row.getTenantId(),
                    0L,
                    row.getTokenId() == null ? 0L : row.getTokenId(),
                    row.getTransport(),
                    row.getNegotiatedVersion(),
                    row.getCreatedAt(),
                    row.getLastSeenAt(),
                    row.getExpiresAt());
            if (record.expired(clock.instant())) {
                mapper.deleteById(sessionId);
                return null;
            }
            return record;
        });
    }

    @Override
    public void delete(String sessionId) {
        TenantContext.runUnscoped(() -> mapper.deleteById(sessionId));
    }

    @Override
    public String mode() {
        return "db";
    }
}
