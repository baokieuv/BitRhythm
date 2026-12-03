package com.bit_rhythm.notification_service.internal;

import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationService;
import com.bit_rhythm.notification_service.core.NotificationType;
import jakarta.servlet.ServletException;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Request mapping + bean validation of POST /internal/notifications (authorization is in SecurityWebTest). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InternalNotificationControllerTest {

    @Mock NotificationService notificationService;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new InternalNotificationController(notificationService))
                .setValidator(validator).build();
    }

    private static final String VALID = """
            {"idempotencyKey":"k-1","type":"PASSWORD_CHANGED",
             "recipient":{"userId":42,"email":"a@b.com","locale":"vi"},
             "data":{"k":"v"}}""";

    private void post(String json) throws Exception {
        mvc.perform(MockMvcRequestBuilders.post("/internal/notifications").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    // ------------------------------------------------------------------ happy

    @Test
    void validRequestIsAcceptedWith202AndNoBody() throws Exception {
        mvc.perform(MockMvcRequestBuilders.post("/internal/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID))
                .andExpect(status().isAccepted())
                .andExpect(content().string(""));
    }

    @Test
    void requestIsMappedToThePipelineWithTheIdempotencyKeyAsEventId() throws Exception {
        post(VALID);

        ArgumentCaptor<NotificationRequest> request = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notificationService).handle(request.capture());
        assertThat(request.getValue().eventId()).isEqualTo("k-1");
        assertThat(request.getValue().type()).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThat(request.getValue().recipient().userId()).isEqualTo(42L);
        assertThat(request.getValue().recipient().email()).isEqualTo("a@b.com");
        assertThat(request.getValue().recipient().locale()).isEqualTo("vi");
        assertThat(request.getValue().data()).containsEntry("k", "v");
        assertThat(request.getValue().source()).isEqualTo("internal-api");
    }

    @Test
    void missingDataBecomesAnEmptyMap() throws Exception {
        post("{\"idempotencyKey\":\"k\",\"type\":\"NEW_FOLLOWER\",\"recipient\":{\"userId\":1}}");

        ArgumentCaptor<NotificationRequest> request = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notificationService).handle(request.capture());
        assertThat(request.getValue().data()).isNotNull().isEmpty();
    }

    @Test
    void emailAndLocaleAreOptional() throws Exception {
        mvc.perform(MockMvcRequestBuilders.post("/internal/notifications").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idempotencyKey\":\"k\",\"type\":\"NEW_FOLLOWER\",\"recipient\":{\"userId\":1}}"))
                .andExpect(status().isAccepted());
    }

    // ------------------------------------------------------------------ validation

    private void assertRejected(String json) throws Exception {
        mvc.perform(MockMvcRequestBuilders.post("/internal/notifications").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(notificationService);
    }

    @Test
    void missingIdempotencyKeyIs400() throws Exception {
        assertRejected("{\"type\":\"PASSWORD_CHANGED\",\"recipient\":{\"userId\":1}}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   "})
    void blankIdempotencyKeyIs400(String key) throws Exception {
        assertRejected("{\"idempotencyKey\":\"" + key + "\",\"type\":\"PASSWORD_CHANGED\",\"recipient\":{\"userId\":1}}");
    }

    @Test
    void missingTypeIs400() throws Exception {
        assertRejected("{\"idempotencyKey\":\"k\",\"recipient\":{\"userId\":1}}");
    }

    @Test
    void unknownTypeIs400() throws Exception {
        assertRejected("{\"idempotencyKey\":\"k\",\"type\":\"NOT_A_TYPE\",\"recipient\":{\"userId\":1}}");
    }

    @Test
    void lowerCaseTypeIs400() throws Exception {
        assertRejected("{\"idempotencyKey\":\"k\",\"type\":\"password_changed\",\"recipient\":{\"userId\":1}}");
    }

    @Test
    void missingRecipientIs400() throws Exception {
        assertRejected("{\"idempotencyKey\":\"k\",\"type\":\"PASSWORD_CHANGED\"}");
    }

    @Test
    void recipientWithoutUserIdIs400() throws Exception {
        assertRejected("{\"idempotencyKey\":\"k\",\"type\":\"PASSWORD_CHANGED\",\"recipient\":{\"email\":\"a@b.com\"}}");
    }

    @Test
    void nonNumericUserIdIs400() throws Exception {
        assertRejected("{\"idempotencyKey\":\"k\",\"type\":\"PASSWORD_CHANGED\",\"recipient\":{\"userId\":\"abc\"}}");
    }

    @Test
    void malformedJsonIs400() throws Exception {
        assertRejected("{not json");
    }

    @Test
    void emptyBodyIs400() throws Exception {
        mvc.perform(MockMvcRequestBuilders.post("/internal/notifications").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(notificationService);
    }

    @Test
    void nonJsonContentTypeIs415() throws Exception {
        mvc.perform(MockMvcRequestBuilders.post("/internal/notifications").contentType(MediaType.TEXT_PLAIN).content(VALID))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(notificationService);
    }

    // ------------------------------------------------------------------ failures of the pipeline

    @Test
    void pipelineFailureIsNotSwallowedAsASuccess() {
        doThrow(new IllegalStateException("smtp down")).when(notificationService).handle(any(NotificationRequest.class));

        assertThatThrownBy(() -> post(VALID))
                .isInstanceOf(ServletException.class).hasCauseInstanceOf(IllegalStateException.class);
    }
}
