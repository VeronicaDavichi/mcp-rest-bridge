package com.veronicadavichi.mcprestbridge.notifications.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.notifications.NotificationEntity;
import java.time.Instant;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface NotificationMapper extends BaseMapper<NotificationEntity> {

    @Update("UPDATE mcp_user_notification SET read_at = #{at}, updated_at = #{at}"
            + " WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId} AND read_at IS NULL")
    int markRead(
            @Param("id") long id, @Param("tenantId") long tenantId,
            @Param("userId") long userId, @Param("at") Instant at);

    @Update("UPDATE mcp_user_notification SET dismissed_at = #{at}, updated_at = #{at}"
            + " WHERE id = #{id} AND tenant_id = #{tenantId} AND user_id = #{userId}"
            + " AND dismissed_at IS NULL")
    int markDismissed(
            @Param("id") long id, @Param("tenantId") long tenantId,
            @Param("userId") long userId, @Param("at") Instant at);

    @Update("UPDATE mcp_user_notification SET dismissed_at = #{at}, updated_at = #{at}"
            + " WHERE tenant_id = #{tenantId} AND user_id = #{userId} AND dismissed_at IS NULL")
    int dismissAll(
            @Param("tenantId") long tenantId, @Param("userId") long userId, @Param("at") Instant at);
}
