package com.veronicadavichi.mcprestbridge.modules.dashboard.mapper;

import org.apache.ibatis.annotations.Select;

public interface DashboardMapper {

    @Select("SELECT COUNT(*) FROM mcp_tool WHERE deleted_seq = 0")
    long countLiveTools();
}
