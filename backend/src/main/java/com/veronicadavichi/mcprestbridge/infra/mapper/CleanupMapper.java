package com.veronicadavichi.mcprestbridge.infra.mapper;

import java.sql.Timestamp;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.veronicadavichi.mcprestbridge.infra.entity.ArtifactCleanupRow;

/**
 * Cross-tenant cleanup statements. This mapper is deliberately executed only
 * through the plugin-free cleanup SqlSessionFactory.
 */
public interface CleanupMapper {

    List<Long> selectExpiredImportSessionIds(
            @Param("before") Timestamp before, @Param("limit") int limit);

    int deleteImportSessionsByIds(@Param("ids") List<Long> ids);

    List<Long> selectExpiredNotificationIds(
            @Param("before") Timestamp before, @Param("limit") int limit);

    int deleteNotificationsByIds(@Param("ids") List<Long> ids);

    List<Long> selectOperationLogIdsBefore(
            @Param("before") Timestamp before, @Param("limit") int limit);

    int deleteOperationLogsByIds(@Param("ids") List<Long> ids);

    List<Long> selectOperationLogTenantIds();

    List<Long> selectOperationLogIdsBeforeForTenant(
            @Param("tenantId") long tenantId,
            @Param("before") Timestamp before,
            @Param("limit") int limit);

    List<ArtifactCleanupRow> selectExpiredArtifacts(
            @Param("before") Timestamp before, @Param("limit") int limit);

    int deleteArtifactsByIds(@Param("ids") List<Long> ids);
}
