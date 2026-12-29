package com.mcpbridge.modules.dashboard.dto;

public record TrafficPoint(String bucketStart, long calls, long failures, long avgDurationMs) {
}
