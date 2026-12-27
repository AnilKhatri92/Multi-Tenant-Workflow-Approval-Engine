package com.flowforge.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowforge.tenant.TenantContext;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class NotificationOutbox {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    NotificationOutbox(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(TaskNotification event) {
        jdbc.update("""
                insert into notification_outbox (tenant_id, task_id, event_type, payload)
                values (?, ?, ?, cast(? as jsonb))
                """, TenantContext.requireTenantId(), event.taskId(), event.type().name(),
                json.valueToTree(event).toString());
    }
}
