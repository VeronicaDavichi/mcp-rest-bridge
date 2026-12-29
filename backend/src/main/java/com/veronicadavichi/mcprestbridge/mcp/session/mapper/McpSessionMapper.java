package com.veronicadavichi.mcprestbridge.mcp.session.mapper;

import java.time.Instant;
import org.apache.ibatis.annotations.Param;

public interface McpSessionMapper {

    int insert(SessionRow row);

    SessionRow selectById(@Param("sessionId") String sessionId);

    int updateTouch(
            @Param("sessionId") String sessionId,
            @Param("lastSeenAt") Instant lastSeenAt,
            @Param("expiresAt") Instant expiresAt);

    int deleteById(@Param("sessionId") String sessionId);
}
