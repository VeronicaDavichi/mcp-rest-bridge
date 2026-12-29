package com.veronicadavichi.mcprestbridge.modules.dashboard.service;

import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.mapper.DialectSqlMapper;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.infra.entity.TrafficBucketRow;
import com.veronicadavichi.mcprestbridge.modules.dashboard.dto.DashboardOverview;
import com.veronicadavichi.mcprestbridge.modules.dashboard.dto.TrafficPoint;
import com.veronicadavichi.mcprestbridge.modules.dashboard.dto.TrafficResponse;
import com.veronicadavichi.mcprestbridge.modules.dashboard.mapper.DashboardMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class DashboardService {

    private static final int HOUR_LIMIT_DAYS = 7;
    private static final int DAY_LIMIT_DAYS = 90;
    private static final DateTimeFormatter HOUR_KEY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:00:00");
    private static final DateTimeFormatter DAY_KEY = DateTimeFormatter.ofPattern("yyyy-MM-dd 00:00:00");

    private final ServiceMapper serviceMapper;
    private final DashboardMapper dashboardMapper;
    private final DialectSqlMapper dialectSqlMapper;
    private final Clock clock;

    public DashboardService(
            ServiceMapper serviceMapper,
            DashboardMapper dashboardMapper,
            DialectSqlMapper dialectSqlMapper,
            Clock clock) {
        this.serviceMapper = serviceMapper;
        this.dashboardMapper = dashboardMapper;
        this.dialectSqlMapper = dialectSqlMapper;
        this.clock = clock;
    }

    public DashboardOverview overview() {
        long services = serviceMapper.selectCount(null);
        long tools = dashboardMapper.countLiveTools();
        return new DashboardOverview(services, tools, 0, 0);
    }

    public TrafficResponse traffic(String fromRaw, String toRaw, String granularityRaw) {
        List<ValidationError> errors = new ArrayList<>();
        String granularity = granularityRaw == null || granularityRaw.isBlank()
                ? "day" : granularityRaw.trim().toLowerCase(java.util.Locale.ROOT);
        if (!granularity.equals("hour") && !granularity.equals("day")) {
            errors.add(new ValidationError("granularity", "granularity 必须为 hour 或 day"));
        }
        Instant now = clock.instant();
        Instant to = parseInstant(toRaw, "to", errors);
        if (to == null && (toRaw == null || toRaw.isBlank())) {
            to = now;
        }
        Instant from = parseInstant(fromRaw, "from", errors);
        if (from == null && (fromRaw == null || fromRaw.isBlank())) {
            from = to == null ? now.minus(Duration.ofDays(7)) : to.minus(Duration.ofDays(7));
        }
        if (from != null && to != null) {
            if (!from.isBefore(to)) {
                errors.add(new ValidationError("to", "to 必须晚于 from"));
            } else if (granularity.equals("hour")
                    && Duration.between(from, to).compareTo(Duration.ofDays(HOUR_LIMIT_DAYS)) > 0) {
                errors.add(new ValidationError("granularity", "hour 粒度范围不能超过 7 天"));
            } else if (granularity.equals("day")
                    && Duration.between(from, to).compareTo(Duration.ofDays(DAY_LIMIT_DAYS)) > 0) {
                errors.add(new ValidationError("granularity", "day 粒度范围不能超过 90 天"));
            }
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }

        long tenantId = TenantContext.requireTenantId();
        List<TrafficBucketRow> rows = granularity.equals("hour")
                ? dialectSqlMapper.trafficHourly(tenantId, Timestamp.from(from), Timestamp.from(to))
                : dialectSqlMapper.trafficDaily(tenantId, Timestamp.from(from), Timestamp.from(to));
        Map<String, TrafficBucketRow> byBucket = new HashMap<>();
        for (TrafficBucketRow row : rows) {
            byBucket.put(row.getBucketStart(), row);
        }
        List<TrafficPoint> points = new ArrayList<>();
        boolean hourly = granularity.equals("hour");
        Instant cursor = hourly ? from.truncatedTo(ChronoUnit.HOURS) : from.truncatedTo(ChronoUnit.DAYS);
        DateTimeFormatter keyFormat = hourly ? HOUR_KEY : DAY_KEY;
        while (cursor.isBefore(to)) {
            String key = keyFormat.format(cursor.atOffset(ZoneOffset.UTC));
            TrafficBucketRow row = byBucket.get(key);
            points.add(row == null
                    ? new TrafficPoint(key, 0, 0, 0)
                    : new TrafficPoint(key, row.getCalls(), row.getFailures(), row.getAvgDurationMs()));
            cursor = hourly ? cursor.plus(1, ChronoUnit.HOURS) : cursor.plus(1, ChronoUnit.DAYS);
        }
        return new TrafficResponse(from, to, granularity, points);
    }

    private static Instant parseInstant(String raw, String field, List<ValidationError> errors) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw.trim()).toInstant();
        } catch (RuntimeException ex) {
            errors.add(new ValidationError(field, field + " 必须为带时区的 ISO-8601 时间"));
            return null;
        }
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }
}
