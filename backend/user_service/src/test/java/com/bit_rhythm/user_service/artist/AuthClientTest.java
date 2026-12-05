package com.bit_rhythm.user_service.artist;

import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.util.List;

import static com.bit_rhythm.user_service.support.TestFixtures.assertUserError;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Same package as AuthClient: it uses the package-private constructor that takes a RestClient. */
class AuthClientTest {

    static final String BASE = "http://auth.test";

    MockRestServiceServer server;
    AuthClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new AuthClient(builder.build());
    }

    @Test
    void grantRoles_postsRoleNamesAsJson_toTheInternalEndpoint() {
        server.expect(requestTo(BASE + "/internal/users/42/roles"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                .andExpect(jsonPath("$.roleNames[0]").value("ARTIST"))
                .andExpect(jsonPath("$.roleNames.length()").value(1))
                .andRespond(withSuccess());

        client.grantRoles(42L, List.of("ARTIST"));

        server.verify();
    }

    @Test
    void grantRoles_severalRoles() {
        server.expect(requestTo(BASE + "/internal/users/42/roles"))
                .andExpect(jsonPath("$.roleNames[0]").value("ARTIST"))
                .andExpect(jsonPath("$.roleNames[1]").value("CREATOR"))
                .andRespond(withSuccess());

        client.grantRoles(42L, List.of("ARTIST", "CREATOR"));

        server.verify();
    }

    @Test
    void grantRoles_alreadyHasRole_2xxIsFine_idempotent() {
        server.expect(requestTo(BASE + "/internal/users/42/roles")).andRespond(withStatus(HttpStatus.NO_CONTENT));
        assertThatCode(() -> client.grantRoles(42L, List.of("ARTIST"))).doesNotThrowAnyException();
    }

    @Test
    void grantRoles_404_meansTheUserIsUnknownToAuthService() {
        server.expect(requestTo(BASE + "/internal/users/42/roles")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertUserError(() -> client.grantRoles(42L, List.of("ARTIST")), UserErrorCode.PROFILE_NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void grantRoles_serviceTokenRefused_isReportedAsUnavailable(int status) {
        server.expect(requestTo(BASE + "/internal/users/42/roles")).andRespond(withStatus(HttpStatus.valueOf(status)));
        assertUserError(() -> client.grantRoles(42L, List.of("ARTIST")), UserErrorCode.AUTH_SERVICE_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 409, 422, 429, 500, 502, 503, 504})
    void grantRoles_anyOtherRefusal_isReportedAsUnavailable(int status) {
        server.expect(requestTo(BASE + "/internal/users/42/roles")).andRespond(withStatus(HttpStatus.valueOf(status)));
        assertUserError(() -> client.grantRoles(42L, List.of("ARTIST")), UserErrorCode.AUTH_SERVICE_UNAVAILABLE);
    }

    @Test
    void grantRoles_detailOfTheErrorContainsTheHttpStatus() {
        server.expect(requestTo(BASE + "/internal/users/42/roles")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        assertThatThrownBy(() -> client.grantRoles(42L, List.of("ARTIST")))
                .hasMessageContaining("502");
    }

    @Test
    void grantRoles_connectionFailure_isReportedAsUnavailable() {
        server.expect(requestTo(BASE + "/internal/users/42/roles")).andRespond(withException(new IOException("connection refused")));
        assertUserError(() -> client.grantRoles(42L, List.of("ARTIST")), UserErrorCode.AUTH_SERVICE_UNAVAILABLE);
    }

    @Test
    void grantRoles_nullUserId_isAProgrammingError() {
        assertThatThrownBy(() -> client.grantRoles(null, List.of("ARTIST"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void grantRoles_nullOrEmptyRoles_isAProgrammingError() {
        assertThatThrownBy(() -> client.grantRoles(42L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.grantRoles(42L, List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void notConfigured_noRestClient_failsClearlyInsteadOfNullPointer() {
        AuthClient unconfigured = new AuthClient((RestClient) null);

        assertUserError(() -> unconfigured.grantRoles(42L, List.of("ARTIST")), UserErrorCode.AUTH_SERVICE_UNAVAILABLE);
        assertThatThrownBy(() -> unconfigured.grantRoles(42L, List.of("ARTIST"))).hasMessageContaining("not configured");
    }

    @Test
    void validationHappensBeforeTheConfigurationCheck() {
        AuthClient unconfigured = new AuthClient((RestClient) null);
        assertThatThrownBy(() -> unconfigured.grantRoles(null, List.of("ARTIST"))).isInstanceOf(IllegalArgumentException.class);
    }
}
