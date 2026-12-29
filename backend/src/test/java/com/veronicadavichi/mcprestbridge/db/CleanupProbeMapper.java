package com.veronicadavichi.mcprestbridge.db;

import org.apache.ibatis.annotations.Select;

public interface CleanupProbeMapper {

    @Select("SELECT COUNT(*) FROM mcp_service")
    long countAllServices();
}
