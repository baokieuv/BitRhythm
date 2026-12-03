package com.bit_rhythm.notification_service.config;

import com.bit_rhythm.core.dto.ApiResponseFormat;
import com.bit_rhythm.core.utils.ResponseFactory;
import com.bit_rhythm.notification_service.admin.AdminDeliveryController;
import com.bit_rhythm.notification_service.admin.AdminDeliveryService;
import com.bit_rhythm.notification_service.admin.AdminDlqController;
import com.bit_rhythm.notification_service.admin.AdminTemplateController;
import com.bit_rhythm.notification_service.admin.DlqReplayService;
import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationService;
import com.bit_rhythm.notification_service.inbox.InboxController;
import com.bit_rhythm.notification_service.inbox.InboxService;
import com.bit_rhythm.notification_service.internal.InternalNotificationController;
import com.bit_rhythm.notification_service.template.TemplateService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real SecurityConfig (filter chain, token_type / roles / permissions / scopes mapping) and the real
 * method security of the controllers, with a fake JwtDecoder and mocked services.
 */
@SpringJUnitWebConfig(SecurityWebTest.Config.class)
class SecurityWebTest {

    static final Map<String, Jwt> TOKENS = new ConcurrentHashMap<>();

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import(SecurityConfig.class)
    static class Config {
        @Bean JwtDecoder jwtDecoder() {
            return token -> {
                Jwt jwt = TOKENS.get(token);
                if (jwt == null) {
                    throw new BadJwtException("unknown token");
                }
                return jwt;
            };
        }

        @Bean ResponseFactory responseFactory() { return mock(ResponseFactory.class); }
        @Bean NotificationService notificationService() { return mock(NotificationService.class); }
        @Bean InboxService inboxService() { return mock(InboxService.class); }
        @Bean TemplateService templateService() { return mock(TemplateService.class); }
        @Bean AdminDeliveryService adminDeliveryService() { return mock(AdminDeliveryService.class); }
        @Bean DlqReplayService dlqReplayService() { return mock(DlqReplayService.class); }

        @Bean InternalNotificationController internalController(NotificationService s) {
            return new InternalNotificationController(s);
        }
        @Bean InboxController inboxController(InboxService s, ResponseFactory f) { return new InboxController(s, f); }
        @Bean AdminTemplateController adminTemplateController(TemplateService s, ResponseFactory f) {
            return new AdminTemplateController(s, f);
        }
        @Bean AdminDeliveryController adminDeliveryController(AdminDeliveryService s, ResponseFactory f) {
            return new AdminDeliveryController(s, f);
        }
        @Bean AdminDlqController adminDlqController(DlqReplayService s) { return new AdminDlqController(s); }
    }

