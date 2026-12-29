package com.veronicadavichi.mcprestbridge.it;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** A second subclass proves containers and the Spring test context are shared. */
class IntegrationFixtureReuseTest extends AbstractIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void secondTestClassReusesTheRunningServerAndContainers() {
        assertThat(port).isPositive();
        assertThat(context.getBean("mcpAsync")).isNotNull();
        given(http())
                .header("X-Trace-Id", "it-reuse-trace")
                .when()
                .get("/api/v1/route-that-does-not-exist")
                .then()
                .statusCode(404)
                .header("X-Trace-Id", "it-reuse-trace")
                .body("code", equalTo(40401));
    }
}
