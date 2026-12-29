package com.veronicadavichi.mcprestbridge.common;

import java.util.List;

public record PageResult<T>(List<T> list, long total, int page, int pageSize) {

    public PageResult {
        list = list == null ? List.of() : List.copyOf(list);
    }

    public static <T> PageResult<T> of(List<T> list, long total, PageParams params) {
        return new PageResult<>(list, total, params.page(), params.pageSize());
    }
}
