package com.bit_rhythm.notification_service.admin;

import com.bit_rhythm.core.dto.ApiResponseFormat;
import com.bit_rhythm.core.utils.ResponseFactory;
import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.template.TemplateService;
import com.bit_rhythm.notification_service.template.dto.request.NotificationTemplateRequest;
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
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Mapping + validation of /api/notifications/admin/templates (permissions are in SecurityWebTest). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminTemplateControllerTest {

    @Mock TemplateService templateService;
    @Mock ResponseFactory responseFactory;
    MockMvc mvc;

    private static final String URL = "/api/notifications/admin/templates";
    private static final String VALID = "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"EMAIL\",\"locale\":\"vi-VN\","
            + "\"version\":2,\"subject\":\"s\",\"body\":\"<p>b</p>\",\"active\":false}";

    @BeforeEach
    void setUp() {
        ResponseEntity<ApiResponseFormat<Object>> ok = ResponseEntity.ok().build();
        doReturn(ok).when(responseFactory).response(any(), Optional.ofNullable(any()));
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new AdminTemplateController(templateService, responseFactory))
                .setValidator(validator).build();
    }

    @Test
    void listCallsTheService() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isOk());

        verify(templateService).listTemplates();
    }

    @Test
    void createParsesTheBodyAndCallsTheService() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(VALID)).andExpect(status().isOk());

        ArgumentCaptor<NotificationTemplateRequest> request = ArgumentCaptor.forClass(NotificationTemplateRequest.class);
        verify(templateService).create(request.capture());
        assertThat(request.getValue()).isEqualTo(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi-VN", 2, "s", "<p>b</p>", false));
    }

    @Test
    void updateUsesThePathIdAndTheBody() throws Exception {
        mvc.perform(put(URL + "/7").contentType(MediaType.APPLICATION_JSON).content(VALID)).andExpect(status().isOk());

        verify(templateService).update(eq(7L), any(NotificationTemplateRequest.class));
    }

    @Test
    void deleteUsesThePathId() throws Exception {
        mvc.perform(delete(URL + "/7")).andExpect(status().isOk());

        verify(templateService).delete(7L);
    }

    @Test
    void nonNumericIdIs400() throws Exception {
        mvc.perform(delete(URL + "/abc")).andExpect(status().isBadRequest());
        mvc.perform(put(URL + "/abc").contentType(MediaType.APPLICATION_JSON).content(VALID)).andExpect(status().isBadRequest());
        verifyNoInteractions(templateService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"EMAIL\",\"locale\":\"vi\"}",                                  // no body
            "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"EMAIL\",\"locale\":\"vi\",\"body\":\" \"}",                   // blank body
            "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"EMAIL\",\"locale\":\"english\",\"body\":\"b\"}",              // bad locale
            "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"EMAIL\",\"locale\":\"vi\",\"version\":0,\"body\":\"b\"}",     // version < 1
            "{\"type\":\"NOPE\",\"channel\":\"EMAIL\",\"locale\":\"vi\",\"body\":\"b\"}",                               // unknown type
            "{\"type\":\"PASSWORD_CHANGED\",\"channel\":\"SMS\",\"locale\":\"vi\",\"body\":\"b\"}",                     // unknown channel
            "not json"
    })
    void invalidBodiesAreRejectedOnCreateAndUpdate(String json) throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isBadRequest());
        mvc.perform(put(URL + "/7").contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isBadRequest());
        verifyNoInteractions(templateService);
    }
}
