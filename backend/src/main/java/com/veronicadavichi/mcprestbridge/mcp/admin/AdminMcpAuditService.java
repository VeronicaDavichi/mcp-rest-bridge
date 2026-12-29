package com.veronicadavichi.mcprestbridge.mcp.admin;

import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import java.sql.Timestamp;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Append-only writer for {@code mcp_agent_audit} (AD16). Only a SHA-256 digest
 * of the arguments is stored, never the raw payload or credentials.
 */
@Service
public class AdminMcpAuditService {

    private static final Logger log = LoggerFactory.getLogger(AdminMcpAuditService.class);
    private static final String INSERT = "INSERT INTO mcp_agent_audit (id, tenant_id, token_id,"
            + " tool_name, target_type, target_id, action, result, error_code, request_digest,"
            + " client_info, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbc;
    private final SnowflakeIdGenerator idGenerator;
    private final Clock clock;

    public AdminMcpAuditService(JdbcTemplate jdbc, SnowflakeIdGenerator idGenerator, Clock clock) {
        this.jdbc = jdbc;
        this.idGenerator = idGenerator;
        this.clock = clock;
    }

    public void record(
            long tenantId, long tokenId, String toolName, String targetType, Long targetId,
            String action, String result, Integer errorCode, String requestDigest, String clientInfo) {
        try {
            jdbc.update(INSERT, idGenerator.nextId(), tenantId, tokenId, truncate(toolName, 64),
                    truncate(targetType, 20), targetId, truncate(action, 20), result, errorCode,
                    requestDigest, truncate(clientInfo, 200), Timestamp.from(clock.instant()));
        } catch (RuntimeException ex) {
            // Audit failures must be visible in logs but must not turn a completed
            // admin call into an ambiguous error for the agent.
            log.error("Failed to write mcp_agent_audit row (tool={}): {}", toolName,
                    ex.getClass().getSimpleName());
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
