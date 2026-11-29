package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.exception.OAuth2Exception;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.token.dto.response.ServiceTokenResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ServiceTokenServiceTest {

    @Mock private JwtService jwtService;
    private ServiceTokenService service;

    private final Permission read = TestFixtures.permission(1L, "orders:read", 0);
    private final Permission write = TestFixtures.permission(2L, "orders:write", 0);

    @BeforeEach
    void setUp() {
        service = new ServiceTokenService(jwtService);
    }

    private void stubJwt() {
        Instant now = Instant.now();
        when(jwtService.generateServiceToken(any(), any(), any()))
                .thenReturn(new JwtService.ServiceToken("jwt-value", now, now.plusSeconds(300)));
    }

    @SuppressWarnings("unchecked")
    private Set<String> captured(int argIndex) {
        ArgumentCaptor<Collection<String>> captor = ArgumentCaptor.forClass(Collection.class);
        if (argIndex == 1) {
            verify(jwtService).generateServiceToken(eq("orders-client"), captor.capture(), any());
        } else {
            verify(jwtService).generateServiceToken(eq("orders-client"), any(), captor.capture());
        }
        return new HashSet<>(captor.getValue());
    }

    private OAuth2Exception oauthError(ServiceClient client, String scope, String audience) {
        return assertThrows(OAuth2Exception.class, () -> service.issueToken(client, scope, audience));
    }

    @Test
    void noRequestedScopeOrAudienceGrantsEverythingAllowed() {
        stubJwt();
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service payments", read, write);

        ServiceTokenResponse response = service.issueToken(client, null, null);

        assertEquals("jwt-value", response.accessToken());
        assertEquals("Bearer", response.tokenType());
        assertEquals(300, response.expiresIn());
        assertEquals(Set.of("orders:read", "orders:write"), new HashSet<>(List.of(response.scope().split(" "))));
        assertEquals(Set.of("orders:read", "orders:write"), captured(1));
        assertEquals(Set.of("auth-service", "payments"), captured(2));
    }

    @Test
    void requestedSubsetOfScopesAndAudiencesIsHonoured() {
        stubJwt();
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service payments", read, write);

        ServiceTokenResponse response = service.issueToken(client, "orders:read", "payments");

        assertEquals("orders:read", response.scope());
        assertEquals(Set.of("orders:read"), captured(1));
        assertEquals(Set.of("payments"), captured(2));
    }

    @Test
    void blankRequestsBehaveLikeMissingOnes() {
        stubJwt();
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service", read);

        ServiceTokenResponse response = service.issueToken(client, "   ", "  ");

        assertEquals("orders:read", response.scope());
        assertEquals(Set.of("auth-service"), captured(2));
    }

    @Test
    void duplicateRequestedScopesAreCollapsed() {
        stubJwt();
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service", read, write);

        assertEquals("orders:read", service.issueToken(client, "orders:read orders:read", null).scope());
    }

    @Test
    void clientWithoutScopesGetsEmptyScopeString() {
        stubJwt();
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service");

        assertEquals("", service.issueToken(client, null, null).scope());
    }

    @Test
    void scopeNotGrantedToTheClientIsInvalidScope() {
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service", read);

        OAuth2Exception ex = oauthError(client, "orders:read orders:write", null);

        assertEquals("invalid_scope", ex.getError());
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
        verifyNoInteractions(jwtService);
    }

    @Test
    void scopeMatchingIsCaseSensitive() {
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service", read);
        assertEquals("invalid_scope", oauthError(client, "ORDERS:READ", null).getError());
    }

    @Test
    void clientWithNoAllowedAudienceIsInvalidTarget() {
        ServiceClient noAudience = TestFixtures.serviceClient("orders-client", null, read);
        ServiceClient blankAudience = TestFixtures.serviceClient("orders-client", "   ", read);

        assertEquals("invalid_target", oauthError(noAudience, null, null).getError());
        assertEquals("invalid_target", oauthError(blankAudience, null, "auth-service").getError());
        verifyNoInteractions(jwtService);
    }

    @Test
    void audienceNotAllowedForTheClientIsInvalidTarget() {
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service", read);

        OAuth2Exception ex = oauthError(client, null, "auth-service billing");

        assertEquals("invalid_target", ex.getError());
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
    }

    @Test
    void scopeErrorIsReportedBeforeAudienceError() {
        ServiceClient client = TestFixtures.serviceClient("orders-client", "auth-service", read);
        assertEquals("invalid_scope", oauthError(client, "nope", "nope").getError());
    }
}
