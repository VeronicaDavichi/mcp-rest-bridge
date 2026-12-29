package com.veronicadavichi.mcprestbridge.modules.service.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.model.ToolParamSource;
import java.sql.Timestamp;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ServiceMapper extends BaseMapper<ServiceEntity> {

    int softDeleteById(
            @Param("id") long id,
            @Param("version") int version,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    int softDeleteToolsByServiceId(
            @Param("serviceId") long serviceId,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    int updateEnabledIfChanged(
            @Param("id") long id,
            @Param("enabled") boolean enabled,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    int bumpVersions(
            @Param("ids") List<Long> ids,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    List<ToolParamSource> selectToolParamSourcesByServiceId(@Param("serviceId") long serviceId);
}
