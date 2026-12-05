package com.bit_rhythm.user_service.support;

import com.bit_rhythm.core.common.CommonEnums;
import com.bit_rhythm.user_service.block.UserBlock;
import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.common.exception.UserException;
import com.bit_rhythm.user_service.config.UserProperties;
import com.bit_rhythm.user_service.follow.Follow;
import com.bit_rhythm.user_service.profile.ProfileStatus;
import com.bit_rhythm.user_service.profile.UserProfile;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.mockito.Mockito;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** Shared builders for the unit tests. No Spring context, no database. */
public final class TestFixtures {

    public static final Integer NOT_DELETED = CommonEnums.DeletedStatus.NOT_DELETED.getCode();
    public static final long MAX_AVATAR_BYTES = 2_097_152L;
    public static final int MAX_PAGE_SIZE = 50;

    private TestFixtures() {
    }

    /** Same values as application.yml. */
    public static UserProperties properties() {
        return new UserProperties(
                new UserProperties.Avatar("user-assets", MAX_AVATAR_BYTES,
                        List.of("image/jpeg", "image/png", "image/webp", "image/gif"), Duration.ofMinutes(5)),
                new UserProperties.Minio("http://minio:9000", "http://localhost:9000", "ak", "sk"),
                new UserProperties.Topics("notification.events", "auth.events", "user.events"),
                new UserProperties.Kafka(5, Duration.ofSeconds(1), Duration.ofSeconds(30)),
                new UserProperties.Pagination(MAX_PAGE_SIZE));
    }

    /** A mocked transaction manager: the real TransactionTemplate runs the callback, rollback can be verified. */
    public static PlatformTransactionManager txManager() {
        PlatformTransactionManager tm = Mockito.mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return tm;
    }

    public static TransactionTemplate txTemplate(PlatformTransactionManager tm) {
        return new TransactionTemplate(tm);
    }

    public static UserProfile profile(long userId) {
        return profile(userId, "user" + userId);
    }

    public static UserProfile profile(long userId, String displayName) {
        UserProfile p = new UserProfile(userId, displayName, displayName + "@example.com");
        p.setId(userId);
        return p;
    }

    public static UserProfile profile(long userId, ProfileStatus status) {
        UserProfile p = profile(userId);
        p.setStatus(status);
        return p;
    }

    public static Follow follow(long id, long followerId, long followeeId) {
        Follow f = new Follow(followerId, followeeId);
        f.setId(id);
        ReflectionTestUtils.setField(f, "createdAt", Instant.parse("2026-11-01T00:00:00Z").plusSeconds(id));
        return f;
    }

    public static UserBlock block(long id, long blockerId, long blockedId) {
        UserBlock b = new UserBlock(blockerId, blockedId);
        b.setId(id);
        return b;
    }

    public static Jwt jwt(long userId, String email) {
        Jwt.Builder builder = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(String.valueOf(userId))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60));
        if (email != null) {
            builder.claim("email", email);
        }
        return builder.build();
    }

    public static void assertUserError(ThrowingCallable call, UserErrorCode expected) {
        assertThatThrownBy(call)
                .isInstanceOf(UserException.class)
                .extracting("errorCode")
                .isEqualTo(expected);
    }
}
