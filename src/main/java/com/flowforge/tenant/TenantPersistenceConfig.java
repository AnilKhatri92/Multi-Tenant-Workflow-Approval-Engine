package com.flowforge.tenant;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.Session;
import org.hibernate.cfg.MappingSettings;
import org.hibernate.type.format.jackson.JacksonJsonFormatMapper;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.TransactionDefinition;

/**
 * Configures persistence JSON mapping and installs tenant scoping at the JPA transaction boundary.
 */
@Configuration(proxyBeanMethods = false)
class TenantPersistenceConfig {
    @Bean
    HibernatePropertiesCustomizer jsonFormatMapper(ObjectMapper objectMapper) {
        return properties -> properties.put(MappingSettings.JSON_FORMAT_MAPPER,
                new JacksonJsonFormatMapper(objectMapper));
    }

    @Bean
    JpaTransactionManager transactionManager(EntityManagerFactory factory, DataSource dataSource) {
        JpaTransactionManager manager = new JpaTransactionManager(factory) {
            /**
             * Installs the tenant dialect after the transaction manager discovers the factory defaults.
             */
            @Override
            public void afterPropertiesSet() {
                super.afterPropertiesSet();
                // The factory's default dialect is discovered during initialization.
                setJpaDialect(new TenantHibernateDialect());
            }
        };
        manager.setDataSource(dataSource);
        return manager;
    }

    private static final class TenantHibernateDialect extends HibernateJpaDialect {
        /**
         * Starts the transaction, sets the tenant on its JDBC connection with a transaction-local
         * PostgreSQL setting, and enables the Hibernate filter before domain queries run.
         *
         * @param entityManager entity manager for the transaction
         * @param definition requested transaction attributes
         * @return Spring's cleanup data
         * @throws SQLException if transaction preparation fails with a SQL error
         * @throws NullPointerException if no tenant is bound
         */
        @Override
        public Object beginTransaction(EntityManager entityManager, TransactionDefinition definition)
                throws SQLException {
            UUID tenantId = TenantContext.requireTenantId();
            Object transactionData = super.beginTransaction(entityManager, definition);
            Session session = entityManager.unwrap(Session.class);
            session.doWork(connection -> {
                try (var statement = connection.prepareStatement(
                        "select pg_catalog.set_config('app.current_tenant_id', ?, true)")) {
                    statement.setString(1, tenantId.toString());
                    statement.execute();
                }
            });
            session.enableFilter(TenantScopedEntity.FILTER).setParameter("tenantId", tenantId);
            return transactionData;
        }
    }
}
