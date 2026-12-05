package com.bit_rhythm.auth_service;

import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.config.TokenSigningProperties;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.rbac.Role;
import com.bit_rhythm.auth_service.token.ServiceClient;
import com.bit_rhythm.auth_service.token.ServiceClientRepository;
import com.bit_rhythm.auth_service.token.dto.response.ServiceClientResponse;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.core.common.CommonEnums;

import java.lang.reflect.Field;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Shared builders for the test suite. Everything here is plain Java (no Spring context). */
public final class TestFixtures {

    public static final Integer NOT_DELETED = CommonEnums.DeletedStatus.NOT_DELETED.getCode();
    public static final Integer DELETED = CommonEnums.DeletedStatus.DELETED.getCode();

    public static final String ISSUER = "http://auth-service";
    public static final String USER_AUDIENCE = "bit-rhythm-api";
    public static final String SELF_AUDIENCE = "auth-service";
    public static final String KEY_ID = "auth-key-1";

    private TestFixtures() {
    }

    // ------------------------------------------------------------------ entities

    /** Active, verified, not deleted user with an (empty, mutable) role set. */
    public static User user(Long id, String username, String email) {
        User user = User.builder()
                .id(id)
                .username(username)
                .email(email)
                .passwordHash("stored-hash")
                .status(UserStatus.ACTIVE.name())
                .emailVerified(true)
                .mfaEnabled(false)
                .failedLoginAttempts(0)
                .version(0L)
                .roles(new HashSet<>())
                .build();
        user.setIsDeleted(NOT_DELETED);
        return user;
    }

    public static User alice() {
        return user(42L, "alice", "alice@example.com");
    }

    public static Permission permission(Long id, String name, long priority) {
        Permission permission = new Permission();
        permission.setId(id);
        permission.setName(name);
        permission.setPriority(priority);
        permission.setDescription("desc " + name);
        permission.setIsDeleted(NOT_DELETED);
        return stamp(permission);
    }

    public static Role role(Long id, String name, long priority, Permission... permissions) {
        Role role = new Role();
        role.setId(id);
        role.setName(name);
        role.setPriority(priority);
        role.setDescription("desc " + name);
        role.setIsDeleted(NOT_DELETED);
        role.setPermissions(new HashSet<>(List.of(permissions)));
        return role;
    }

    /** A service client with the given scopes / audiences (space separated). */
    public static ServiceClientResponse serviceClientResponse(String clientId, String audiences, Permission... scopes) {
        ServiceClient client = new ServiceClient();
        client.setClientId(clientId);
        client.setClientSecretHash("secret-hash");
        client.setAllowedAudiences(audiences);
        client.setScopes(Set.of(scopes));
        client.setIsActive(true);
        client.setIsDeleted(NOT_DELETED);
        return ServiceClientResponse.from(client);
    }

    public static ServiceClient serviceClient(String clientId, String audiences, Permission... scopes) {
        ServiceClient client = new ServiceClient();
        client.setClientId(clientId);
        client.setClientSecretHash("secret-hash");
        client.setAllowedAudiences(audiences);
        client.setScopes(Set.of(scopes));
        client.setIsActive(true);
        client.setIsDeleted(NOT_DELETED);
        return client;
    }

    /**
     * Sets createdAt / updatedAt on a BaseEntity (they are normally filled by JPA auditing).
     * Done reflectively so the tests do not depend on the exact BaseEntity API.
     */
    public static <T> T stamp(T entity) {
        setTimestamp(entity, "createdAt");
        setTimestamp(entity, "updatedAt");
        return entity;
    }

    private static void setTimestamp(Object target, String fieldName) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                Class<?> fieldType = field.getType();
                Object value = null;
                if (fieldType == LocalDateTime.class) value = LocalDateTime.now();
                else if (fieldType == Instant.class) value = Instant.now();
                else if (fieldType == OffsetDateTime.class) value = OffsetDateTime.now();
                else if (fieldType == ZonedDateTime.class) value = ZonedDateTime.now();
                else if (fieldType == Date.class) value = new Date();
                else if (fieldType == String.class) value = Instant.now().toString();
                if (value != null) {
                    field.set(target, value);
                }
                return;
            } catch (NoSuchFieldException ignored) {
                // look in the superclass
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ------------------------------------------------------------------ signing config / keys

    public static TokenSigningProperties signingProps() {
        return signingProps(ISSUER, USER_AUDIENCE, SELF_AUDIENCE, KEY_ID, null, null, List.of());
    }

    public static TokenSigningProperties signingProps(String issuer, String userAudience, String selfAudience,
                                                      String keyId, String privateKey, String publicKey,
                                                      List<TokenSigningProperties.RetiredKey> retired) {
        return new TokenSigningProperties(issuer, userAudience, selfAudience,
                Duration.ofMinutes(5), Duration.ofSeconds(30), keyId, privateKey, publicKey, retired);
    }

    public static KeyPair rsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String privatePem(KeyPair pair) {
        return pem("PRIVATE KEY", pair.getPrivate().getEncoded());
    }

    public static String publicPem(KeyPair pair) {
        return pem("PUBLIC KEY", pair.getPublic().getEncoded());
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der)
                + "\n-----END " + type + "-----";
    }
}
