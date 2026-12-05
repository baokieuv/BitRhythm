package com.bit_rhythm.auth_service;

import com.bit_rhythm.auth_service.token.RefreshTokenCleanupJob;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests that describe bugs found while reading the code. They are @Disabled so the build stays green;
 * fix the production code, then remove @Disabled.
 */
class KnownIssuesTest {

    /**
     * application.yaml declares rate-limit paths such as "/auth/login", but every controller is mapped under
     * "/api/auth/...". RateLimitFilter matches request.getRequestURI() exactly, so NO rule ever matches and
     * rate limiting is effectively off.
     */
//    @Disabled("BUG: rate-limit rule paths in application.yaml lack the /api prefix, so they never match")
    @Test
    void rateLimitRulePathsMatchTheRealEndpointPaths() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/application.yaml"));
        Matcher matcher = Pattern.compile("path:\\s*(/\\S+?),").matcher(yaml);
        List<String> paths = matcher.results().map(m -> m.group(1)).toList();

        assertFalse(paths.isEmpty());
        for (String path : paths) {
            assertTrue(path.startsWith("/api/"), "rule path does not match a real endpoint: " + path);
        }
    }

    /**
     * RefreshTokenCleanupJob declares "private RefreshTokenService refreshTokenService" without final, so
     * @RequiredArgsConstructor generates no constructor argument and Spring never injects it:
     * the scheduled purge fails with a NullPointerException.
     */
//    @Disabled("BUG: RefreshTokenCleanupJob.refreshTokenService is not final, so it is never injected")
    @Test
    void cleanupJobDependencyIsConstructorInjected() throws Exception {
        Field field = RefreshTokenCleanupJob.class.getDeclaredField("refreshTokenService");
        assertTrue(Modifier.isFinal(field.getModifiers()));
    }
}
