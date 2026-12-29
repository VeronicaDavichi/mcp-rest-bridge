package com.veronicadavichi.mcprestbridge.infra.mapper;

import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;

public interface AuditLogMapper {

    int insert(
            @Param("e") AuditEvent event,
            @Param("id") long id,
            @Param("detailJson") String detailJson,
            @Param("createdAt") Timestamp createdAt);
}
