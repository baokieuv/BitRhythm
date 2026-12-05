package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.exception.OAuth2Exception;
import com.bit_rhythm.auth_service.common.exception.OAuth2ExceptionHandler;
import com.bit_rhythm.auth_service.config.TokenSigningProperties;
import com.bit_rhythm.auth_service.token.dto.response.ServiceTokenResponse;
import com.bit_rhythm.auth_service.token.dto.response.TokenIntrospectionResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * HTTP-level tests of the OAuth2-style endpoints (token, introspection, JWKS).
 * They do not need the Spring context, the database or the shared core library.
 */
@ExtendWith(MockitoExtension.class)
class OAuth2EndpointsTest {

    @Mock private ServiceClientAuthenticator authenticator;
    @Mock private ServiceTokenService serviceTokenService;
    @Mock private TokenIntrospectionService introspectionService;

    private MockMvc tokenMvc;
    private MockMvc introspectMvc;

    @BeforeEach
    void setUp() {
        tokenMvc = MockMvcBuilders.standaloneSetup(new ServiceTokenController(authenticator, serviceTokenService))
                .setControllerAdvice(new OAuth2ExceptionHandler()).build();
        introspectMvc = MockMvcBuilders.standaloneSetup(new IntrospectionController(authenticator, introspectionService))
                .setControllerAdvice(new OAuth2ExceptionHandler()).build();
    }

    // ===================================================================== POST /api/auth/token

    @Nested
    class TokenEndpoint {

