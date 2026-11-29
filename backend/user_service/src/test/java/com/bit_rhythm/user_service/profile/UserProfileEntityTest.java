package com.bit_rhythm.user_service.profile;

import com.bit_rhythm.user_service.profile.dto.ProfileResponse;
import com.bit_rhythm.user_service.profile.dto.PublicProfileResponse;
import com.bit_rhythm.user_service.profile.dto.UpdateProfileRequest;
import com.bit_rhythm.user_service.profile.dto.UserSummary;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UserProfileEntityTest {

    @Test
    void newProfile_hasSafeDefaults() {
        UserProfile p = new UserProfile(5L, "Ann", "ann@example.com");

        assertThat(p.getUserId()).isEqualTo(5L);
        assertThat(p.getStatus()).isEqualTo(ProfileStatus.ACTIVE);
        assertThat(p.isVerified()).isFalse();
        assertThat(p.getFollowerCount()).isZero();
        assertThat(p.getFollowingCount()).isZero();
        assertThat(p.getAvatarKey()).isNull();
    }

    @Test
    void update_copiesExactlyThreeFields() {
        UserProfile p = new UserProfile(5L, "Ann", "ann@example.com");
        p.setAvatarKey("k");

        p.update(new UpdateProfileRequest("Bea", "bio", "VN"));

        assertThat(p.getDisplayName()).isEqualTo("Bea");
        assertThat(p.getBio()).isEqualTo("bio");
        assertThat(p.getCountry()).isEqualTo("VN");
        assertThat(p.getEmail()).isEqualTo("ann@example.com");
        assertThat(p.getAvatarKey()).isEqualTo("k");
    }

    @Test
    void onCreate_setsCreatedAndUpdatedAtToTheSameInstant() {
        UserProfile p = new UserProfile(5L, "Ann", null);
        p.onCreate();
        assertThat(p.getCreatedAt()).isNotNull().isEqualTo(p.getUpdatedAt());
    }

    @Test
    void onUpdate_movesUpdatedAtForward_butNotCreatedAt() throws Exception {
        UserProfile p = new UserProfile(5L, "Ann", null);
        p.onCreate();
        var created = p.getCreatedAt();
        Thread.sleep(2);
        p.onUpdate();
        assertThat(p.getCreatedAt()).isEqualTo(created);
        assertThat(p.getUpdatedAt()).isAfter(created);
    }

    @Test
    void dtoMappers() {
        UserProfile p = new UserProfile(5L, "Ann", "ann@example.com");
        p.setBio("b");
        p.setCountry("VN");
        p.setVerified(true);
        p.setFollowerCount(2);
        p.setFollowingCount(3);

        ProfileResponse mine = ProfileResponse.from(p, "url");
        assertThat(mine).isEqualTo(new ProfileResponse(5L, "Ann", "b", "VN", "url", true, 2, 3));

        PublicProfileResponse pub = PublicProfileResponse.from(p, "url", true);
        assertThat(pub).isEqualTo(new PublicProfileResponse(5L, "Ann", "b", "VN", "url", true, 2L, 3L, true, false));

        UserSummary s = UserSummary.from(p, null);
        assertThat(s).isEqualTo(new UserSummary(5L, "Ann", "ann@example.com", null, true));
    }
}
