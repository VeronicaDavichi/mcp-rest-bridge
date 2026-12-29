package com.veronicadavichi.mcprestbridge.modules.service.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;

public interface ServiceAuthParamMapper extends BaseMapper<ServiceAuthParamEntity> {

    int softDeleteById(
            @Param("id") long id,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    int softDeleteByServiceId(
            @Param("serviceId") long serviceId,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);
}
