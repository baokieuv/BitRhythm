package com.bit_rhythm.gateway.config;

import com.bit_rhythm.gateway.config.GatewayProperties.Cors;
import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit;
import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit.KeyType;
import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit.Rule;
import com.bit_rhythm.gateway.config.GatewayProperties.Security;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Validation and defaulting rules of the configuration records. */
class GatewayPropertiesTest {

    private static GatewayProperties props(String key, long max) {
        return new GatewayProperties(key, max, null, null, null, null);
    }

    @Nested
    class TopLevel {

        @Test
        void validMinimalConfiguration() {
            GatewayProperties p = props("secret", 1);
            assertEquals("secret", p.internalApiKey());
            assertEquals(1, p.maxRequestBodyBytes());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" ", "\t", "\n  "})
        void internalApiKeyIsRequired(String key) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> props(key, 10));
            assertTrue(ex.getMessage().contains("INTERNAL_API_KEY"));
        }

        @ParameterizedTest
        @ValueSource(longs = {0, -1, Long.MIN_VALUE})
        void bodyLimitMustBePositive(long max) {
            assertThrows(IllegalArgumentException.class, () -> props("k", max));
        }

        @Test
        void hugeBodyLimitIsAccepted() {
            assertEquals(Long.MAX_VALUE, props("k", Long.MAX_VALUE).maxRequestBodyBytes());
        }

        @Test
        void nullNestedSectionsAreReplacedWithDefaults() {
            GatewayProperties p = props("k", 5);
            assertNotNull(p.cors());
            assertNotNull(p.security());
            assertNotNull(p.rateLimit());
            assertEquals(List.of(), p.services());
        }

        @Test
        void servicesListIsCopiedAndImmutable() {
            List<String> source = new ArrayList<>(List.of("auth", "users"));
            GatewayProperties p = new GatewayProperties("k", 5, source, null, null, null);
            source.add("later");

            assertEquals(List.of("auth", "users"), p.services());
            assertThrows(UnsupportedOperationException.class, () -> p.services().add("x"));
        }
    }

    @Nested
    class CorsDefaults {

        @Test
        void allNullGivesSafeDefaults() {
            Cors cors = new Cors(null, null, null, false, null);

            assertEquals(List.of(), cors.allowedOrigins());               // no origin allowed by default
            assertEquals(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"), cors.allowedMethods());
            assertEquals(List.of("Authorization", "Content-Type", "X-Correlation-Id"), cors.allowedHeaders());
            assertFalse(cors.allowCredentials());
            assertEquals(Duration.ofHours(1), cors.maxAge());
        }

        @Test
        void emptyMethodAndHeaderListsFallBackToDefaults() {
            Cors cors = new Cors(List.of(), List.of(), List.of(), true, null);

            assertFalse(cors.allowedMethods().isEmpty());
            assertFalse(cors.allowedHeaders().isEmpty());
            assertTrue(cors.allowCredentials());
        }

        @Test
        void explicitValuesAreKept() {
            Cors cors = new Cors(List.of("https://app.example.com"), List.of("GET"), List.of("X-A"), true, Duration.ofMinutes(5));

            assertEquals(List.of("https://app.example.com"), cors.allowedOrigins());
            assertEquals(List.of("GET"), cors.allowedMethods());
            assertEquals(List.of("X-A"), cors.allowedHeaders());
            assertEquals(Duration.ofMinutes(5), cors.maxAge());
        }

        @Test
        void listsAreDefensivelyCopied() {
            List<String> origins = new ArrayList<>(List.of("https://a.example.com"));
            Cors cors = new Cors(origins, null, null, false, null);
            origins.add("https://evil.example.com");

            assertEquals(1, cors.allowedOrigins().size());
            assertThrows(UnsupportedOperationException.class, () -> cors.allowedOrigins().add("x"));
        }
    }

    @Nested
    class SecurityDefaults {

        @Test
        void allNullGivesDefaults() {
            Security s = new Security(null, null, null, null, null);

            assertEquals(List.of(), s.publicEndpoints());                 // nothing public by default
            assertEquals("roles", s.rolesClaim());
            assertEquals("ROLE_", s.rolePrefix());
            assertEquals("ADMIN", s.adminRole());
            assertTrue(s.metricsAllowedCidrs().containsAll(
                    List.of("127.0.0.1/32", "::1/128", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")));
            assertEquals(5, s.metricsAllowedCidrs().size());
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void blankClaimAndAdminRoleFallBackToDefaults(String blank) {
            Security s = new Security(null, blank, null, blank, null);
            assertEquals("roles", s.rolesClaim());
            assertEquals("ADMIN", s.adminRole());
        }

        @Test
        void emptyRolePrefixIsAllowedAndPreserved() {
            assertEquals("", new Security(null, null, "", null, null).rolePrefix());
        }

        @Test
        void customValuesAreKept() {
            Security s = new Security(List.of("POST /api/auth/login"), "authorities", "SCOPE_", "SUPER", List.of("10.1.0.0/16"));

            assertEquals(List.of("POST /api/auth/login"), s.publicEndpoints());
            assertEquals("authorities", s.rolesClaim());
            assertEquals("SCOPE_", s.rolePrefix());
            assertEquals("SUPER", s.adminRole());
            assertEquals(List.of("10.1.0.0/16"), s.metricsAllowedCidrs());
        }

        @Test
        void emptyCidrListFallsBackToPrivateRangesNeverToOpenAccess() {
            Security s = new Security(null, null, null, null, List.of());
            assertFalse(s.metricsAllowedCidrs().isEmpty());
            assertFalse(s.metricsAllowedCidrs().contains("0.0.0.0/0"));
        }

        @Test
        void listsAreImmutable() {
            Security s = new Security(new ArrayList<>(List.of("/health")), null, null, null, null);
            assertThrows(UnsupportedOperationException.class, () -> s.publicEndpoints().add("/x"));
            assertThrows(UnsupportedOperationException.class, () -> s.metricsAllowedCidrs().add("0.0.0.0/0"));
        }
    }

    @Nested
    class RateLimitRules {

        private Rule rule(String id, String path, long capacity, Duration period) {
            return new Rule(id, path, null, null, capacity, period);
        }

        @Test
        void nullRuleListBecomesEmptyAndDisabledFlagIsKept() {
            RateLimit rl = new RateLimit(false, null);
            assertFalse(rl.enabled());
            assertEquals(List.of(), rl.rules());
        }

        @Test
        void ruleListIsImmutable() {
            RateLimit rl = new RateLimit(true, new ArrayList<>(List.of(rule("a", "/api/**", 1, Duration.ofSeconds(1)))));
            assertThrows(UnsupportedOperationException.class, () -> rl.rules().clear());
        }

        @Test
        void ruleDefaultsToIpKeyAndAnyMethod() {
            Rule r = rule("a", "/api/**", 5, Duration.ofMinutes(1));
            assertEquals(KeyType.IP, r.key());
            assertEquals(List.of(), r.methods());
        }

        @Test
        void explicitKeyAndMethodsAreKept() {
            Rule r = new Rule("a", "/api/**", List.of("POST", "PUT"), KeyType.USER, 5, Duration.ofMinutes(1));
            assertEquals(KeyType.USER, r.key());
            assertEquals(List.of("POST", "PUT"), r.methods());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"  "})
        void idIsRequired(String id) {
            assertThrows(IllegalArgumentException.class, () -> rule(id, "/api/**", 1, Duration.ofSeconds(1)));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"  "})
        void pathIsRequired(String path) {
            assertThrows(IllegalArgumentException.class, () -> rule("a", path, 1, Duration.ofSeconds(1)));
        }

        @ParameterizedTest
        @ValueSource(longs = {0, -5})
        void capacityMustBePositiveAndErrorNamesTheRule(long capacity) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> rule("my-rule", "/api/**", capacity, Duration.ofSeconds(1)));
            assertTrue(ex.getMessage().contains("my-rule"));
        }

        @Test
        void periodMustBePositiveAndErrorNamesTheRule() {
            for (Duration bad : new Duration[]{null, Duration.ZERO, Duration.ofSeconds(-1)}) {
                IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                        () -> rule("my-rule", "/api/**", 1, bad));
                assertTrue(ex.getMessage().contains("my-rule"));
            }
        }

        @Test
        void smallestValidRuleIsAccepted() {
            assertDoesNotThrow(() -> rule("a", "/", 1, Duration.ofNanos(1)));
        }
    }
}
