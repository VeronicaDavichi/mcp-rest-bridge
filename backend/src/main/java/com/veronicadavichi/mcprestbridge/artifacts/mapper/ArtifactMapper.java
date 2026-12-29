package com.veronicadavichi.mcprestbridge.artifacts.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.veronicadavichi.mcprestbridge.artifacts.entity.ArtifactEntity;
import java.time.Instant;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ArtifactMapper extends BaseMapper<ArtifactEntity> {

    @Update("UPDATE mcp_artifact SET download_count = download_count + 1,"
            + " last_download_at = #{at}, updated_at = #{at} WHERE id = #{id}")
    int incrementDownload(@Param("id") long id, @Param("at") Instant at);
}
