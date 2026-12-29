package com.veronicadavichi.mcprestbridge.modules.change.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.change.entity.ChangeRequestEntity;
import java.time.Instant;
import org.apache.ibatis.annotations.Param;

public interface ChangeRequestMapper extends BaseMapper<ChangeRequestEntity> {

    int insertRequest(@Param("e") ChangeRequestEntity entity, @Param("draftJson") String draftJson);

    int casApprove(
            @Param("id") long id,
            @Param("tenantId") long tenantId,
            @Param("reviewerId") long reviewerId,
            @Param("reviewedAt") Instant reviewedAt,
            @Param("comment") String comment,
            @Param("appliedAt") Instant appliedAt,
            @Param("dedupKey") String dedupKey,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") long updatedBy);

    int casReject(
            @Param("id") long id,
            @Param("tenantId") long tenantId,
            @Param("reviewerId") long reviewerId,
            @Param("reviewedAt") Instant reviewedAt,
            @Param("comment") String comment,
            @Param("dedupKey") String dedupKey,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") long updatedBy);

    int casWithdraw(
            @Param("id") long id,
            @Param("tenantId") long tenantId,
            @Param("dedupKey") String dedupKey,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") long updatedBy);
}