        @Test
        void clientCredentialsGrantReturnsTokenWithNoStoreHeaders() throws Exception {
            ServiceClient client = TestFixtures.serviceClient("orders", "auth-service");
            when(authenticator.authenticate(eq("Basic abc"), isNull(), isNull())).thenReturn(client);
            when(serviceTokenService.issueToken(client, "orders:read", "auth-service"))
                    .thenReturn(new ServiceTokenResponse("jwt", "Bearer", 300, "orders:read"));

            tokenMvc.perform(post("/api/auth/token")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .header(HttpHeaders.AUTHORIZATION, "Basic abc")
                            .param("grant_type", "client_credentials")
                            .param("scope", "orders:read")
                            .param("audience", "auth-service"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.access_token").value("jwt"))
                    .andExpect(jsonPath("$.token_type").value("Bearer"))
                    .andExpect(jsonPath("$.expires_in").value(300))
                    .andExpect(jsonPath("$.scope").value("orders:read"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"));
        }

        @Test
        void credentialsInFormBodyAreForwardedToTheAuthenticator() throws Exception {
            ServiceClient client = TestFixtures.serviceClient("orders", "auth-service");
            when(authenticator.authenticate(isNull(), eq("orders"), eq("s3cret"))).thenReturn(client);
            when(serviceTokenService.issueToken(eq(client), isNull(), isNull()))
                    .thenReturn(new ServiceTokenResponse("jwt", "Bearer", 300, ""));

            tokenMvc.perform(post("/api/auth/token")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("grant_type", "client_credentials")
                            .param("client_id", "orders")
                            .param("client_secret", "s3cret"))
                    .andExpect(status().isOk());
        }

        @Test
        void missingGrantTypeIsUnsupportedAndClientIsNeverAuthenticated() throws Exception {
            tokenMvc.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("unsupported_grant_type"))
                    .andExpect(jsonPath("$.error_description").exists());
            verifyNoInteractions(authenticator, serviceTokenService);
        }

        @Test
        void otherGrantTypesAreRejected() throws Exception {
            for (String grant : List.of("password", "authorization_code", "refresh_token", "CLIENT_CREDENTIALS")) {
                tokenMvc.perform(post("/api/auth/token")
                                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                .param("grant_type", grant))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.error").value("unsupported_grant_type"));
            }
            verifyNoInteractions(authenticator);
        }

        @Test
        void failedClientAuthenticationIs401WithBasicChallenge() throws Exception {
            when(authenticator.authenticate(any(), any(), any())).thenThrow(OAuth2Exception.invalidClient());

            tokenMvc.perform(post("/api/auth/token")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("grant_type", "client_credentials"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("invalid_client"))
                    .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"auth-service\""))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        }

        @Test
        void invalidScopeIs400WithoutAuthChallenge() throws Exception {
            ServiceClient client = TestFixtures.serviceClient("orders", "auth-service");
            when(authenticator.authenticate(any(), any(), any())).thenReturn(client);
            when(serviceTokenService.issueToken(any(), any(), any())).thenThrow(OAuth2Exception.invalidScope("nope"));

            tokenMvc.perform(post("/api/auth/token")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("grant_type", "client_credentials")
                            .param("scope", "admin"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid_scope"))
                    .andExpect(jsonPath("$.error_description").value("nope"))
                    .andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
        }

        @Test
        void invalidTargetIs400() throws Exception {
            ServiceClient client = TestFixtures.serviceClient("orders", "auth-service");
            when(authenticator.authenticate(any(), any(), any())).thenReturn(client);
            when(serviceTokenService.issueToken(any(), any(), any())).thenThrow(OAuth2Exception.invalidTarget("bad aud"));

            tokenMvc.perform(post("/api/auth/token")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("grant_type", "client_credentials"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid_target"));
        }

        @Test
        void jsonBodyIsNotAcceptedOnlyFormEncoding() throws Exception {
            tokenMvc.perform(post("/api/auth/token")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"grant_type\":\"client_credentials\"}"))
                    .andExpect(status().isUnsupportedMediaType());
        }

        @Test
        void getIsNotAllowed() throws Exception {
            tokenMvc.perform(get("/api/auth/token")).andExpect(status().isMethodNotAllowed());
        }
    }

    // ===================================================================== POST /api/auth/token/introspect

    @Nested
    class IntrospectionEndpoint {

        @Test
        void activeTokenReturnsRfc7662Fields() throws Exception {
            when(introspectionService.introspect("tok")).thenReturn(new TokenIntrospectionResponse(
                    true, "orders:read", "orders", "service", "orders", List.of("auth-service"),
                    "http://auth-service", 100L, 200L, "jti-1"));

            introspectMvc.perform(post("/api/auth/token/introspect")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .header(HttpHeaders.AUTHORIZATION, "Basic abc")
                            .param("token", "tok"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.active").value(true))
                    .andExpect(jsonPath("$.client_id").value("orders"))
                    .andExpect(jsonPath("$.token_type").value("service"))
                    .andExpect(jsonPath("$.scope").value("orders:read"))
                    .andExpect(jsonPath("$.aud[0]").value("auth-service"))
                    .andExpect(jsonPath("$.exp").value(200))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
            verify(authenticator).authenticate(eq("Basic abc"), isNull(), isNull());
        }

        @Test
        void inactiveTokenIs200WithOnlyActiveFalse() throws Exception {
            when(introspectionService.introspect("bad")).thenReturn(TokenIntrospectionResponse.inactive());

            introspectMvc.perform(post("/api/auth/token/introspect")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("client_id", "orders").param("client_secret", "s3cret")
                            .param("token", "bad"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.active").value(false))
                    .andExpect(jsonPath("$.sub").doesNotExist())
                    .andExpect(jsonPath("$.scope").doesNotExist());
        }

        @Test
        void missingOrBlankTokenIsInvalidRequest() throws Exception {
            introspectMvc.perform(post("/api/auth/token/introspect")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid_request"));

            introspectMvc.perform(post("/api/auth/token/introspect")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("token", "   "))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid_request"));
            verifyNoInteractions(introspectionService);
        }

        @Test
        void unauthenticatedCallerIs401AndTokenIsNotInspected() throws Exception {
            when(authenticator.authenticate(any(), any(), any())).thenThrow(OAuth2Exception.invalidClient());

            introspectMvc.perform(post("/api/auth/token/introspect")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("token", "tok"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("invalid_client"))
                    .andExpect(header().exists(HttpHeaders.WWW_AUTHENTICATE));
            verifyNoInteractions(introspectionService);
        }

        @Test
        void clientIsAuthenticatedBeforeTheMissingTokenCheck() throws Exception {
            when(authenticator.authenticate(any(), any(), any())).thenThrow(OAuth2Exception.invalidClient());

            introspectMvc.perform(post("/api/auth/token/introspect")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ===================================================================== GET /.well-known/jwks.json

    @Nested
    class JwksEndpoint {

        @Test
        void publishesPublicKeysWithPublicCacheHeader() throws Exception {
            SigningKeyService keys = new SigningKeyService(TestFixtures.signingProps());
            MockMvc jwksMvc = MockMvcBuilders.standaloneSetup(new JwksController(keys)).build();

            jwksMvc.perform(get("/.well-known/jwks.json"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.keys.length()").value(1))
                    .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
                    .andExpect(jsonPath("$.keys[0].alg").value("RS256"))
                    .andExpect(jsonPath("$.keys[0].kid").value("auth-key-1"))
                    .andExpect(jsonPath("$.keys[0].n").isNotEmpty())
                    .andExpect(jsonPath("$.keys[0].d").doesNotExist())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=300")))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")));
        }

        @Test
        void listsRetiredKeysDuringRotation() throws Exception {
            var retiredPair = TestFixtures.rsaKeyPair();
            TokenSigningProperties props = TestFixtures.signingProps(TestFixtures.ISSUER, "bit-rhythm-api",
                    "auth-service", "auth-key-2", null, null,
                    List.of(new TokenSigningProperties.RetiredKey("auth-key-1", TestFixtures.publicPem(retiredPair))));
            MockMvc jwksMvc = MockMvcBuilders.standaloneSetup(new JwksController(new SigningKeyService(props))).build();

            jwksMvc.perform(get("/.well-known/jwks.json"))
                    .andExpect(jsonPath("$.keys.length()").value(2))
                    .andExpect(jsonPath("$.keys[0].kid").value("auth-key-2"))
                    .andExpect(jsonPath("$.keys[1].kid").value("auth-key-1"));
        }
    }
}
