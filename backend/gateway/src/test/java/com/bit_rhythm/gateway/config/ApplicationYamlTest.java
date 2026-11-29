package com.bit_rhythm.gateway.config;

import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit.Rule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPatternParser;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Sanity checks on the SHIPPED application.yaml (with all defaults): it must bind, and the pieces
 * that must stay in sync with each other (routes, services, public endpoints, rate-limit rules) must be.
 */
class ApplicationYamlTest {

    private static final String ROUTES = "spring.cloud.gateway.server.webmvc.routes";

    private static Properties yaml;
    private static GatewayProperties gateway;

    @BeforeAll
    static void load() {
        YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
        factory.setResources(new ClassPathResource("application.yaml"));
        yaml = factory.getObject();

        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new PropertiesPropertySource("yaml", yaml));
        Binder binder = new Binder(ConfigurationPropertySources.from(sources),
                new PropertySourcesPlaceholdersResolver(sources));
        gateway = binder.bind("gateway", GatewayProperties.class).get();
    }

    private static int routeCount() {
        int i = 0;
        while (yaml.containsKey(ROUTES + "[" + i + "].id")) i++;
        return i;
    }

    private static String route(int index, String field) {
        return yaml.getProperty(ROUTES + "[" + index + "]." + field);
    }

    /** Filters in declaration order: plain ones as "Name=args", structured ones by their name (e.g. "Retry"). */
    private static List<String> filtersOf(int route) {
        List<String> filters = new ArrayList<>();
        for (int i = 0; ; i++) {
            String base = ROUTES + "[" + route + "].filters[" + i + "]";
            String value = yaml.getProperty(base);
            if (value == null) {
                value = yaml.getProperty(base + ".name");
            }
            if (value == null) {
                break;
            }
            filters.add(value);
        }
        return filters;
    }

    // ------------------------------------------------------------------ binding

    @Test
    void configurationBindsWithDefaultsOnly() {
        assertEquals("change-me", gateway.internalApiKey());
        assertEquals(10_485_760L, gateway.maxRequestBodyBytes());
        assertTrue(gateway.rateLimit().enabled());
        assertEquals("roles", gateway.security().rolesClaim());
        assertEquals("ROLE_", gateway.security().rolePrefix());
        assertEquals("ADMIN", gateway.security().adminRole());
        assertEquals(List.of("http://localhost:3000"), gateway.cors().allowedOrigins());
        assertEquals(Duration.ofHours(1), gateway.cors().maxAge());
    }

    @Test
    void thereAreFourRoutesWithUniqueIds() {
        assertEquals(4, routeCount());
        Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < routeCount(); i++) assertTrue(ids.add(route(i, "id")));
    }

    // ------------------------------------------------------------------ routes

    @Test
    void everyRouteStripsTheClientKeyBeforeAddingTheRealOne() {
        for (int i = 0; i < routeCount(); i++) {
            List<String> filters = filtersOf(i);
            String id = route(i, "id");
            assertTrue(filters.size() >= 2, id);
            assertEquals("RemoveRequestHeader=X-Internal-Api-Key", filters.get(0), id);
            assertTrue(filters.get(1).startsWith("AddRequestHeader=X-Internal-Api-Key,"), id);
        }
    }

    @Test
    void everyRouteHasACircuitBreakerNamedAfterItself() {
        for (int i = 0; i < routeCount(); i++) {
            String id = route(i, "id");
            assertTrue(filtersOf(i).contains("CircuitBreaker=" + id), "route " + id);
        }
    }

    @Test
    void everyRouteRetriesOnlyIdempotentMethods() {
        for (int i = 0; i < routeCount(); i++) {
            String prefix = ROUTES + "[" + i + "].filters[2].args.";
            assertEquals("Retry", yaml.getProperty(ROUTES + "[" + i + "].filters[2].name"), route(i, "id"));
            assertEquals("GET,HEAD", yaml.getProperty(prefix + "methods"), route(i, "id"));
            assertEquals("SERVER_ERROR", yaml.getProperty(prefix + "series"), route(i, "id"));
        }
    }

    @Test
    void servicesListMatchesTheFirstPathSegmentOfEveryRoute() {
        Set<String> segments = new java.util.TreeSet<>();
        for (int i = 0; i < routeCount(); i++) {
            for (String predicate : route(i, "predicates[0]").substring("Path=".length()).split(",")) {
                String path = predicate.trim();
                assertTrue(path.startsWith("/api/"), path);
                segments.add(path.substring("/api/".length()).split("/")[0]);
            }
        }
        assertEquals(segments, new java.util.TreeSet<>(gateway.services()));
    }

    // ------------------------------------------------------------------ public endpoints

    @Test
    void publicEndpointsAreExplicitMethodPlusPathUnderApiAuth() {
        assertFalse(gateway.security().publicEndpoints().isEmpty());
        for (String endpoint : gateway.security().publicEndpoints()) {
            String[] parts = endpoint.split("\\s+");
            assertEquals(2, parts.length, "method + path expected: " + endpoint);
            assertEquals("POST", parts[0], endpoint);
            assertTrue(parts[1].startsWith("/api/auth/"), endpoint);
            assertFalse(parts[1].contains("*"), "wildcards must not be public: " + endpoint);
            assertFalse(parts[1].contains("internal") || parts[1].contains("admin"), endpoint);
        }
    }

    @Test
    void loginRegisterAndRefreshArePublic() {
        assertTrue(gateway.security().publicEndpoints().containsAll(List.of(
                "POST /api/auth/login", "POST /api/auth/register", "POST /api/auth/refresh")));
    }

    // ------------------------------------------------------------------ rate-limit rules

    private static int indexOf(String id) {
        List<Rule> rules = gateway.rateLimit().rules();
        for (int i = 0; i < rules.size(); i++) if (rules.get(i).id().equals(id)) return i;
        return -1;
    }

    @Test
    void rateLimitRulesBind() {
        Rule login = gateway.rateLimit().rules().get(indexOf("auth-login"));
        assertEquals("/api/auth/login", login.path());
        assertEquals(List.of("POST"), login.methods());
        assertEquals(GatewayProperties.RateLimit.KeyType.IP, login.key());
        assertEquals(10, login.capacity());
        assertEquals(Duration.ofMinutes(1), login.period());
        assertEquals(Duration.ofMinutes(15), gateway.rateLimit().rules().get(indexOf("auth-resend-verification")).period());
    }

    @Test
    void specificRulesComeBeforeTheCatchAllsBecauseFirstMatchWins() {
        assertTrue(indexOf("auth-login") < indexOf("auth-other"));
        assertTrue(indexOf("auth-register") < indexOf("auth-other"));
        assertTrue(indexOf("auth-other") < indexOf("api-default"));
    }

    @Test
    void everyRateLimitPathMatchesRealApiPaths() {
        // Regression guard: auth-service's own limiter once used paths without the /api prefix and never matched.
        PathPatternParser parser = PathPatternParser.defaultInstance;
        for (Rule rule : gateway.rateLimit().rules()) {
            assertTrue(rule.path().startsWith("/api/"), rule.id());
            String sample = rule.path().replace("/**", "/x");
            assertTrue(parser.parse(rule.path()).matches(PathContainer.parsePath(sample)), rule.id());
        }
    }

    @Test
    void everySpecificRuleIsCoveredByAnEarlierOrLaterCatchAll() {
        List<String> catchAlls = gateway.rateLimit().rules().stream().map(Rule::path)
                .filter(p -> p.endsWith("/**")).collect(Collectors.toList());
        assertTrue(catchAlls.contains("/api/**"), "there must be a default rule for the whole API");
    }

    @Test
    void ruleIdsAreUnique() {
        List<String> ids = gateway.rateLimit().rules().stream().map(Rule::id).toList();
        assertEquals(ids.size(), new java.util.HashSet<>(ids).size());
    }
}
