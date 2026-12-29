package com.veronicadavichi.mcprestbridge.infra.controller;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import com.veronicadavichi.mcprestbridge.infra.service.ReadinessService;

/**
 * 012 O6: public probe endpoints outside the management REST envelope. They
 * are intentionally outside {@code /api/v1/**}, so AuthFilter passes them
 * through without credentials (in dev and jwt modes alike).
 */
@RestController
public class HealthController {

    private final ReadinessService readinessService;

    public HealthController(ReadinessService readinessService) {
        this.readinessService = readinessService;
    }

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        return readinessService.health();
    }

    @GetMapping("/readyz")
    public ResponseEntity<Map<String, Object>> ready() {
        ReadinessService.CheckResult result = readinessService.check();
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("status", result.up() ? "UP" : "DOWN");
        body.put("checks", result.checks());
        return ResponseEntity.status(result.up() ? 200 : 503)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }
}
