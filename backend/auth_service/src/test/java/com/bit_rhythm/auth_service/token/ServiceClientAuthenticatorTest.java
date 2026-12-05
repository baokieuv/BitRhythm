package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.exception.OAuth2Exception;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ServiceClientAuthenticatorTest {

    @Mock private ServiceClientRepository repository;
    @Mock private PasswordEncoder passwordEncoder;

    private ServiceClientAuthenticator authenticator;
    private ServiceClient client;

    @BeforeEach
    void setUp() {
        when(passwordEncoder.encode(anyString())).thenReturn("dummy-secret-hash");
        authenticator = new ServiceClientAuthenticator(repository, passwordEncoder);
        authenticator.initDummySecretHash();

        client = TestFixtures.serviceClient("orders", "auth-service");
        when(repository.findByClientIdAndIsActiveTrueAndIsDeleted(eq("orders"), eq(TestFixtures.NOT_DELETED)))
                .thenReturn(Optional.of(client));
        when(passwordEncoder.matches("s3cret", "secret-hash")).thenReturn(true);
    }

    private static String basic(String raw) {
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private void assertInvalidClient(String header, String id, String secret) {
        OAuth2Exception ex = assertThrows(OAuth2Exception.class, () -> authenticator.authenticate(header, id, secret));
        assertEquals("invalid_client", ex.getError());
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatus());
    }

    // ------------------------------------------------------------ happy paths

    @Test
    void basicHeaderAuthenticates() {
        assertSame(client, authenticator.authenticate(basic("orders:s3cret"), null, null));
    }

    @Test
    void basicSchemeIsCaseInsensitive() {
        String header = "bAsIc " + Base64.getEncoder().encodeToString("orders:s3cret".getBytes(StandardCharsets.UTF_8));
        assertSame(client, authenticator.authenticate(header, null, null));
    }

    @Test
    void formParametersAuthenticate() {
        assertSame(client, authenticator.authenticate(null, "orders", "s3cret"));
    }

    @Test
    void clientIdIsTrimmed() {
        assertSame(client, authenticator.authenticate(null, "  orders  ", "s3cret"));
    }

    @Test
    void basicCredentialsAreFormUrlDecoded() {
        // RFC 6749 2.3.1: "p%40ss+word" -> "p@ss word"
        when(passwordEncoder.matches("p@ss word", "secret-hash")).thenReturn(true);
        assertSame(client, authenticator.authenticate(basic("orders:p%40ss+word"), null, null));
    }

    @Test
    void secretMayContainColons() {
        when(passwordEncoder.matches("se:cret", "secret-hash")).thenReturn(true);
        assertSame(client, authenticator.authenticate(basic("orders:se:cret"), null, null));
    }

    @Test
    void basicHeaderTakesPrecedenceOverFormParameters() {
        assertSame(client, authenticator.authenticate(basic("orders:s3cret"), "other", "wrong"));
    }

    @Test
    void nonBasicAuthorizationHeaderFallsBackToFormParameters() {
        assertSame(client, authenticator.authenticate("Bearer abc", "orders", "s3cret"));
    }

    // ------------------------------------------------------------ failures

    @Test
    void wrongSecretIsRejected() {
        assertInvalidClient(basic("orders:nope"), null, null);
    }

    @Test
    void unknownClientIsRejectedAfterComparingAgainstTheDummyHash() {
        assertInvalidClient(basic("ghost:s3cret"), null, null);
        verify(passwordEncoder).matches("s3cret", "dummy-secret-hash");
    }

    @Test
    void inactiveOrDeletedClientLooksLikeUnknownClient() {
        when(repository.findByClientIdAndIsActiveTrueAndIsDeleted(eq("orders"), any())).thenReturn(Optional.empty());
        assertInvalidClient(basic("orders:s3cret"), null, null);
    }

    @Test
    void malformedBase64IsRejected() {
        assertInvalidClient("Basic !!!not-base64!!!", null, null);
    }

    @Test
    void missingColonIsRejected() {
        assertInvalidClient(basic("orders-without-secret"), null, null);
    }

    @Test
    void emptyClientIdInBasicHeaderIsRejected() {
        assertInvalidClient(basic(":s3cret"), null, null);
    }

    @Test
    void badPercentEncodingIsRejected() {
        assertInvalidClient(basic("orders:%zz"), null, null);
    }

    @Test
    void emptySecretInBasicHeaderIsRejected() {
        assertInvalidClient(basic("orders:"), null, null);
    }

    @Test
    void noCredentialsAtAllIsRejected() {
        assertInvalidClient(null, null, null);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void missingOrBlankFormSecretIsRejected(String secret) {
        assertInvalidClient(null, "orders", secret);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void missingOrBlankFormClientIdIsRejected(String id) {
        assertInvalidClient(null, id, "s3cret");
    }

    @Test
    void emptyBasicPrefixOnlyIsRejected() {
        assertInvalidClient("Basic ", null, null);
    }
}
