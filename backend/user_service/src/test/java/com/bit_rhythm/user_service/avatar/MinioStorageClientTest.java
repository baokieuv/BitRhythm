package com.bit_rhythm.user_service.avatar;

import com.bit_rhythm.user_service.avatar.storage.MinioStorageClient;
import com.bit_rhythm.user_service.avatar.storage.StoredObject;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.http.Method;
import io.minio.messages.ErrorResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MinioStorageClientTest {

    @Mock MinioClient internalClient;
    @Mock MinioClient publicClient;
    MinioStorageClient client;

    @BeforeEach
    void setUp() {
        client = new MinioStorageClient(internalClient, publicClient, "user-assets", "http://localhost:9000");
    }

    private static ErrorResponseException errorWithCode(String code) {
        ErrorResponse er = new ErrorResponse(code, "msg", "user-assets", "k", "res", "reqId", "hostId");
        return new ErrorResponseException(er, null, null);
    }

    // ---------------------------------------------------------------- presignUpload

    @Test
    void presignUpload_usesThePublicClient_putMethod_bucketKeyAndTtlInSeconds() throws Exception {
        when(publicClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class))).thenReturn("http://localhost:9000/signed");

        String url = client.presignUpload("avatars/1/a.png", "image/png", Duration.ofMinutes(5));

        assertThat(url).isEqualTo("http://localhost:9000/signed");
        ArgumentCaptor<GetPresignedObjectUrlArgs> c = ArgumentCaptor.forClass(GetPresignedObjectUrlArgs.class);
        verify(publicClient).getPresignedObjectUrl(c.capture());
        assertThat(c.getValue().method()).isEqualTo(Method.PUT);
        assertThat(c.getValue().bucket()).isEqualTo("user-assets");
        assertThat(c.getValue().object()).isEqualTo("avatars/1/a.png");
        assertThat(c.getValue().expiry()).isEqualTo(300);
    }

    @Test
    void presignUpload_neverTouchesTheInternalClient() throws Exception {
        when(publicClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class))).thenReturn("x");
        client.presignUpload("k", "image/png", Duration.ofSeconds(30));
        org.mockito.Mockito.verifyNoInteractions(internalClient);
    }

    @Test
    void presignUpload_sdkFailure_isWrappedInIllegalState() throws Exception {
        when(publicClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class))).thenThrow(new IOException("boom"));

        assertThatThrownBy(() -> client.presignUpload("avatars/1/a.png", "image/png", Duration.ofMinutes(5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("avatars/1/a.png")
                .hasCauseInstanceOf(IOException.class);
    }

    // ---------------------------------------------------------------- stat

    @Test
    void stat_existingObject_returnsSizeAndContentType() throws Exception {
        StatObjectResponse response = mock(StatObjectResponse.class);
        when(response.size()).thenReturn(1234L);
        when(response.contentType()).thenReturn("image/png");
        when(internalClient.statObject(any(StatObjectArgs.class))).thenReturn(response);

        Optional<StoredObject> r = client.stat("avatars/1/a.png");

        assertThat(r).contains(new StoredObject(1234L, "image/png"));
        ArgumentCaptor<StatObjectArgs> c = ArgumentCaptor.forClass(StatObjectArgs.class);
        verify(internalClient).statObject(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo("user-assets");
        assertThat(c.getValue().object()).isEqualTo("avatars/1/a.png");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NoSuchKey", "NoSuchObject", "NotFound"})
    void stat_notFoundCodes_returnEmpty(String code) throws Exception {
        ErrorResponseException ex = errorWithCode(code);
        when(internalClient.statObject(any(StatObjectArgs.class))).thenThrow(ex);
        assertThat(client.stat("k")).isEmpty();
    }

    @Test
    void stat_otherServerError_isWrapped() throws Exception {
        ErrorResponseException ex = errorWithCode("AccessDenied");
        when(internalClient.statObject(any(StatObjectArgs.class))).thenThrow(ex);
        assertThatThrownBy(() -> client.stat("k")).isInstanceOf(IllegalStateException.class).hasMessageContaining("k");
    }

    @Test
    void stat_errorWithoutBody_isWrapped_notTreatedAsNotFound() throws Exception {
        ErrorResponseException e = mock(ErrorResponseException.class);
        when(e.errorResponse()).thenReturn(null);
        when(internalClient.statObject(any(StatObjectArgs.class))).thenThrow(e);
        assertThatThrownBy(() -> client.stat("k")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void stat_networkFailure_isWrapped() throws Exception {
        when(internalClient.statObject(any(StatObjectArgs.class))).thenThrow(new IOException("connection refused"));
        assertThatThrownBy(() -> client.stat("k")).isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(IOException.class);
    }

    // ---------------------------------------------------------------- delete

    @Test
    void delete_callsRemoveObjectOnTheInternalClient() throws Exception {
        client.delete("avatars/1/a.png");

        ArgumentCaptor<RemoveObjectArgs> c = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(internalClient).removeObject(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo("user-assets");
        assertThat(c.getValue().object()).isEqualTo("avatars/1/a.png");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NoSuchKey", "NoSuchObject", "NotFound"})
    void delete_notFound_isIgnored(String code) throws Exception {
        org.mockito.Mockito.doThrow(errorWithCode(code)).when(internalClient).removeObject(any(RemoveObjectArgs.class));
        assertThatCode(() -> client.delete("k")).doesNotThrowAnyException();
    }

    @Test
    void delete_otherServerError_isWrapped() throws Exception {
        org.mockito.Mockito.doThrow(errorWithCode("InternalError")).when(internalClient).removeObject(any(RemoveObjectArgs.class));
        assertThatThrownBy(() -> client.delete("k")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void delete_networkFailure_isWrapped() throws Exception {
        org.mockito.Mockito.doThrow(new IOException("down")).when(internalClient).removeObject(any(RemoveObjectArgs.class));
        assertThatThrownBy(() -> client.delete("k")).isInstanceOf(IllegalStateException.class);
    }

    // ---------------------------------------------------------------- publicUrl

    @Test
    void publicUrl_nullKey_isNull() {
        assertThat(client.publicUrl(null)).isNull();
    }

    @Test
    void publicUrl_isEndpointSlashBucketSlashKey() {
        assertThat(client.publicUrl("avatars/1/a.png")).isEqualTo("http://localhost:9000/user-assets/avatars/1/a.png");
    }

    @Test
    void publicUrl_trailingSlashOfTheEndpointIsRemoved() {
        MinioStorageClient c = new MinioStorageClient(internalClient, publicClient, "user-assets", "https://cdn.example.com/");
        assertThat(c.publicUrl("avatars/1/a.png")).isEqualTo("https://cdn.example.com/user-assets/avatars/1/a.png");
    }
}
