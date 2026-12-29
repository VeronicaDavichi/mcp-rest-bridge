package com.mcpbridge.infra;

import java.sql.Timestamp;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Management audit writes must join the business transaction and therefore
 * require an active transaction.
 */
@Service
public class AuditService {

    private final AuditLogMapper mapper;
    private final SnowflakeIdGenerator idGenerator;

    public AuditService(AuditLogMapper mapper, SnowflakeIdGenerator idGenerator) {
        this.mapper = mapper;
        this.idGenerator = idGenerator;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event) {
        if (!"CONSOLE".equals(event.getSource())) {
            throw new IllegalArgumentException("AuditService accepts CONSOLE events only");
        }
        long id = idGenerator.nextId();
        mapper.insert(event, id, AuditDetails.toJson(event.getDetail()),
                Timestamp.from(event.getCreatedAt()));
    }
}
