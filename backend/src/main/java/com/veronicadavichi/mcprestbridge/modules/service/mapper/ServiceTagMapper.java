package com.veronicadavichi.mcprestbridge.modules.service.mapper;

import com.veronicadavichi.mcprestbridge.modules.service.model.ServiceTagLink;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ServiceTagMapper {

    List<ServiceTagLink> selectLinksByServiceIds(@Param("serviceIds") List<Long> serviceIds);

    List<ServiceTagLink> selectLinksByTagIds(@Param("tagIds") List<Long> tagIds);

    int deleteByServiceId(@Param("serviceId") long serviceId);

    int deleteByTagId(@Param("tagId") long tagId);

    int deleteByServiceIdAndTagId(
            @Param("serviceId") long serviceId, @Param("tagId") long tagId);
}
