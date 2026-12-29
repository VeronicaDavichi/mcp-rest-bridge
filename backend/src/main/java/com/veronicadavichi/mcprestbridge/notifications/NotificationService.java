package com.veronicadavichi.mcprestbridge.notifications;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationDismissAllResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationDismissResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationReadResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationView;
import com.veronicadavichi.mcprestbridge.notifications.dto.UnreadCountResponse;
import com.veronicadavichi.mcprestbridge.notifications.mapper.NotificationMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 011 notifications: after-commit async fan-out of 010 events into one row per
 * recipient, recipient rules N2, templates N3, expire_at N4, plus the 5 query
 * endpoints N5~N8. Fan-out failures only log; they never roll back the business
 * transaction and are not retried.
 */
@Service
public class NotificationService implements NotificationPublisher {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int BATCH = 500;
    private static final int MAX_TITLE = 200;
    private static final int MAX_BODY = 500;
    private static final Set<String> ADMIN_ROLES = Set.of("ROOT", "SUPER_ADMIN", "ADMIN");

    private final NotificationMapper mapper;
    private final UserMapper userMapper;
    private final ConfigService configService;
    private final SnowflakeIdGenerator idGenerator;
    private final RecordingNotificationPublisher recorder;
    private final ThreadPoolTaskExecutor mcpAsync;
    private final Clock clock;

    public NotificationService(
            NotificationMapper mapper,
            UserMapper userMapper,
            ConfigService configService,
            SnowflakeIdGenerator idGenerator,
            RecordingNotificationPublisher recorder,
            @Qualifier("mcpAsync") ThreadPoolTaskExecutor mcpAsync,
            Clock clock) {
        this.mapper = mapper;
        this.userMapper = userMapper;
        this.configService = configService;
        this.idGenerator = idGenerator;
        this.recorder = recorder;
        this.mcpAsync = mcpAsync;
        this.clock = clock;
    }

    // ---- publish (N1~N4) -----------------------------------------------------

