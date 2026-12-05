package com.bit_rhythm.auth_service.common;

import com.bit_rhythm.auth_service.common.exception.OAuth2Exception;
import com.bit_rhythm.auth_service.common.util.ClientIpResolver;
import com.bit_rhythm.auth_service.common.util.CryptoService;
import com.bit_rhythm.auth_service.common.util.HashUtil;
import com.bit_rhythm.auth_service.common.util.ScopeUtils;
import com.bit_rhythm.auth_service.common.util.TokenGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Pure-Java helpers: hashing, token generation, scope parsing, client IP, OAuth2 error factories. */
class UtilTests {

    @Nested
    class HashUtilTest {
        @Test
        void sha256MatchesKnownVector() {
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                    HashUtil.sha256("abc"));
        }

        @Test
        void sha256OfEmptyStringIsTheWellKnownConstant() {
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                    HashUtil.sha256(""));
        }

        @Test
        void outputIsLowercaseHexOfFixedLength() {
            String hash = HashUtil.sha256("any value, including üñíçødé");
            assertEquals(64, hash.length());
            assertTrue(hash.matches("[0-9a-f]{64}"));
        }

        @Test
        void isDeterministicAndInputSensitive() {
            assertEquals(HashUtil.sha256("x"), HashUtil.sha256("x"));
            assertNotEquals(HashUtil.sha256("x"), HashUtil.sha256("X"));
        }
    }

    @Nested
    class CryptoServiceTest {
        private final CryptoService crypto = new CryptoService();

        @Test
        void hashTokenDelegatesToSha256() {
            assertEquals(HashUtil.sha256("token"), crypto.hashToken("token"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" ", "\t", "\n"})
        void hashTokenRejectsNullAndBlank(String value) {
            assertThrows(IllegalArgumentException.class, () -> crypto.hashToken(value));
        }

        @Test
        void matchesIsTrueForTheSameToken() {
            assertTrue(crypto.matches("raw", crypto.hashToken("raw")));
        }

        @Test
        void matchesIsFalseForADifferentToken() {
            assertFalse(crypto.matches("other", crypto.hashToken("raw")));
        }

        @Test
        void matchesIsFalseWhenEitherSideIsNull() {
            assertFalse(crypto.matches(null, crypto.hashToken("raw")));
            assertFalse(crypto.matches("raw", null));
            assertFalse(crypto.matches(null, null));
        }

        @Test
        void matchesIsCaseSensitiveOnTheHash() {
            String upper = crypto.hashToken("raw").toUpperCase();
            assertFalse(crypto.matches("raw", upper));
        }
    }

    @Nested
    class TokenGeneratorTest {
        @Test
        void refreshTokenIsUrlSafeBase64Of64Bytes() {
            String token = TokenGenerator.generateRefreshToken();
            assertEquals(86, token.length());
            assertTrue(token.matches("[A-Za-z0-9_-]+"));
        }

        @Test
        void refreshTokensAreUnique() {
            Set<String> tokens = new HashSet<>();
            for (int i = 0; i < 1_000; i++) {
                assertTrue(tokens.add(TokenGenerator.generateRefreshToken()));
            }
        }

        @Test
        void familyIdIsAlwaysPositive() {
            for (int i = 0; i < 10_000; i++) {
                assertTrue(TokenGenerator.generateFamilyId() > 0);
            }
        }
    }

    @Nested
    class ScopeUtilsTest {
        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"   ", "\t\n"})
        void parseOfNullOrBlankIsEmpty(String value) {
            assertEquals(List.of(), ScopeUtils.parse(value));
        }

        @Test
        void parseSplitsOnAnyWhitespaceRun() {
            assertEquals(List.of("a:read", "b:write", "c"), ScopeUtils.parse("  a:read \t b:write\nc  "));
        }

        @Test
        void parseKeepsFirstOccurrenceOrderAndDropsDuplicates() {
            assertEquals(List.of("b", "a", "c"), ScopeUtils.parse("b a b c a"));
        }

        @Test
        void joinUsesSingleSpaces() {
            assertEquals("a b c", ScopeUtils.join(List.of("a", "b", "c")));
        }

        @Test
        void joinOfEmptyIsEmptyString() {
            assertEquals("", ScopeUtils.join(List.of()));
        }

        @Test
        void parseAndJoinRoundTrip() {
            assertEquals("x y z", ScopeUtils.join(ScopeUtils.parse(" x  y z ")));
        }
    }

    @Nested
    class ClientIpResolverTest {
        @Test
        void returnsRemoteAddress() {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setRemoteAddr("203.0.113.9");
            assertEquals("203.0.113.9", ClientIpResolver.resolve(request));
        }

        @Test
        void ignoresSpoofableForwardedHeader() {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setRemoteAddr("10.0.0.1");
            request.addHeader("X-Forwarded-For", "6.6.6.6");
            assertEquals("10.0.0.1", ClientIpResolver.resolve(request));
        }

        @Test
        void nullRequestGivesNull() {
            assertNull(ClientIpResolver.resolve(null));
        }
    }

    @Nested
    class OAuth2ExceptionTest {
        @Test
        void invalidClientIs401() {
            OAuth2Exception ex = OAuth2Exception.invalidClient();
            assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatus());
            assertEquals("invalid_client", ex.getError());
        }

        @Test
        void invalidRequestIs400WithDescription() {
            OAuth2Exception ex = OAuth2Exception.invalidRequest("token is required");
            assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
            assertEquals("invalid_request", ex.getError());
            assertEquals("token is required", ex.getMessage());
        }

        @Test
        void invalidScopeAndTargetAre400() {
            assertEquals("invalid_scope", OAuth2Exception.invalidScope("x").getError());
            assertEquals(HttpStatus.BAD_REQUEST, OAuth2Exception.invalidScope("x").getStatus());
            assertEquals("invalid_target", OAuth2Exception.invalidTarget("x").getError());
            assertEquals(HttpStatus.BAD_REQUEST, OAuth2Exception.invalidTarget("x").getStatus());
        }

        @Test
        void unsupportedGrantTypeIs400() {
            OAuth2Exception ex = OAuth2Exception.unsupportedGrantType();
            assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
            assertEquals("unsupported_grant_type", ex.getError());
        }
    }
}
