package com.veronicadavichi.mcprestbridge.modules.access.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.access.entity.ClientTokenEntity;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;

public interface ClientTokenMapper extends BaseMapper<ClientTokenEntity> {

    int softDelete(
            @Param("id") long id,
            @Param("tenantId") long tenantId,
            @Param("now") Timestamp now,
            @Param("actorId") Long actorId);

    int updateLastUsed(
            @Param("id") long id,
            @Param("tenantId") long tenantId,
            @Param("now") Timestamp now,
            @Param("ip") String ip);

    int disableByUser(
            @Param("tenantId") long tenantId,
            @Param("userId") long userId,
            @Param("now") Timestamp now,
            @Param("actorId") Long actorId);
}
