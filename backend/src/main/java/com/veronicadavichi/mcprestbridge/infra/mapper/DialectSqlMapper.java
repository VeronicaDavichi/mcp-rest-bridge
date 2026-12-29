package com.veronicadavichi.mcprestbridge.infra.mapper;

import java.sql.Timestamp;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.veronicadavichi.mcprestbridge.infra.entity.TrafficBucketRow;

/**
 * The single convergence point for dialect-specific SQL. Every statement has
 * one mysql and one postgresql implementation selected by databaseId.
 */
public interface DialectSqlMapper {

    int insertServiceTagIgnore(
            @Param("tenantId") long tenantId,
            @Param("serviceId") long serviceId,
            @Param("tagId") long tagId,
            @Param("createdAt") Timestamp createdAt);

    int upsertConfig(
            @Param("id") long id,
            @Param("scope") String scope,
            @Param("tenantId") long tenantId,
            @Param("configKey") String configKey,
            @Param("value") String value,
            @Param("valueType") String valueType,
            @Param("createdAt") Timestamp createdAt,
            @Param("createdBy") Long createdBy,
            @Param("updatedAt") Timestamp updatedAt,
            @Param("updatedBy") Long updatedBy);

    List<TrafficBucketRow> trafficHourly(
            @Param("tenantId") long tenantId,
            @Param("from") Timestamp from,
            @Param("to") Timestamp to);

    List<TrafficBucketRow> trafficDaily(
            @Param("tenantId") long tenantId,
            @Param("from") Timestamp from,
            @Param("to") Timestamp to);

    int deleteExpiredImportSessions(
            @Param("before") Timestamp before,
            @Param("limit") int limit);
}
