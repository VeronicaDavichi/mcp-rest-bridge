package com.veronicadavichi.mcprestbridge.modules.imports.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.imports.entity.ImportSessionEntity;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;

public interface ImportSessionMapper extends BaseMapper<ImportSessionEntity> {

    int insertSession(@Param("e") ImportSessionEntity entity, @Param("tenantId") long tenantId);

    int markCommitted(
            @Param("id") long id,
            @Param("serviceId") long serviceId,
            @Param("tenantId") long tenantId,
            @Param("now") Timestamp now);

    int updateCommitResult(
            @Param("id") long id,
            @Param("tenantId") long tenantId,
            @Param("parsedJson") String parsedJson);

    int markCancelled(
            @Param("id") long id,
            @Param("serviceId") long serviceId,
            @Param("tenantId") long tenantId,
            @Param("now") Timestamp now);
}
