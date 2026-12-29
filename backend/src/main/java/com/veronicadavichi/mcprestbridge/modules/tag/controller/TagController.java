package com.veronicadavichi.mcprestbridge.modules.tag.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Action;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Target;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagRenameRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagRenameResponse;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagUpdateRequest;
import com.veronicadavichi.mcprestbridge.modules.tag.dto.TagView;
import com.veronicadavichi.mcprestbridge.modules.tag.service.TagService;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tags")
public class TagController {

    private final TagService tagService;
    private final PermissionService permissionService;

    public TagController(TagService tagService, PermissionService permissionService) {
        this.tagService = tagService;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<List<TagView>> list() {
        return ApiResponse.success(tagService.list());
    }

    @PostMapping
    public ApiResponse<TagView> create(@RequestBody TagCreateRequest request) {
        requireWrite();
        return ApiResponse.success(tagService.create(request, AuthContext.require()));
    }

    @PutMapping("/{id}")
    public ApiResponse<TagView> update(
            @PathVariable String id, @RequestBody TagUpdateRequest request) {
        requireWrite();
        return ApiResponse.success(tagService.update(tagId(id), request, AuthContext.require()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @PathVariable String id, @RequestParam(required = false) Integer version) {
        requireWrite();
        tagService.delete(tagId(id), version, AuthContext.require());
        return ApiResponse.success(null);
    }

    @PostMapping("/rename")
    public ApiResponse<TagRenameResponse> rename(@RequestBody TagRenameRequest request) {
        requireWrite();
        return ApiResponse.success(tagService.rename(request, AuthContext.require()));
    }

    private static long tagId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "标签不存在");
    }

    private void requireWrite() {
        var actor = AuthContext.require();
        permissionService.require(actor, Action.RESOURCE_WRITE, new Target(actor.tenantId()));
    }
}
