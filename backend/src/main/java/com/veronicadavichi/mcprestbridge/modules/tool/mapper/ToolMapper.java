package com.veronicadavichi.mcprestbridge.modules.tool.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;

public interface ToolMapper extends BaseMapper<ToolEntity> {

    int insertTool(@Param("e") ToolEntity entity, @Param("tenantId") long tenantId);

    int updateTool(@Param("e") ToolEntity entity, @Param("tenantId") long tenantId);

    int updateEnabledIfChanged(
            @Param("id") long id,
            @Param("enabled") boolean enabled,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    int softDeleteById(
            @Param("id") long id,
            @Param("version") int version,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);
}
