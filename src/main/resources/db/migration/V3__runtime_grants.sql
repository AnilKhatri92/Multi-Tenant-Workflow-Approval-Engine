-- The deployment provisions this restricted role before Flyway runs.
GRANT USAGE ON SCHEMA public TO "${appRole}";
GRANT SELECT, INSERT ON tenants TO "${appRole}";
GRANT SELECT, INSERT, UPDATE ON users TO "${appRole}";
GRANT SELECT, INSERT ON roles TO "${appRole}";
GRANT SELECT, INSERT, DELETE ON user_roles TO "${appRole}";
GRANT SELECT, INSERT, UPDATE ON workflow_definitions, workflow_instances, approval_tasks TO "${appRole}";
GRANT SELECT, INSERT, UPDATE, DELETE ON workflow_steps TO "${appRole}";
GRANT SELECT, INSERT ON audit_logs TO "${appRole}";
