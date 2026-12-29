package com.mcpbridge.infra;

import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;

public interface AuditLogMapper {

    int insert(
            @Param("e") AuditEvent event,
            @Param("id") long id,
            @Param("detailJson") String detailJson,
            @Param("createdAt") Timestamp createdAt);
}
