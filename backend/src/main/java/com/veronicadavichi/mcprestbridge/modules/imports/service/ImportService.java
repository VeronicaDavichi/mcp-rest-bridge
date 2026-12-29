package com.veronicadavichi.mcprestbridge.modules.imports.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxImportRequest;
import com.veronicadavichi.mcprestbridge.modules.apifox.service.ApifoxService;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportCandidate;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportCommitRequest;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportCommitResponse;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportFailedItem;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportOverride;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ImportUploadResponse;
import com.veronicadavichi.mcprestbridge.modules.imports.dto.ParsedImport;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.modules.imports.entity.ImportSessionEntity;
import com.veronicadavichi.mcprestbridge.modules.imports.mapper.ImportSessionMapper;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.entity.ToolEntity;
import com.veronicadavichi.mcprestbridge.modules.tool.mapper.ToolMapper;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolService;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolValidator;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolValidator.ValidatedTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;

@Service
public class ImportService {

    public static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    public static final Duration SESSION_TTL = Duration.ofMinutes(30);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_.-]{1,128}$");

    private final ImportSessionMapper sessionMapper;
    private final ImportParser parser;
    private final ToolMapper toolMapper;
    private final ToolService toolService;
    private final ToolValidator toolValidator;
    private final ServiceMapper serviceMapper;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final StartupGuard startupGuard;
    private final ConfigService configService;
    private final ApifoxService apifoxService;
    private final Clock clock;

    public ImportService(
            ImportSessionMapper sessionMapper,
            ImportParser parser,
            ToolMapper toolMapper,
            ToolService toolService,
            ToolValidator toolValidator,
            ServiceMapper serviceMapper,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            StartupGuard startupGuard,
            ConfigService configService,
            ApifoxService apifoxService,
            Clock clock) {
        this.sessionMapper = sessionMapper;
        this.parser = parser;
        this.toolMapper = toolMapper;
        this.toolService = toolService;
        this.toolValidator = toolValidator;
        this.serviceMapper = serviceMapper;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.startupGuard = startupGuard;
        this.configService = configService;
        this.apifoxService = apifoxService;
        this.clock = clock;
    }

    @Transactional
    public ImportUploadResponse upload(long serviceId, MultipartFile file, Principal actor) {
        requireService(serviceId);
        if (file == null || file.isEmpty()) {
            throw validation("file", "文件不能为空");
        }
        String fileName = originalFileName(file);
        if (fileName.length() > 255) {
            throw validation("file", "文件名不能超过 255 个字符");
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (!(lower.endsWith(".json") || lower.endsWith(".yaml") || lower.endsWith(".yml"))) {
            throw validation("file", "文件扩展名仅支持 .json/.yaml/.yml");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read uploaded file", ex);
        }
        int maxMb = configService.importMaxFileMb(actor.tenantId());
        if (bytes.length > maxMb * 1024L * 1024L) {
            throw validation("file", "文件超过 " + maxMb + "MB");
        }
        long importId = idGenerator.nextId();
        Path root = startupGuard.properties().storageLocalRoot();
        Path filePath = root.resolve("imports")
                .resolve(String.valueOf(actor.tenantId()))
                .resolve(String.valueOf(importId))
                .resolve(fileName);
        try {
            Files.createDirectories(filePath.getParent());
            Files.write(filePath, bytes);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to store import file", ex);
        }
        ParsedImport parsed;
        try {
            parsed = parser.parse(bytes, serviceId);
        } finally {
            deleteQuietly(filePath);
        }
        Map<String, Object> auditDetail = Map.of(
                "count", parsed.candidates().size(),
                "warningCount", parsed.warnings().size());
        return persistSession(
                importId, serviceId, fileName, bytes, filePath.toString(), parsed, actor, auditDetail);
    }

    @Transactional
    public ImportUploadResponse importFromApifox(
            long serviceId, ApifoxImportRequest request, String requestToken, Principal actor) {
        requireService(serviceId);
        if (request == null) {
            throw validation("body", "请求体不能为空");
        }
        int maxFileMb = configService.importMaxFileMb(actor.tenantId());
        ApifoxService.ApifoxExport export = apifoxService.exportModule(
                request.projectId(), request.moduleId(), request.branchId(), requestToken, maxFileMb);
        ParsedImport parsed = parser.parse(export.bytes(), serviceId);
        if (parsed.candidates().isEmpty()) {
            throw validation("moduleId", "该 Apifox 模块没有可导入的 HTTP 接口");
        }
        long importId = idGenerator.nextId();
        String fileName = apifoxFileName(export);
        String filePath = apifoxVirtualPath(export);
        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("source", "APIFOX");
        auditDetail.put("apifoxProjectId", export.projectId());
        auditDetail.put("apifoxModuleId", export.moduleId());
        if (export.branchId() != null) {
            auditDetail.put("apifoxBranchId", export.branchId());
        }
        auditDetail.put("count", parsed.candidates().size());
        auditDetail.put("warningCount", parsed.warnings().size());
        return persistSession(
                importId, serviceId, fileName, export.bytes(), filePath, parsed, actor, auditDetail);
    }

    private ImportUploadResponse persistSession(
            long importId,
            long serviceId,
            String fileName,
            byte[] bytes,
            String filePath,
            ParsedImport parsed,
            Principal actor,
            Map<String, Object> auditDetail) {
        String sha256 = sha256(bytes);
        boolean duplicateFile = sessionMapper.selectCount(new QueryWrapper<ImportSessionEntity>()
                .eq("service_id", serviceId)
                .eq("file_sha256", sha256)
                .eq("status", "COMMITTED")) > 0;
        Instant now = clock.instant();
        Instant expiresAt = now.plus(SESSION_TTL);
        ImportSessionEntity session = new ImportSessionEntity();
        session.setId(importId);
        session.setServiceId(serviceId);
        session.setStatus("PARSED");
        session.setFileName(fileName);
        session.setFileSize((long) bytes.length);
        session.setFileSha256(sha256);
        session.setFilePath(filePath);
        session.setParsedJson(JSON.writeValueAsString(parsed));
        session.setItemTotal(parsed.candidates().size());
        session.setWarningCount(parsed.warnings().size());
        session.setExpiresAt(expiresAt);
        session.setCommittedAt(null);
        session.setCreatedAt(now);
        session.setCreatedBy(actor.userId());
        session.setUpdatedAt(now);
        session.setUpdatedBy(actor.userId());
        session.setVersion(0);
        sessionMapper.insertSession(session, actor.tenantId());
        audit(actor, "IMPORT_UPLOAD", importId, auditDetail);
        return new ImportUploadResponse(
                importId, serviceId, fileName, bytes.length, parsed.candidates().size(),
                parsed.warnings().size(), expiresAt, sha256, duplicateFile, parsed.candidates());
    }

    private static String apifoxFileName(ApifoxService.ApifoxExport export) {
        return "apifox-" + export.projectId() + "-" + export.moduleId()
                + (export.branchId() == null ? "" : "-b" + export.branchId()) + ".json";
    }

    private static String apifoxVirtualPath(ApifoxService.ApifoxExport export) {
        return "apifox://projects/" + export.projectId() + "/modules/" + export.moduleId()
                + (export.branchId() == null ? "" : "/branches/" + export.branchId());
    }

    @Transactional
    public ImportCommitResponse commit(
            long serviceId, long importId, ImportCommitRequest request, Principal actor) {
        ImportSessionEntity session = requireSession(importId, serviceId);
        Instant now = clock.instant();
        if ("COMMITTED".equals(session.getStatus())) {
            return replay(session);
        }
        ensureCommittable(session, now);
        ParsedImport parsed = parseSession(session);
        CommitPlan plan = plan(parsed, request, serviceId, now);

        int cas = sessionMapper.markCommitted(
                importId, serviceId, actor.tenantId(), Timestamp.from(now));
        if (cas == 0) {
            ImportSessionEntity fresh = requireSession(importId, serviceId);
            if ("COMMITTED".equals(fresh.getStatus())) {
                return replay(fresh);
            }
            ensureCommittable(fresh, now);
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "导入会话不可提交");
        }

        int imported = 0;
        int overwritten = 0;
        for (PlannedWrite write : plan.writes()) {
            if (write.existingId() == null) {
                toolService.create(write.input(), actor);
            } else {
                toolService.update(write.existingId(), write.input(), actor);
                overwritten++;
            }
            imported++;
        }
        ImportCommitResponse response = new ImportCommitResponse(
                importId, "COMMITTED", plan.total(), imported, overwritten,
                plan.failedItems().size(), plan.failedItems(), now);
        ParsedImport updated = new ParsedImport(
                parsed.fileFormat(), parsed.specVersion(), parsed.candidates(),
                parsed.definitions(), parsed.warnings(), response);
        if (sessionMapper.updateCommitResult(
                importId, actor.tenantId(), JSON.writeValueAsString(updated)) == 0) {
            throw new IllegalStateException("Unable to persist import commit result");
        }
        audit(actor, "IMPORT_COMMIT", importId, Map.of(
                "total", response.total(),
                "imported", response.imported(),
                "overwritten", response.overwritten(),
                "failed", response.failed()));
        return response;
    }

    @Transactional
    public void cancel(long serviceId, long importId) {
        ImportSessionEntity session = requireSession(importId, serviceId);
        if ("COMMITTED".equals(session.getStatus())) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "已提交的导入会话不可放弃");
        }
        if ("CANCELLED".equals(session.getStatus()) || "EXPIRED".equals(session.getStatus())) {
            return;
        }
        Instant now = clock.instant();
        int rows = sessionMapper.markCancelled(
                importId, serviceId, tenantOf(session), Timestamp.from(now));
        if (rows == 0) {
            ImportSessionEntity fresh = requireSession(importId, serviceId);
            if ("COMMITTED".equals(fresh.getStatus())) {
                throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "已提交的导入会话不可放弃");
            }
        }
    }

    private record PlannedWrite(Long existingId, ToolInput input) {
    }

    private record CommitPlan(
            int total, List<PlannedWrite> writes, List<ImportFailedItem> failedItems) {
    }

    private CommitPlan plan(
            ParsedImport parsed, ImportCommitRequest request, long serviceId, Instant now) {
        Set<String> candidateIds = new LinkedHashSet<>();
        for (ImportCandidate candidate : parsed.candidates()) {
            candidateIds.add(candidate.candidateId());
        }
        List<ValidationError> errors = new ArrayList<>();
        Set<String> deselected = new LinkedHashSet<>();
        if (request != null && request.deselected() != null) {
            for (String raw : request.deselected()) {
                if (raw == null || !candidateIds.contains(raw)) {
                    errors.add(new ValidationError("deselected", "未知 candidateId: " + raw));
                } else {
                    deselected.add(raw);
                }
            }
        }
        Map<String, ImportOverride> overrides = new LinkedHashMap<>();
        if (request != null && request.overrides() != null) {
            for (int i = 0; i < request.overrides().size(); i++) {
                ImportOverride override = request.overrides().get(i);
                String prefix = "overrides[" + i + "]";
                if (override == null) {
                    errors.add(new ValidationError(prefix, "override 不能为空"));
                    continue;
                }
                if (override.candidateId() == null || !candidateIds.contains(override.candidateId())) {
                    errors.add(new ValidationError(prefix + ".candidateId", "未知 candidateId"));
                    continue;
                }
                if (override.name() != null
                        && !TOOL_NAME.matcher(override.name().trim()).matches()) {
                    errors.add(new ValidationError(prefix + ".name", "name 非法"));
                }
                if (override.mcpPath() != null && !validPath(override.mcpPath())) {
                    errors.add(new ValidationError(prefix + ".mcpPath", "mcpPath 非法"));
                }
                if (override.mcpType() != null && !"TOOL".equals(override.mcpType())) {
                    errors.add(new ValidationError(prefix + ".mcpType", "mcpType 仅支持 TOOL"));
                }
                overrides.put(override.candidateId(), override);
            }
        }
        if (!errors.isEmpty()) {
            throw new BizException(
                    ErrorCode.VALIDATION_ERROR,
                    ErrorCode.VALIDATION_ERROR.defaultMessage(),
                    ValidationErrors.data(errors));
        }

        List<PlannedWrite> writes = new ArrayList<>();
        List<ImportFailedItem> failed = new ArrayList<>();
        Set<String> claimedNames = new HashSet<>();
        int active = 0;
        for (ImportCandidate candidate : parsed.candidates()) {
            if (deselected.contains(candidate.candidateId())) {
                continue;
            }
            active++;
            ToolInput base = parsed.definitions().get(candidate.candidateId());
            ImportOverride override = overrides.get(candidate.candidateId());
            String finalName = override != null && override.name() != null
                    ? override.name().trim() : candidate.name();
            String finalPath = override != null && override.mcpPath() != null
                    ? override.mcpPath().trim() : candidate.mcpPath();
            String nameNorm = TextNormalizer.normalize(finalName);
            if (base == null) {
                failed.add(new ImportFailedItem(
                        candidate.candidateId(), finalName, ErrorCode.INTERNAL_ERROR.code(), "候选定义缺失"));
                continue;
            }
            if (!claimedNames.add(nameNorm)) {
                failed.add(new ImportFailedItem(
                        candidate.candidateId(), finalName, ErrorCode.DUPLICATE.code(), "候选最终名称重复"));
                continue;
            }
            ToolEntity existing = toolMapper.selectOne(new QueryWrapper<ToolEntity>()
                    .eq("name_norm", nameNorm));
            if (existing != null && !existing.getServiceId().equals(serviceId)) {
                failed.add(new ImportFailedItem(
                        candidate.candidateId(), finalName, ErrorCode.DUPLICATE.code(),
                        "工具名已存在于其他服务"));
                continue;
            }
            Integer version = existing == null ? null : existing.getVersion();
            ToolInput input = new ToolInput(
                    finalName, base.description(), base.httpMethod(), String.valueOf(serviceId),
                    base.originPath(), finalPath, base.request(), base.response(), version);
            try {
                ValidatedTool validated = toolValidator.validate(
                        input, existing == null ? null : existing.getId(),
                        existing == null ? null : existing.getRequestJson());
                if (existing == null) {
                    writes.add(new PlannedWrite(null, input));
                } else {
                    writes.add(new PlannedWrite(existing.getId(), input));
                }
            } catch (BizException ex) {
                failed.add(new ImportFailedItem(
                        candidate.candidateId(), finalName, ex.errorCode().code(), ex.getMessage()));
            }
        }
        return new CommitPlan(active, List.copyOf(writes), List.copyOf(failed));
    }

    private void ensureCommittable(ImportSessionEntity session, Instant now) {
        if ("CANCELLED".equals(session.getStatus()) || "EXPIRED".equals(session.getStatus())) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "导入会话不可提交");
        }
        if (!"PARSED".equals(session.getStatus())) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "导入会话不可提交");
        }
        if (session.getExpiresAt() == null || !session.getExpiresAt().isAfter(now)) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "导入会话已过期");
        }
    }

    private ImportCommitResponse replay(ImportSessionEntity session) {
        ParsedImport parsed = parseSession(session);
        if (parsed.commitResult() == null) {
            throw new IllegalStateException("Committed import session has no commitResult");
        }
        return parsed.commitResult();
    }

    private ParsedImport parseSession(ImportSessionEntity session) {
        try {
            return JSON.readValue(session.getParsedJson(), ParsedImport.class);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Stored import session JSON is invalid", ex);
        }
    }

    private ImportSessionEntity requireSession(long importId, long serviceId) {
        ImportSessionEntity session = sessionMapper.selectById(importId);
        if (session == null || !session.getServiceId().equals(serviceId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "导入会话不存在");
        }
        return session;
    }

    private ServiceEntity requireService(long serviceId) {
        ServiceEntity service = serviceMapper.selectById(serviceId);
        if (service == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "服务不存在");
        }
        return service;
    }

    private static boolean validPath(String raw) {
        String path = raw == null ? null : raw.trim();
        return path != null && path.length() <= 1000 && path.startsWith("/")
                && path.indexOf('?') < 0 && path.indexOf('#') < 0
                && path.codePoints().noneMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp));
    }

    private static String originalFileName(MultipartFile file) {
        String raw = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String name = slash >= 0 ? raw.substring(slash + 1) : raw;
        if (name.isBlank() || ".".equals(name) || "..".equals(name)) {
            throw validation("file", "文件名非法");
        }
        return name;
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
            Path parent = file.getParent();
            if (parent != null) {
                Files.deleteIfExists(parent);
                Path grand = parent.getParent();
                if (grand != null) {
                    Files.deleteIfExists(grand);
                }
            }
        } catch (IOException ignored) {
            // Best-effort cleanup; parse has already produced its result.
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void audit(
            Principal actor, String action, long importId, Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("IMPORT")
                .targetId(importId)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private long tenantOf(ImportSessionEntity session) {
        // Sessions are tenant-scoped; the authenticated actor is the source of truth for writes.
        return TenantContext.requireTenantId();
    }

    private static BizException validation(String field, String message) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                message,
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }
}
