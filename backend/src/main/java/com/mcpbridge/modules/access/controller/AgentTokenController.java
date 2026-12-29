package com.mcpbridge.modules.access.controller;

import com.mcpbridge.auth.AuthContext;
import com.mcpbridge.common.ApiResponse;
import com.mcpbridge.common.BizException;
import com.mcpbridge.common.ErrorCode;
import com.mcpbridge.common.PageParams;
import com.mcpbridge.common.PageResult;
import com.mcpbridge.modules.access.dto.AgentTokenCreateRequest;
import com.mcpbridge.modules.access.dto.AgentTokenCreatedResponse;
import com.mcpbridge.modules.access.dto.AgentTokenStatusRequest;
import com.mcpbridge.modules.access.dto.AgentTokenStatusResult;
import com.mcpbridge.modules.access.dto.AgentTokenView;
import com.mcpbridge.modules.access.service.AgentTokenService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/access/agent-tokens")
public class AgentTokenController {

    private final AgentTokenService agentTokenService;

    public AgentTokenController(AgentTokenService agentTokenService) {
        this.agentTokenService = agentTokenService;
    }

    @GetMapping
    public ApiResponse<PageResult<AgentTokenView>> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(agentTokenService.list(
                PageParams.of(page, pageSize), AuthContext.require()));
    }

    @PostMapping
    public ApiResponse<AgentTokenCreatedResponse> create(@RequestBody AgentTokenCreateRequest request) {
        return ApiResponse.success(agentTokenService.create(request, AuthContext.require()));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<AgentTokenStatusResult> status(
            @PathVariable String id, @RequestBody AgentTokenStatusRequest request) {
        return ApiResponse.success(agentTokenService.setStatus(
                tokenId(id), request == null ? null : request.status(), AuthContext.require()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable String id) {
        agentTokenService.delete(tokenId(id), AuthContext.require());
        return ApiResponse.success(null);
    }

    private static long tokenId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "agent token 不存在");
    }
}
