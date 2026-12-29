package com.veronicadavichi.mcprestbridge.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PageParamsTest {

    @Test
    void appliesDefaultsAndComputesOffset() {
        PageParams params = PageParams.of(null, null);
        assertThat(params.page()).isEqualTo(1);
        assertThat(params.pageSize()).isEqualTo(10);
        assertThat(params.offset()).isZero();

        PageParams second = PageParams.of(3, 25);
        assertThat(second.offset()).isEqualTo(50);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectsInvalidPageAndPageSizeWithSortedFieldErrors() {
        assertThatThrownBy(() -> PageParams.of(0, 101))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
                    List<ValidationError> errors = (List<ValidationError>) ((Map<String, Object>) biz.data())
                            .get("errors");
                    assertThat(errors).extracting(ValidationError::field).containsExactly("page", "pageSize");
                    assertThat(errors).allMatch(error -> error.message() != null && !error.message().isBlank());
                });
    }
}
