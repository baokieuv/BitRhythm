package com.bit_rhythm.user_service.config;

import io.minio.MinioClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.bit_rhythm.user_service.support.TestFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MinioConfigTest {

    private final MinioConfig config = new MinioConfig();

    private UserProperties with(UserProperties.Minio minio) {
        UserProperties base = properties();
        return new UserProperties(base.avatar(), minio, base.topics(), base.kafka(), base.pagination());
    }

    @Test
    void validProperties_buildBothClients() {
        UserProperties props = properties();
        assertThat(config.minioClient(props)).isNotNull();
        assertThat(config.minioPublicClient(props)).isNotNull();
    }

    @Test
    void theTwoClientsAreDifferentObjects() {
        UserProperties props = properties();
        MinioClient internal = config.minioClient(props);
        MinioClient pub = config.minioPublicClient(props);
        assertThat(internal).isNotSameAs(pub);
    }

    @Test
    void endpointWithSurroundingSpaces_isTrimmed() {
        UserProperties props = with(new UserProperties.Minio("  http://minio:9000  ", "  http://localhost:9000 ", "ak", "sk"));
        assertThat(config.minioClient(props)).isNotNull();
        assertThat(config.minioPublicClient(props)).isNotNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingEndpoint_failsAtStartup_withTheNameOfTheProperty(String value) {
        UserProperties props = with(new UserProperties.Minio(value, "http://localhost:9000", "ak", "sk"));
        assertThatThrownBy(() -> config.minioClient(props))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("user.minio.endpoint");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingPublicEndpoint_failsAtStartup(String value) {
        UserProperties props = with(new UserProperties.Minio("http://minio:9000", value, "ak", "sk"));
        assertThatThrownBy(() -> config.minioPublicClient(props))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("user.minio.public-endpoint");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingAccessKey_failsAtStartup(String value) {
        UserProperties props = with(new UserProperties.Minio("http://minio:9000", "http://localhost:9000", value, "sk"));
        assertThatThrownBy(() -> config.minioClient(props))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("user.minio.access-key");
        assertThatThrownBy(() -> config.minioPublicClient(props))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("user.minio.access-key");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingSecretKey_failsAtStartup(String value) {
        UserProperties props = with(new UserProperties.Minio("http://minio:9000", "http://localhost:9000", "ak", value));
        assertThatThrownBy(() -> config.minioClient(props))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("user.minio.secret-key");
    }
}
