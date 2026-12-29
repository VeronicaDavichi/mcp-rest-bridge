package com.veronicadavichi.mcprestbridge.infra.service;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;
import com.veronicadavichi.mcprestbridge.infra.util.ClockGuard;

/**
 * Verifies the wall clock against the guard's process-start baseline before
 * the web server starts. Runtime rollback is rejected by {@link ClockGuard#now()}.
 */
@Component
public class ClockStartupValidator implements InitializingBean {

    private final ClockGuard clockGuard;

    public ClockStartupValidator(ClockGuard clockGuard) {
        this.clockGuard = clockGuard;
    }

    @Override
    public void afterPropertiesSet() {
        clockGuard.verifyStartup();
    }
}
