package com.flowforge;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureObservability
class FlowForgeIntegrationTest {
    private static final String INSTANCES = "/api/v1/instances";
    private static final String WORKFLOWS = "/api/v1/workflows";
    private static final String TASKS = "/api/v1/tasks";
    private static final String PASSWORD = "integration-test-password";
    private static final String ADMIN_EMAIL = "admin@example.test";

    private static PostgreSQLContainer<?> postgres;
    private static GenericContainer<?> redisContainer;
    private static String jdbcUrl;
    private static String owner;
    private static String ownerPassword;

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private ObjectMapper json;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        String external = System.getProperty("flowforge.it.jdbc-url");
        String appPassword = "test-app";
        String migrationPassword = "test-migrator";
        String redisHost = "localhost";
        int redisPort;
        if (external == null) {
            postgres = new PostgreSQLContainer<>("postgres:16");
            postgres.withDatabaseName("flowforge_test").withInitScript("db/test-init.sql");
            redisContainer = new GenericContainer<>("redis:7");
            redisContainer.withExposedPorts(6379);
            postgres.start();
            redisContainer.start();
            jdbcUrl = postgres.getJdbcUrl();
            owner = postgres.getUsername();
            ownerPassword = postgres.getPassword();
            redisHost = redisContainer.getHost();
            redisPort = redisContainer.getMappedPort(6379);
        } else {
            jdbcUrl = external;
            owner = System.getProperty("flowforge.it.owner", "postgres");
            ownerPassword = System.getProperty("flowforge.it.owner-password", "");
            appPassword = System.getProperty("flowforge.it.app-password", appPassword);
            migrationPassword = System.getProperty("flowforge.it.migration-password", migrationPassword);
            redisPort = Integer.getInteger("flowforge.it.redis-port", 6379);
        }
        bind(registry, "spring.datasource.url", jdbcUrl);
        bind(registry, "spring.datasource.username", "flowforge_app");
        bind(registry, "spring.datasource.password", appPassword);
        bind(registry, "spring.flyway.url", jdbcUrl);
        bind(registry, "spring.flyway.user", "flowforge_migrator");
        bind(registry, "spring.flyway.password", migrationPassword);
        bind(registry, "spring.data.redis.host", redisHost);
        bind(registry, "spring.data.redis.port", redisPort);
        bind(registry, "spring.data.redis.database", Integer.getInteger("flowforge.it.redis-database", 0));
    }

    private static void bind(DynamicPropertyRegistry registry, String key, Object value) {
        registry.add(key, () -> value);
    }

    @AfterAll
    static void stopContainers() {
        if (redisContainer != null) {
            redisContainer.close();
        }
        if (postgres != null) {
            postgres.close();
        }
    }

    @Test
    void tenantCannotReadOrActOnAnotherTenantsGuessedIds() throws Exception {
        Tenant first = tenant();
        Tenant second = tenant();
        UUID instance = create(first, 50_001);
        UUID task = id(submit(first, instance));
        assertThat(call(HttpMethod.GET, INSTANCES + "/" + instance, second.employee(), null, null)
                .getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, TASKS + "/" + task, second.approver(), null, null)
                .getStatusCode().value()).isEqualTo(404);

        var forbidden = call(HttpMethod.POST, TASKS + "/" + task + "/action", second.approver(), key(), approval());
        assertThat(forbidden.getStatusCode().value()).isEqualTo(404);
        assertThat(problem(forbidden).path("traceId").asText()).isNotBlank();
        assertThat(ok(call(HttpMethod.GET, TASKS + "/" + task, first.approver(), null, null), 200)
                .at("/task/status").asText()).isEqualTo("PENDING");
    }

    @Test
    void concurrentApprovalsHaveExactlyOneWinner() throws Exception {
        Tenant tenant = tenant();
        UUID instance = create(tenant, 50_001);
        UUID task = id(submit(tenant, instance));
        String route = TASKS + "/" + task + "/action";
        var responses = concurrent(
                () -> call(HttpMethod.POST, route, tenant.approver(), key(), approval()),
                () -> call(HttpMethod.POST, route, tenant.approver(), key(), approval()));

        assertThat(responses.stream().map(response -> response.getStatusCode().value()))
                .containsExactlyInAnyOrder(200, 409);
        JsonNode history = history(tenant, instance);
        assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(0).path("status").asText()).isEqualTo("APPROVED");
        assertThat(history.get(1).path("status").asText()).isEqualTo("PENDING");
    }

    @Test
    void retriesReplayTheExactCommittedResponseEvenAfterRedisEviction() throws Exception {
        Tenant tenant = tenant();
        String idempotencyKey = key();
        Map<String, Object> input = Map.of("workflowDefinitionId", tenant.workflow(), "payload", Map.of("amount", 1));
        var responses = concurrent(
                () -> call(HttpMethod.POST, INSTANCES, tenant.employee(), idempotencyKey, input),
                () -> call(HttpMethod.POST, INSTANCES, tenant.employee(), idempotencyKey, input));
        var first = responses.getFirst();
        ok(first, 201);
        sameResponse(first, responses.getLast());

        String cacheKey;
        try (var connection = DriverManager.getConnection(jdbcUrl, owner, ownerPassword);
             var query = connection.prepareStatement("select operation_key from idempotency_receipts where tenant_id = ?")) {
            query.setObject(1, tenant.id());
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                cacheKey = "flowforge:idempotency:v1:" + rows.getString(1);
                assertThat(rows.next()).isFalse();
            }
        }
        sameResponse(first, call(HttpMethod.POST, INSTANCES, tenant.employee(), idempotencyKey, input));
        assertThat(redis.getExpire(cacheKey, TimeUnit.SECONDS)).isBetween(82_800L, 86_400L);
        assertThat(redis.delete(cacheKey)).isTrue();
        sameResponse(first, call(HttpMethod.POST, INSTANCES, tenant.employee(), idempotencyKey, input));

        var mismatch = call(HttpMethod.POST, INSTANCES, tenant.employee(), idempotencyKey,
                Map.of("workflowDefinitionId", tenant.workflow(), "payload", Map.of("amount", 2)));
        assertThat(mismatch.getStatusCode().value()).isEqualTo(409);
        assertThat(ok(call(HttpMethod.GET, INSTANCES, tenant.employee(), null, null), 200)
                .path("totalElements").asInt()).isEqualTo(1);
    }

    @Test
    void taskRetriesDoNotResolveOrAssignTwice() throws Exception {
        Tenant tenant = tenant();
        UUID instance = create(tenant, 50_001);
        UUID task = id(submit(tenant, instance));
        String idempotencyKey = key();
        String route = TASKS + "/" + task + "/action";
        var first = call(HttpMethod.POST, route, tenant.approver(), idempotencyKey, approval());
        ok(first, 200);
        sameResponse(first, call(HttpMethod.POST, route, tenant.approver(), idempotencyKey, approval()));
        assertThat(history(tenant, instance).size()).isEqualTo(2);
    }

    @Test
    void routingSkipsAtTheThresholdAndAssignsAboveIt() throws Exception {
        Tenant tenant = tenant();
        UUID atThreshold = create(tenant, 50_000);
        UUID above = create(tenant, 50_001);
        approve(tenant, id(submit(tenant, atThreshold)));
        approve(tenant, id(submit(tenant, above)));

        assertThat(history(tenant, atThreshold).get(1).path("status").asText()).isEqualTo("SKIPPED");
        assertThat(history(tenant, above).get(1).path("status").asText()).isEqualTo("PENDING");
        assertThat(ok(call(HttpMethod.GET, INSTANCES + "/" + atThreshold, tenant.employee(), null, null), 200)
                .path("status").asText()).isEqualTo("APPROVED");
    }

    @Test
    void publishingAndVersioningEvictPublishedSnapshots() throws Exception {
        Tenant tenant = tenant();
        String sourcePath = WORKFLOWS + "/" + tenant.workflow();
        String snapshot = "flowforge:published:v1:" + tenant.id() + ":" + tenant.workflow();
        ok(call(HttpMethod.GET, sourcePath, tenant.admin(), null, null), 200);
        assertThat(redis.hasKey(snapshot)).isTrue();

        UUID version = id(ok(call(HttpMethod.POST, sourcePath + "/versions", tenant.admin(), null, null), 201));
        assertThat(redis.hasKey(snapshot)).isFalse();
        ok(call(HttpMethod.GET, sourcePath, tenant.admin(), null, null), 200);
        assertThat(redis.hasKey(snapshot)).isTrue();
        ok(call(HttpMethod.POST, WORKFLOWS + "/" + version + "/publish", tenant.admin(), null, null), 200);
        assertThat(redis.hasKey(snapshot)).isFalse();
        assertThat(ok(call(HttpMethod.GET, sourcePath, tenant.admin(), null, null), 200)
                .path("status").asText()).isEqualTo("ARCHIVED");
        assertThat(redis.hasKey(snapshot)).isFalse();
    }

    @Test
    void userAdministrationIsTenantScopedAndRetainsAnAdministrator() throws Exception {
        Tenant first = tenant();
        Tenant second = tenant();
        String users = "/api/v1/users";
        UUID employee = provision(first.admin(), "another@example.test", "EMPLOYEE");
        assertThat(call(HttpMethod.GET, users + "/" + employee, second.admin(), null, null)
                .getStatusCode().value()).isEqualTo(404);
        assertThat(call(HttpMethod.GET, users, first.employee(), null, null)
                .getStatusCode().value()).isEqualTo(403);
        JsonNode ownUsers = ok(call(HttpMethod.GET, users, first.admin(), null, null), 200);
        assertThat(ownUsers.size()).isEqualTo(4);
        UUID admin = id(ownUsers.get(0));
        assertThat(call(HttpMethod.PUT, users + "/" + admin, first.admin(), null,
                Map.of("displayName", "Admin", "enabled", false, "roles", List.of("TENANT_ADMIN")))
                .getStatusCode().value()).isEqualTo(409);
        ok(call(HttpMethod.PUT, users + "/" + employee, first.admin(), null,
                Map.of("displayName", "Disabled user", "enabled", false, "roles", List.of("EMPLOYEE"))), 200);
        assertThat(call(HttpMethod.POST, "/api/v1/auth/login", null, null,
                Map.of("tenantId", first.id(), "email", "another@example.test", "password", PASSWORD))
                .getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void errorsAndHealthHaveTheExpectedContracts() throws Exception {
        Tenant tenant = tenant();
        var absent = call(HttpMethod.POST, INSTANCES, tenant.employee(), null, Map.of());
        assertThat(absent.getStatusCode().value()).isEqualTo(400);
        assertThat(problem(absent).path("detail").asText()).contains("Idempotency-Key");

        var invalid = call(HttpMethod.POST, INSTANCES, tenant.employee(), key(), Map.of());
        assertThat(invalid.getStatusCode().value()).isEqualTo(400);
        assertThat(problem(invalid).path("errors").has("workflowDefinitionId")).isTrue();
        var unauthorized = call(HttpMethod.GET, INSTANCES, null, null, null);
        assertThat(unauthorized.getStatusCode().value()).isEqualTo(401);
        assertThat(unauthorized.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
        assertThat(problem(unauthorized).path("instance").asText()).isEqualTo(INSTANCES);

        assertThat(ok(call(HttpMethod.GET, "/actuator/health/readiness", null, null, null), 200)
                .path("status").asText()).isEqualTo("UP");
        ok(call(HttpMethod.GET, "/actuator/health/liveness", null, null, null), 200);
        assertThat(call(HttpMethod.GET, "/actuator/prometheus", tenant.admin(), null, null).getStatusCode().value())
                .isEqualTo(200);
    }

    private Tenant tenant() throws Exception {
        JsonNode owner = ok(call(HttpMethod.POST, "/api/v1/auth/register", null, null,
                Map.of("slug", "test-" + key(), "tenantName", "Test tenant", "displayName", "Admin",
                        "email", ADMIN_EMAIL, "password", PASSWORD)), 201);
        UUID tenantId = UUID.fromString(owner.path("tenantId").asText());
        String admin = owner.path("accessToken").asText();
        provision(admin, "employee@example.test", "EMPLOYEE");
        UUID approverId = provision(admin, "approver@example.test", "APPROVER");

        List<Map<String, Object>> steps = List.of(
                Map.of("stepOrder", 1, "name", "Manager", "approverId", approverId, "slaHours", 24),
                Map.of("stepOrder", 2, "name", "Finance", "approverId", approverId,
                        "condition", Map.of("field", "amount", "operator", "GT", "value", 50_000)));
        UUID workflow = id(ok(call(HttpMethod.POST, WORKFLOWS, admin, null,
                Map.of("workflowKey", "expense", "draft", Map.of("name", "Expense", "steps", steps))), 201));
        ok(call(HttpMethod.POST, WORKFLOWS + "/" + workflow + "/publish", admin, null, null), 200);
        return new Tenant(tenantId, admin, login(tenantId, "employee@example.test"),
                login(tenantId, "approver@example.test"), workflow);
    }

    private UUID provision(String admin, String email, String role) throws Exception {
        return id(ok(call(HttpMethod.POST, "/api/v1/users", admin, null,
                Map.of("email", email, "password", PASSWORD, "displayName", role, "roles", List.of(role))), 201));
    }

    private String login(UUID tenant, String email) throws Exception {
        return ok(call(HttpMethod.POST, "/api/v1/auth/login", null, null,
                Map.of("tenantId", tenant, "email", email, "password", PASSWORD)), 200).path("accessToken").asText();
    }

    private UUID create(Tenant tenant, int amount) throws Exception {
        return id(ok(call(HttpMethod.POST, INSTANCES, tenant.employee(), key(),
                Map.of("workflowDefinitionId", tenant.workflow(), "payload", Map.of("amount", amount))), 201));
    }

    private JsonNode submit(Tenant tenant, UUID instance) throws Exception {
        ok(call(HttpMethod.POST, INSTANCES + "/" + instance + "/submit", tenant.employee(), null, null), 200);
        return history(tenant, instance).get(0);
    }

    private JsonNode history(Tenant tenant, UUID instance) throws Exception {
        return ok(call(HttpMethod.GET, INSTANCES + "/" + instance + "/tasks", tenant.employee(), null, null), 200);
    }

    private void approve(Tenant tenant, UUID task) throws Exception {
        ok(call(HttpMethod.POST, TASKS + "/" + task + "/action", tenant.approver(), key(), approval()), 200);
    }

    private Map<String, Object> approval() {
        return Map.of("action", "APPROVE", "version", 0);
    }

    private ResponseEntity<byte[]> call(HttpMethod method, String path, String token, String key, Object body) {
        var headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        return http.exchange(path, method, new HttpEntity<>(body, headers), byte[].class);
    }

    private JsonNode ok(ResponseEntity<byte[]> response, int status) throws Exception {
        assertThat(response.getStatusCode().value()).as("HTTP status; response: %s",
                response.getBody() == null ? "" : new String(response.getBody(), java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo(status);
        return json.readTree(response.getBody());
    }

    private JsonNode problem(ResponseEntity<byte[]> response) throws Exception {
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode parsed = json.readTree(response.getBody());
        assertThat(parsed.hasNonNull("type")).isTrue();
        assertThat(parsed.hasNonNull("title")).isTrue();
        assertThat(parsed.path("status").asInt()).isEqualTo(response.getStatusCode().value());
        return parsed;
    }

    private void sameResponse(ResponseEntity<byte[]> first, ResponseEntity<byte[]> replay) {
        assertThat(replay.getStatusCode()).isEqualTo(first.getStatusCode());
        assertThat(replay.getHeaders().getLocation()).isEqualTo(first.getHeaders().getLocation());
        assertThat(replay.getHeaders().getFirst("X-Trace-Id")).isEqualTo(first.getHeaders().getFirst("X-Trace-Id"));
        assertThat(replay.getBody()).containsExactly(first.getBody());
    }

    private <T> List<T> concurrent(Callable<T> first, Callable<T> second) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = pool.submit(() -> {
                start.await();
                return first.call();
            });
            var right = pool.submit(() -> {
                start.await();
                return second.call();
            });
            start.countDown();
            return List.of(left.get(25, TimeUnit.SECONDS), right.get(25, TimeUnit.SECONDS));
        }
    }

    private UUID id(JsonNode node) {
        return UUID.fromString(node.path("id").asText());
    }

    private String key() {
        return UUID.randomUUID().toString();
    }

    private record Tenant(UUID id, String admin, String employee, String approver, UUID workflow) {}
}
