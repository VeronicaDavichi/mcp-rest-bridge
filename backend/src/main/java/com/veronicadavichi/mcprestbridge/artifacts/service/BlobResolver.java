package com.veronicadavichi.mcprestbridge.artifacts.service;

import com.veronicadavichi.mcprestbridge.mcp.runtime.ToolCallException;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import java.util.Base64;
import org.springframework.stereotype.Component;
import com.veronicadavichi.mcprestbridge.artifacts.dto.BlobFetchContext;
import com.veronicadavichi.mcprestbridge.artifacts.dto.FetchedBlob;
import com.veronicadavichi.mcprestbridge.artifacts.security.UrlBlobFetcher;

/**
 * BLOB input resolution shared by 007: strict standard base64 (optional
 * padding) with the artifact size cap, or a guarded URL download.
 */
@Component
public class BlobResolver {

    private static final long MB = 1024L * 1024L;
    private final ConfigService configService;
    private final UrlBlobFetcher urlBlobFetcher;

    public BlobResolver(ConfigService configService, UrlBlobFetcher urlBlobFetcher) {
        this.configService = configService;
        this.urlBlobFetcher = urlBlobFetcher;
    }

    public byte[] decodeBase64(String value, long tenantId) {
        if (value == null) {
            throw new ToolCallException("BLOB_BASE64 不是合法 base64");
        }
        long limit = configService.artifactSizeWarnMb(tenantId) * MB;
        if (value.length() > (limit * 4 / 3) + 8) {
            throw new ToolCallException("BLOB_BASE64 解码后超过大小上限");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException first) {
            int remainder = value.length() % 4;
            if (remainder == 0) {
                throw new ToolCallException("BLOB_BASE64 不是合法 base64");
            }
            try {
                bytes = Base64.getDecoder().decode(value + "=".repeat(4 - remainder));
            } catch (IllegalArgumentException second) {
                throw new ToolCallException("BLOB_BASE64 不是合法 base64");
            }
        }
        if (bytes.length > limit) {
            throw new ToolCallException("BLOB_BASE64 解码后超过大小上限");
        }
        return bytes;
    }

    public FetchedBlob fetchUrl(String value, BlobFetchContext context) {
        return urlBlobFetcher.fetch(value, context);
    }
}
