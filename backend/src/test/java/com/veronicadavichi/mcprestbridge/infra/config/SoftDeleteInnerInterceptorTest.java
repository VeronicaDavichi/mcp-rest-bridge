package com.veronicadavichi.mcprestbridge.infra.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SoftDeleteInnerInterceptorTest {

    @Test
    void appendsQualifiedConditionToSelectUpdateAndDelete() {
        assertThat(SoftDeleteInnerInterceptor.rewrite(
                        "SELECT id, name FROM mcp_service WHERE name_norm = ?"))
                .contains("mcp_service.deleted_seq = 0");

        assertThat(SoftDeleteInnerInterceptor.rewrite(
                        "SELECT id FROM mcp_service s WHERE s.name_norm = ?"))
                .contains("s.deleted_seq = 0");

        assertThat(SoftDeleteInnerInterceptor.rewrite(
                        "UPDATE mcp_service SET deleted_seq = id WHERE id = ?"))
                .contains("mcp_service.deleted_seq = 0")
                .contains("SET deleted_seq = id");

        assertThat(SoftDeleteInnerInterceptor.rewrite("DELETE FROM mcp_tool WHERE id = ?"))
                .contains("mcp_tool.deleted_seq = 0");
    }

    @Test
    void doesNotDuplicateAnExistingDeletedSeqCondition() {
        String qualified = "SELECT * FROM mcp_service WHERE mcp_service.deleted_seq = 0";
        String unqualified = "SELECT * FROM mcp_service WHERE deleted_seq = 0";
        assertThat(SoftDeleteInnerInterceptor.rewrite(qualified)).isEqualTo(qualified);
        assertThat(SoftDeleteInnerInterceptor.rewrite(unqualified)).isEqualTo(unqualified);
    }

    @Test
    void ignoresNonSoftDeleteTablesAndInsert() {
        String configQuery = "SELECT * FROM mcp_config";
        String insert = "INSERT INTO mcp_service (id, tenant_id, name, name_norm, short_name, url_prefix, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        assertThat(SoftDeleteInnerInterceptor.rewrite(configQuery)).isEqualTo(configQuery);
        assertThat(SoftDeleteInnerInterceptor.rewrite(insert)).isEqualTo(insert);
    }

    @Test
    void addsConditionsForEachSoftDeleteTableInAJoin() {
        String rewritten = SoftDeleteInnerInterceptor.rewrite(
                "SELECT a.id FROM mcp_service a JOIN mcp_tool b ON a.id = b.service_id WHERE a.id = ?");
        assertThat(rewritten).contains("a.deleted_seq = 0").contains("b.deleted_seq = 0");
    }

    @Test
    void failsClosedWhenSqlCannotBeParsed() {
        assertThatThrownBy(() -> SoftDeleteInnerInterceptor.rewrite("SELECT FROM WHERE"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to parse SQL");
    }
}
