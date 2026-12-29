package com.veronicadavichi.mcprestbridge.common;

import java.util.ArrayList;
import java.util.List;

public record PageParams(int page, int pageSize) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 10;
    public static final int MAX_PAGE_SIZE = 100;

    public static PageParams of(Integer page, Integer pageSize) {
        int resolvedPage = page == null ? DEFAULT_PAGE : page;
        int resolvedPageSize = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        List<ValidationError> errors = new ArrayList<>();
        if (resolvedPage < 1) {
            errors.add(new ValidationError("page", "page must be at least 1"));
        }
        if (resolvedPageSize < 1 || resolvedPageSize > MAX_PAGE_SIZE) {
            errors.add(new ValidationError(
                    "pageSize", "pageSize must be between 1 and " + MAX_PAGE_SIZE));
        }
        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }
        return new PageParams(resolvedPage, resolvedPageSize);
    }

    public long offset() {
        return (long) (page - 1) * pageSize;
    }
}
