package com.veronicadavichi.mcprestbridge.modules.tag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.modules.tag.entity.TagEntity;
import java.sql.Timestamp;
import org.apache.ibatis.annotations.Param;

public interface TagMapper extends BaseMapper<TagEntity> {

    int softDeleteById(
            @Param("id") long id,
            @Param("version") int version,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);

    int softDeleteWithoutVersion(
            @Param("id") long id,
            @Param("now") Timestamp now,
            @Param("userId") Long userId);
}