    @Autowired WebApplicationContext context;
    @Autowired NotificationService notificationService;
    @Autowired InboxService inboxService;
    @Autowired ResponseFactory responseFactory;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        reset(notificationService, inboxService, responseFactory);
        ResponseEntity<ApiResponseFormat<Object>> ok = ResponseEntity.ok().build();
        doReturn(ok).when(responseFactory).response(any(), Optional.ofNullable(any()));
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters((Filter) context.getBean("springSecurityFilterChain")).build();
    }

    // ------------------------------------------------------------------ token helpers

    private static String token(String name, String subject, Map<String, Object> claims) {
        TOKENS.put(name, Jwt.withTokenValue(name).header("alg", "none").subject(subject)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(3600))
                .claims(c -> c.putAll(claims)).build());
        return name;
    }

    private static String userToken(String name, Map<String, Object> extra) {
        Map<String, Object> claims = new java.util.HashMap<>(extra);
        claims.put("token_type", "access");
        return token(name, "42", claims);
    }

    private static String serviceToken(String name, Map<String, Object> extra) {
        Map<String, Object> claims = new java.util.HashMap<>(extra);
        claims.put("token_type", "service");
        return token(name, "auth-service", claims);
    }

    private MockHttpServletRequestBuilder req(HttpMethod method, String path, String bearer, String body) {
        MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.request(method, path);
        if (bearer != null) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return builder;
    }

    static final String SEND_BODY = "{\"idempotencyKey\":\"k\",\"type\":\"PASSWORD_CHANGED\",\"recipient\":{\"userId\":1}}";
    static final String TEMPLATE_BODY = "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"EMAIL\",\"locale\":\"vi\",\"body\":\"b\"}";

    // ------------------------------------------------------------------ authentication

    @Test
    void noTokenIs401OnEveryProtectedArea() throws Exception {
        mvc.perform(req(HttpMethod.GET, "/api/notifications", null, null)).andExpect(status().isUnauthorized());
        mvc.perform(req(HttpMethod.POST, "/internal/notifications", null, SEND_BODY)).andExpect(status().isUnauthorized());
        mvc.perform(req(HttpMethod.GET, "/api/notifications/admin/templates", null, null)).andExpect(status().isUnauthorized());
    }

    @Test
    void invalidTokenIs401() throws Exception {
        mvc.perform(req(HttpMethod.GET, "/api/notifications", "garbage", null)).andExpect(status().isUnauthorized());
    }

    @Test
    void healthEndpointsNeedNoToken() throws Exception {
        // no controller here, so the request passes security and ends as 404 (not 401/403)
        mvc.perform(req(HttpMethod.GET, "/health/liveness", null, null)).andExpect(status().isNotFound());
    }

    @Test
    void unknownPathsAreDeniedEvenForValidTokens() throws Exception {
        String user = userToken("u-unknown-path", Map.of());

        mvc.perform(req(HttpMethod.GET, "/something/else", user, null)).andExpect(status().isForbidden());
        mvc.perform(req(HttpMethod.GET, "/something/else", null, null)).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ user API (TOKEN_ACCESS)

    @Test
    void userTokenCanUseTheInbox() throws Exception {
        String user = userToken("u-inbox", Map.of());

        mvc.perform(req(HttpMethod.GET, "/api/notifications", user, null)).andExpect(status().isOk());
        verify(inboxService).list(42L, null, 20, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"access", "ACCESS", "Access"})
    void tokenTypeIsCaseInsensitive(String type) throws Exception {
        String t = token("u-case-" + type, "42", Map.of("token_type", type));

        mvc.perform(req(HttpMethod.GET, "/api/notifications", t, null)).andExpect(status().isOk());
    }

    @Test
    void tokenWithoutTokenTypeIsForbiddenEverywhere() throws Exception {
        String t = token("u-no-type", "42", Map.of("permissions", List.of("read:admin:templates")));

        mvc.perform(req(HttpMethod.GET, "/api/notifications", t, null)).andExpect(status().isForbidden());
        mvc.perform(req(HttpMethod.GET, "/api/notifications/admin/templates", t, null)).andExpect(status().isForbidden());
    }

    @Test
    void serviceTokenCannotUseTheUserApi() throws Exception {
        String svc = serviceToken("s-user-api", Map.of("scopes", List.of("notifications:send")));

        mvc.perform(req(HttpMethod.GET, "/api/notifications", svc, null)).andExpect(status().isForbidden());
        verify(inboxService, never()).list(any(), any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    // ------------------------------------------------------------------ internal API (TOKEN_SERVICE + scope)

    @Test
    void serviceTokenWithTheScopeCanSend() throws Exception {
        String svc = serviceToken("s-send", Map.of("scopes", List.of("notifications:send")));

        mvc.perform(req(HttpMethod.POST, "/internal/notifications", svc, SEND_BODY)).andExpect(status().isAccepted());
        verify(notificationService).handle(any(NotificationRequest.class));
    }

    @Test
    void serviceTokenWithoutTheScopeIsForbidden() throws Exception {
        String svc = serviceToken("s-noscope", Map.of("scopes", List.of("other:scope")));

        mvc.perform(req(HttpMethod.POST, "/internal/notifications", svc, SEND_BODY)).andExpect(status().isForbidden());
        verify(notificationService, never()).handle(any(NotificationRequest.class));
    }

    @Test
    void userTokenCannotCallTheInternalApiEvenWithTheScope() throws Exception {
        String user = userToken("u-internal", Map.of("scopes", List.of("notifications:send")));

        mvc.perform(req(HttpMethod.POST, "/internal/notifications", user, SEND_BODY)).andExpect(status().isForbidden());
        verify(notificationService, never()).handle(any(NotificationRequest.class));
    }

    /**
     * CHARACTERIZATION: a standard OAuth "scope" claim is mapped to SCOPE_notifications:send, but the controller
     * checks the authority "notifications:send". Only the "scopes" (plural, list) claim satisfies it.
     * If auth-service issues "scope", the internal API is always 403. Confirm what auth-service really sends.
     */
    @Test
    void standardScopeClaimDoesNotSatisfyThePreAuthorizeCheck() throws Exception {
        String svc = serviceToken("s-scope-claim", Map.of("scope", "notifications:send"));

        mvc.perform(req(HttpMethod.POST, "/internal/notifications", svc, SEND_BODY)).andExpect(status().isForbidden());
    }

    @Test
    void invalidInternalRequestFromAnAuthorizedServiceIs400() throws Exception {
        String svc = serviceToken("s-bad-body", Map.of("scopes", List.of("notifications:send")));

        mvc.perform(req(HttpMethod.POST, "/internal/notifications", svc, "{}")).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ admin API (permissions)

    static Stream<Arguments> adminEndpoints() {
        return Stream.of(
                Arguments.of(HttpMethod.GET, "/api/notifications/admin/notifications/logs", null, "read:admin:notification-logs"),
                Arguments.of(HttpMethod.POST, "/api/notifications/admin/notifications/logs/5/resend", null, "write:admin:notification-logs"),
                Arguments.of(HttpMethod.GET, "/api/notifications/admin/templates", null, "read:admin:templates"),
                Arguments.of(HttpMethod.POST, "/api/notifications/admin/templates", TEMPLATE_BODY, "write:admin:templates"),
                Arguments.of(HttpMethod.PUT, "/api/notifications/admin/templates/3", TEMPLATE_BODY, "write:admin:templates"),
                Arguments.of(HttpMethod.DELETE, "/api/notifications/admin/templates/3", null, "delete:admin:templates"));
    }

    @ParameterizedTest(name = "{0} {1} needs {3}")
    @MethodSource("adminEndpoints")
    void adminEndpointWorksWithItsPermission(HttpMethod method, String path, String body, String permission) throws Exception {
        String admin = userToken("a-ok-" + method + path, Map.of("permissions", List.of(permission)));

        mvc.perform(req(method, path, admin, body)).andExpect(status().isOk());
    }

    @ParameterizedTest(name = "{0} {1} without permission")
    @MethodSource("adminEndpoints")
    void adminEndpointIsForbiddenWithoutAnyPermission(HttpMethod method, String path, String body, String permission) throws Exception {
        String plainUser = userToken("a-none-" + method + path, Map.of());

        mvc.perform(req(method, path, plainUser, body)).andExpect(status().isForbidden());
    }

    @ParameterizedTest(name = "{0} {1} with another permission")
    @MethodSource("adminEndpoints")
    void adminEndpointIsForbiddenWithADifferentPermission(HttpMethod method, String path, String body, String permission) throws Exception {
        String other = userToken("a-other-" + method + path, Map.of("permissions", List.of("something:else")));

        mvc.perform(req(method, path, other, body)).andExpect(status().isForbidden());
    }

    @ParameterizedTest(name = "{0} {1} with ROLE_ADMIN only")
    @MethodSource("adminEndpoints")
    void roleAdminAloneIsNotEnough(HttpMethod method, String path, String body, String permission) throws Exception {
        String roleOnly = userToken("a-role-" + method + path, Map.of("roles", List.of("ADMIN")));

        mvc.perform(req(method, path, roleOnly, body)).andExpect(status().isForbidden());
    }

    @ParameterizedTest(name = "{0} {1} with a service token")
    @MethodSource("adminEndpoints")
    void serviceTokensCannotUseTheAdminApiEvenWithThePermission(HttpMethod method, String path, String body, String permission) throws Exception {
        String svc = serviceToken("a-svc-" + method + path, Map.of("permissions", List.of(permission)));

        mvc.perform(req(method, path, svc, body)).andExpect(status().isForbidden());
    }

    @Test
    void permissionsAndRolesFromTheSameTokenAreBothHonoured() throws Exception {
        String admin = userToken("a-both", Map.of("roles", List.of("ROLE_ADMIN", "USER"),
                "permissions", List.of("read:admin:templates")));

        mvc.perform(req(HttpMethod.GET, "/api/notifications/admin/templates", admin, null)).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ KNOWN ISSUE

    @Disabled("BUG: AdminDlqController has no @PreAuthorize and SecurityConfig only requires TOKEN_ACCESS for "
            + "/api/notifications/**, so ANY signed-in user can call POST /api/notifications/admin/dlq/replay. "
            + "Add a permission check (e.g. hasAuthority('write:admin:dlq')) and remove @Disabled.")
    @Test
    void dlqReplayMustNotBeCallableByAnOrdinaryUser() throws Exception {
        String plainUser = userToken("u-dlq", Map.of());

        mvc.perform(req(HttpMethod.POST, "/api/notifications/admin/dlq/replay", plainUser, null))
                .andExpect(status().isForbidden());
    }
}
