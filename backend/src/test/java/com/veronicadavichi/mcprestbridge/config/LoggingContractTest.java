package com.veronicadavichi.mcprestbridge.config;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 012 O10: traceId reaches log events; the logback pattern and root level are wired. */
class LoggingContractTest {

    @Test
    void logbackPatternIncludesTraceIdLevelAndMessageAndRootLevelIsEnvDriven() throws Exception {
        try (var in = getClass().getResourceAsStream("/logback-spring.xml")) {
            assertThat(in).isNotNull();
            String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(xml).contains("ch.qos.logback.core.ConsoleAppender");
            assertThat(xml).contains("%X{traceId:-}");
            assertThat(xml).contains("%-5level");
            assertThat(xml).contains("%msg");
        }
        try (var in = getClass().getResourceAsStream("/application.yml")) {
            assertThat(in).isNotNull();
            String yml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(yml).contains("root: ${MCP_LOG_LEVEL:INFO}");
        }
    }

    @Test
    void traceIdHeaderIsInMdcForLogEventsAndClearedAfterTheRequest() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger("mcp.logging.contract");
        ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            TraceIdFilter filter = new TraceIdFilter();
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/healthz");
            request.addHeader("X-Trace-Id", "trace-log-123");
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> logger.info("request-observed"));

            assertThat(response.getHeader("X-Trace-Id")).isEqualTo("trace-log-123");
            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.get(0);
            assertThat(event.getMDCPropertyMap()).containsEntry("traceId", "trace-log-123");
            assertThat(event.getFormattedMessage()).isEqualTo("request-observed");
            assertThat(TraceIdFilter.currentTraceId()).isNull();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
