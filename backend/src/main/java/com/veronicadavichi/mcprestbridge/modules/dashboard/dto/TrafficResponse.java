package com.veronicadavichi.mcprestbridge.modules.dashboard.dto;

import java.time.Instant;
import java.util.List;

public record TrafficResponse(Instant from, Instant to, String granularity, List<TrafficPoint> points) {
}