    @Override
    public void publish(NotificationEvent event) {
        if (event == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    recorder.record(event);
                    dispatch(event);
                }
            });
        } else {
            recorder.record(event);
            dispatch(event);
        }
    }

    private void dispatch(NotificationEvent event) {
        try {
            mcpAsync.execute(() -> TenantContext.runAs(event.tenantId(), () -> {
                try {
                    fanout(event);
                } catch (RuntimeException ex) {
                    log.warn("Notification fan-out failed (type={}, requestId={}): {}", event.type(),
                            event.requestId(), LogSanitizer.sanitize(ex.getClass().getSimpleName()));
                }
            }));
        } catch (RuntimeException ex) {
            log.warn("Notification dispatch rejected (type={}, requestId={}): {}", event.type(),
                    event.requestId(), LogSanitizer.sanitize(ex.getClass().getSimpleName()));
        }
    }

    private void fanout(NotificationEvent event) {
        List<Long> recipients = recipients(event);
        if (recipients.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        int days = configService.notifyRetentionDays(event.tenantId());
        Instant expireAt = now.plus(Duration.ofDays(days));
        String title = truncate(templateTitle(event), MAX_TITLE);
        String body = truncate(templateBody(event), MAX_BODY);
        for (int offset = 0; offset < recipients.size(); offset += BATCH) {
            List<Long> chunk = recipients.subList(offset, Math.min(offset + BATCH, recipients.size()));
            for (Long userId : chunk) {
                NotificationEntity row = new NotificationEntity();
                row.setId(idGenerator.nextId());
                row.setTenantId(event.tenantId());
                row.setUserId(userId);
                row.setType(event.type());
                row.setTitle(title);
                row.setBody(body);
                row.setTargetType(event.targetType());
                row.setTargetId(event.targetId());
                row.setTargetName(event.targetName());
                row.setActorUserId(event.actorUserId());
                row.setActorName(event.actorName());
                row.setRequestId(event.requestId());
                row.setExpireAt(expireAt);
                row.setCreatedAt(now);
                row.setCreatedBy(event.actorUserId());
                row.setUpdatedAt(now);
                row.setUpdatedBy(event.actorUserId());
                row.setVersion(0);
                try {
                    mapper.insert(row);
                } catch (RuntimeException ex) {
                    log.warn("Notification insert failed (type={}, userId={}): {}", event.type(), userId,
                            LogSanitizer.sanitize(ex.getClass().getSimpleName()));
                }
            }
        }
    }

    private List<Long> recipients(NotificationEvent event) {
        String type = event.type();
        if (NotificationEvent.REQUEST_SUBMITTED.equals(type)) {
            List<Long> admins = activeUserIds(List.of("ROOT", "SUPER_ADMIN", "ADMIN"));
            admins.remove(event.requesterUserId());
            return admins;
        }
        if (NotificationEvent.REQUEST_APPROVED.equals(type)
                || NotificationEvent.REQUEST_REJECTED.equals(type)) {
            return event.requesterUserId() == null ? List.of() : List.of(event.requesterUserId());
        }
        if (NotificationEvent.OBJECT_CREATED.equals(type)
                || NotificationEvent.OBJECT_UPDATED.equals(type)
                || NotificationEvent.OBJECT_DELETED.equals(type)) {
            List<Long> users = activeUserIds(null);
            users.remove(event.actorUserId());
            return users;
        }
        return List.of();
    }

    private List<Long> activeUserIds(List<String> roles) {
        QueryWrapper<UserEntity> query = new QueryWrapper<UserEntity>()
                .select("id").eq("status", "ACTIVE").orderByAsc("id");
        if (roles != null) {
            query.in("role", roles);
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (UserEntity user : userMapper.selectList(query)) {
            ids.add(user.getId());
        }
        return new ArrayList<>(ids);
    }

    private static String typeLabel(String targetType) {
        return "SERVICE".equals(targetType) ? "服务" : "TOOL".equals(targetType) ? "工具" : String.valueOf(targetType);
    }

    private static String templateTitle(NotificationEvent event) {
        String name = event.targetName() == null ? "" : event.targetName();
        String label = typeLabel(event.targetType());
        return switch (event.type()) {
            case NotificationEvent.OBJECT_CREATED -> "新增" + label + "：" + name;
            case NotificationEvent.OBJECT_UPDATED -> "更新" + label + "：" + name;
            case NotificationEvent.OBJECT_DELETED -> "删除" + label + "：" + name;
            case NotificationEvent.REQUEST_SUBMITTED ->
                    "待审批：" + event.targetType() + " " + event.action() + "「" + name + "」";
            case NotificationEvent.REQUEST_APPROVED -> "申请已通过：" + name;
            case NotificationEvent.REQUEST_REJECTED -> "申请被驳回：" + name;
            default -> event.type();
        };
    }

    private static String templateBody(NotificationEvent event) {
        String actor = event.actorName() == null || event.actorName().isBlank() ? null : event.actorName();
        return switch (event.type()) {
            case NotificationEvent.OBJECT_CREATED, NotificationEvent.OBJECT_UPDATED ->
                    actor == null ? null : "操作人：" + actor;
            case NotificationEvent.OBJECT_DELETED -> {
                String cascade = event.cascadeToolCount() != null && event.cascadeToolCount() > 0
                        ? "级联删除 " + event.cascadeToolCount() + " 个工具" : null;
                if (actor != null && cascade != null) {
                    yield "操作人：" + actor + "；" + cascade;
                }
                if (cascade != null) {
                    yield cascade;
                }
                yield actor == null ? null : "操作人：" + actor;
            }
            case NotificationEvent.REQUEST_SUBMITTED ->
                    event.requesterName() == null ? null : "申请人：" + event.requesterName();
            case NotificationEvent.REQUEST_APPROVED -> {
                StringBuilder body = new StringBuilder();
                if (actor != null) {
                    body.append("审批人：").append(actor);
                }
                if (event.comment() != null && !event.comment().isBlank()) {
                    if (body.length() > 0) {
                        body.append("；");
                    }
                    body.append("意见：").append(event.comment());
                }
                yield body.length() == 0 ? null : body.toString();
            }
            case NotificationEvent.REQUEST_REJECTED -> {
                StringBuilder body = new StringBuilder();
                if (actor != null) {
                    body.append("审批人：").append(actor).append("；");
                }
                body.append("原因：").append(event.comment() == null ? "" : event.comment());
                yield body.toString();
            }
            default -> null;
        };
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    // ---- query APIs (N5~N8) --------------------------------------------------

    public PageResult<NotificationView> list(boolean includeDismissed, PageParams params, Principal actor) {
        QueryWrapper<NotificationEntity> query = new QueryWrapper<>();
        query.eq("user_id", actor.userId());
        if (!includeDismissed) {
            query.isNull("dismissed_at");
        }
        query.orderByDesc("created_at", "id");
        Page<NotificationEntity> page = mapper.selectPage(new Page<>(params.page(), params.pageSize()), query);
        List<NotificationView> views = new ArrayList<>();
        for (NotificationEntity row : page.getRecords()) {
            views.add(toView(row));
        }
        return PageResult.of(views, page.getTotal(), params);
    }

    public UnreadCountResponse unreadCount(Principal actor) {
        Long count = mapper.selectCount(new QueryWrapper<NotificationEntity>()
                .eq("user_id", actor.userId())
                .isNull("read_at")
                .isNull("dismissed_at"));
        return new UnreadCountResponse(count == null ? 0 : count);
    }

    public NotificationReadResult markRead(long id, Principal actor) {
        NotificationEntity row = requireOwned(id, actor);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (row.getReadAt() == null) {
            mapper.markRead(id, actor.tenantId(), actor.userId(), now);
            row.setReadAt(now);
        }
        return new NotificationReadResult(id, row.getReadAt());
    }

    public NotificationDismissResult dismiss(long id, Principal actor) {
        NotificationEntity row = requireOwned(id, actor);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (row.getDismissedAt() == null) {
            mapper.markDismissed(id, actor.tenantId(), actor.userId(), now);
            row.setDismissedAt(now);
        }
        return new NotificationDismissResult(id, row.getDismissedAt());
    }

    public NotificationDismissAllResult dismissAll(Principal actor) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        int count = mapper.dismissAll(actor.tenantId(), actor.userId(), now);
        return new NotificationDismissAllResult(count);
    }

    private NotificationEntity requireOwned(long id, Principal actor) {
        NotificationEntity row = mapper.selectById(id);
        if (row == null || row.getUserId() == null || row.getUserId() != actor.userId()) {
            throw new BizException(ErrorCode.NOT_FOUND, "通知不存在");
        }
        return row;
    }

    private static NotificationView toView(NotificationEntity row) {
        return new NotificationView(
                row.getId(), row.getType(), row.getTitle(), row.getBody(), row.getTargetType(),
                row.getTargetId(), row.getTargetName(), row.getActorUserId(), row.getActorName(),
                row.getRequestId(), row.getReadAt() != null, row.getDismissedAt() != null,
                row.getCreatedAt(), row.getReadAt(), row.getDismissedAt());
    }
}
