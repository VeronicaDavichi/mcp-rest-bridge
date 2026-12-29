package com.veronicadavichi.mcprestbridge.db;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ServiceTestMapper extends BaseMapper<ServiceTestEntity> {

    @Update("UPDATE mcp_service SET deleted_seq = id WHERE id = #{id}")
    int softDelete(@Param("id") long id);
}
