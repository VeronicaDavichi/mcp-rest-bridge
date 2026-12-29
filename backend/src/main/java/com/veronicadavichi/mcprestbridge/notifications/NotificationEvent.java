package com.veronicadavichi.mcprestbridge.notifications;

import java.time.Instant;

/**
 * Notification event contract between 010 (change approval) and 011's
 * NotificationService. 011 owns recipient resolution, templates and fan-out.
 */
public record NotificationEvent(
        String type,
        long tenantId,
        Long actorUserId,
        String actorName,
        String targetType,
        Long targetId,
        String targetName,
        Long requestId,
        String action,
        Long requesterUserId,
        String requesterName,
        String comment,
        Integer cascadeToolCount,
        Instant createdAt) {

    public static final String OBJECT_CREATED = "OBJECT_CREATED";
    public static final String OBJECT_UPDATED = "OBJECT_UPDATED";
    public static final String OBJECT_DELETED = "OBJECT_DELETED";
    public static final String REQUEST_SUBMITTED = "REQUEST_SUBMITTED";
    public static final String REQUEST_APPROVED = "REQUEST_APPROVED";
    public static final String REQUEST_REJECTED = "REQUEST_REJECTED";

    public NotificationEvent {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("type is required");
        }
        if (tenantId <= 0) {
            throw new IllegalArgumentException("tenantId must be positive");
        }
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public static Builder builder(String type, long tenantId) {
        return new Builder(type, tenantId);
    }

    public static final class Builder {

        private final String type;
        private final long tenantId;
        private Long actorUserId;
        private String actorName;
        private String targetType;
        private Long targetId;
        private String targetName;
        private Long requestId;
        private String action;
        private Long requesterUserId;
        private String requesterName;
        private String comment;
        private Integer cascadeToolCount;
        private Instant createdAt = Instant.now();

        private Builder(String type, long tenantId) {
            this.type = type;
            this.tenantId = tenantId;
        }

        public Builder actor(Long userId, String name) {
            this.actorUserId = userId;
            this.actorName = name;
            return this;
        }

        public Builder target(String targetType, Long targetId, String targetName) {
            this.targetType = targetType;
            this.targetId = targetId;
            this.targetName = targetName;
            return this;
        }

        public Builder request(Long requestId, String action) {
            this.requestId = requestId;
            this.action = action;
            return this;
        }

        public Builder requester(Long userId, String name) {
            this.requesterUserId = userId;
            this.requesterName = name;
            return this;
        }

        public Builder comment(String comment) {
            this.comment = comment;
            return this;
        }

        public Builder cascadeToolCount(Integer cascadeToolCount) {
            this.cascadeToolCount = cascadeToolCount;
            return this;
        }

        public Builder createdAt(Instant createdAt) {
            this.createdAt = createdAt;
            return this;
        }

        public NotificationEvent build() {
            return new NotificationEvent(type, tenantId, actorUserId, actorName, targetType,
                    targetId, targetName, requestId, action, requesterUserId, requesterName,
                    comment, cascadeToolCount, createdAt);
        }
    }
}
