package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.config.TokenSigningProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SigningKeyServiceTest {

    private static KeyPair pair;
    private static KeyPair otherPair;

    @BeforeAll
    static void keys() {
        pair = TestFixtures.rsaKeyPair();
        otherPair = TestFixtures.rsaKeyPair();
    }

    private static TokenSigningProperties props(String priv, String pub, List<TokenSigningProperties.RetiredKey> retired) {
        return TestFixtures.signingProps(TestFixtures.ISSUER, TestFixtures.USER_AUDIENCE, TestFixtures.SELF_AUDIENCE,
                "auth-key-1", priv, pub, retired);
    }

    @Test
    void generatesEphemeralKeyPairWhenNothingIsConfigured() {
        SigningKeyService service = new SigningKeyService(props(null, null, List.of()));

        assertEquals("auth-key-1", service.getActiveKeyId());
        assertNotNull(service.getSigningKey());
        assertTrue(service.findVerificationKey("auth-key-1").isPresent());
    }

    @Test
    void blankKeysAlsoFallBackToEphemeralKeyPair() {
        SigningKeyService service = new SigningKeyService(props("  ", "", List.of()));
        assertTrue(service.findVerificationKey("auth-key-1").isPresent());
    }

    @Test
    void onlyPrivateKeyConfiguredFallsBackToEphemeralPair() {
        SigningKeyService service = new SigningKeyService(props(TestFixtures.privatePem(pair), null, List.of()));
        RSAPublicKey active = (RSAPublicKey) service.findVerificationKey("auth-key-1").orElseThrow();
        // the configured private key is ignored: the generated pair is used instead
        assertNotEquals(((RSAPublicKey) pair.getPublic()).getModulus(), active.getModulus());
    }

    @Test
    void loadsConfiguredPemKeyPair() {
        SigningKeyService service = new SigningKeyService(
                props(TestFixtures.privatePem(pair), TestFixtures.publicPem(pair), List.of()));

        RSAPublicKey active = (RSAPublicKey) service.findVerificationKey("auth-key-1").orElseThrow();
        assertEquals(((RSAPublicKey) pair.getPublic()).getModulus(), active.getModulus());
        assertEquals(pair.getPrivate(), service.getSigningKey());
    }

    @Test
    void acceptsPemWithLiteralBackslashNFromEnvironmentVariables() {
        String priv = TestFixtures.privatePem(pair).replace("\n", "\\n");
        String pub = TestFixtures.publicPem(pair).replace("\n", "\\n");

        SigningKeyService service = new SigningKeyService(props(priv, pub, List.of()));

        assertTrue(service.findVerificationKey("auth-key-1").isPresent());
    }

    @Test
    void rejectsMismatchedKeyPair() {
        assertThrows(IllegalStateException.class, () -> new SigningKeyService(
                props(TestFixtures.privatePem(pair), TestFixtures.publicPem(otherPair), List.of())));
    }

    @Test
    void rejectsMalformedPrivateKey() {
        assertThrows(IllegalArgumentException.class, () -> new SigningKeyService(
                props("not-a-key", TestFixtures.publicPem(pair), List.of())));
    }

    @Test
    void rejectsMalformedPublicKey() {
        assertThrows(IllegalArgumentException.class, () -> new SigningKeyService(
                props(TestFixtures.privatePem(pair), "garbage!!", List.of())));
    }

    @Test
    void retiredKeysStayAvailableForVerification() {
        var retired = new TokenSigningProperties.RetiredKey("auth-key-0", TestFixtures.publicPem(otherPair));
        SigningKeyService service = new SigningKeyService(props(null, null, List.of(retired)));

        RSAPublicKey old = (RSAPublicKey) service.findVerificationKey("auth-key-0").orElseThrow();
        assertEquals(((RSAPublicKey) otherPair.getPublic()).getModulus(), old.getModulus());
        assertTrue(service.findVerificationKey("auth-key-1").isPresent());
    }

    @Test
    void retiredKeyWithTheActiveIdDoesNotReplaceTheActiveKey() {
        var retired = new TokenSigningProperties.RetiredKey("auth-key-1", TestFixtures.publicPem(otherPair));
        SigningKeyService service = new SigningKeyService(
                props(TestFixtures.privatePem(pair), TestFixtures.publicPem(pair), List.of(retired)));

        RSAPublicKey active = (RSAPublicKey) service.findVerificationKey("auth-key-1").orElseThrow();
        assertEquals(((RSAPublicKey) pair.getPublic()).getModulus(), active.getModulus());
        assertEquals(1, ((List<?>) service.jwks().get("keys")).size());
    }

    @Test
    void malformedRetiredKeyFailsStartup() {
        var retired = new TokenSigningProperties.RetiredKey("auth-key-0", "bad");
        assertThrows(IllegalArgumentException.class, () -> new SigningKeyService(props(null, null, List.of(retired))));
    }

    @Test
    void unknownOrNullKeyIdHasNoVerificationKey() {
        SigningKeyService service = new SigningKeyService(props(null, null, List.of()));
        assertTrue(service.findVerificationKey("nope").isEmpty());
        assertTrue(service.findVerificationKey(null).isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void jwksExposesPublicKeyMaterialOnly() {
        SigningKeyService service = new SigningKeyService(
                props(TestFixtures.privatePem(pair), TestFixtures.publicPem(pair), List.of()));

        List<Map<String, Object>> keys = (List<Map<String, Object>>) service.jwks().get("keys");

        assertEquals(1, keys.size());
        Map<String, Object> jwk = keys.get(0);
        assertEquals("RSA", jwk.get("kty"));
        assertEquals("sig", jwk.get("use"));
        assertEquals("RS256", jwk.get("alg"));
        assertEquals("auth-key-1", jwk.get("kid"));
        assertEquals("AQAB", jwk.get("e"));                       // exponent 65537
        BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode((String) jwk.get("n")));
        assertEquals(((RSAPublicKey) pair.getPublic()).getModulus(), modulus);
        assertFalse(jwk.containsKey("d"));
        assertFalse(jwk.containsKey("p"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void jwksListsActiveKeyFirstThenRetired() {
        var retired = new TokenSigningProperties.RetiredKey("auth-key-0", TestFixtures.publicPem(otherPair));
        SigningKeyService service = new SigningKeyService(props(null, null, List.of(retired)));

        List<Map<String, Object>> keys = (List<Map<String, Object>>) service.jwks().get("keys");

        assertEquals(List.of("auth-key-1", "auth-key-0"), keys.stream().map(k -> k.get("kid")).toList());
    }
}
