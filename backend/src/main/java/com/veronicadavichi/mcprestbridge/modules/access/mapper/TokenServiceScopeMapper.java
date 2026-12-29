package com.veronicadavichi.mcprestbridge.modules.access.mapper;

import java.sql.Timestamp;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface TokenServiceScopeMapper {

    List<Long> selectServiceIds(@Param("tenantId") long tenantId, @Param("tokenId") long tokenId);

    int deleteByToken(@Param("tenantId") long tenantId, @Param("tokenId") long tokenId);

    int insertRow(
            @Param("tenantId") long tenantId,
            @Param("tokenId") long tokenId,
            @Param("serviceId") long serviceId,
            @Param("now") Timestamp now);
}
