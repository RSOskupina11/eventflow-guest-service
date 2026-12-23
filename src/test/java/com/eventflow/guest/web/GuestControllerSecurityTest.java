package com.eventflow.guest.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eventflow.guest.TestJwtFactory;
import com.eventflow.guest.config.SecurityConfig;
import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.RsvpStatus;
import com.eventflow.guest.security.AudienceValidator;
import com.eventflow.guest.security.CurrentOrganizerProvider;
import com.eventflow.guest.service.GuestService;
import com.eventflow.guest.web.dto.CsvImportResponse;
import com.eventflow.guest.web.dto.GuestResponse;
import com.eventflow.guest.web.error.DuplicateGuestException;
import com.eventflow.guest.web.error.EventServiceUnavailableException;
import com.eventflow.guest.web.error.GlobalExceptionHandler;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = GuestController.class)
@Import({
        com.eventflow.etcd.autoconfigure.EtcdAutoConfiguration.class,
        com.eventflow.guest.config.GuestSettings.class,
        SecurityConfig.class,
        CurrentOrganizerProvider.class,
        GlobalExceptionHandler.class,
        GuestControllerSecurityTest.TestJwtDecoderConfig.class
})
class GuestControllerSecurityTest {

    private static final TestJwtFactory JWT_FACTORY = new TestJwtFactory();

    @TestConfiguration
    static class TestJwtDecoderConfig {
        @Bean
        @Primary
        JwtDecoder testJwtDecoder() throws Exception {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(JWT_FACTORY.rsaKey().toRSAPublicKey()).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    new JwtTimestampValidator(),
                    new JwtIssuerValidator(TestJwtFactory.DEFAULT_ISSUER),
                    new AudienceValidator(TestJwtFactory.DEFAULT_AUDIENCE)
            ));
            return decoder;
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private GuestService guestService;

    @Test
    void rejectsMissingJwtWith401() throws Exception {
        mockMvc.perform(get("/api/events/{eventId}/guests", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsWrongAudienceWith401() throws Exception {
        String token = JWT_FACTORY.token(
                UUID.randomUUID().toString(),
                TestJwtFactory.DEFAULT_ISSUER,
                List.of("wrong-aud"),
                "guests:read",
                Instant.now().plusSeconds(300)
        );
        mockMvc.perform(get("/api/events/{eventId}/guests", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsMissingWriteScopeWith403() throws Exception {
        String readOnly = JWT_FACTORY.token(UUID.randomUUID(), "guests:read");
        mockMvc.perform(post("/api/events/{eventId}/guests", UUID.randomUUID())
                        .header("Authorization", "Bearer " + readOnly)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ana@example.com\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void createsGuestWith201AndLocationHeader() throws Exception {
        UUID organizerId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID guestId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        when(guestService.addGuest(eq(organizerId), any(), eq(eventId), any()))
                .thenReturn(new GuestResponse(guestId, eventId, "ana@example.com", "Ana",
                        RsvpStatus.PENDING, AttendanceStatus.NOT_CHECKED_IN, null, null, null, 0L, now, now));

        String token = JWT_FACTORY.token(organizerId, "guests:write");

        mockMvc.perform(post("/api/events/{eventId}/guests", eventId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ana@example.com\",\"fullName\":\"Ana\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/events/" + eventId + "/guests/" + guestId))
                .andExpect(jsonPath("$.id").value(guestId.toString()));
    }

    @Test
    void returns409OnDuplicateGuest() throws Exception {
        UUID organizerId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(guestService.addGuest(eq(organizerId), any(), eq(eventId), any()))
                .thenThrow(new DuplicateGuestException("ana@example.com"));

        String token = JWT_FACTORY.token(organizerId, "guests:write");

        mockMvc.perform(post("/api/events/{eventId}/guests", eventId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ana@example.com\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Duplicate Guest"));
    }

    @Test
    void returns503WithRetryAfterWhenEventServiceUnavailable() throws Exception {
        UUID organizerId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(guestService.getGuestStats(eq(organizerId), any(), eq(eventId)))
                .thenThrow(new EventServiceUnavailableException("Event Service unavailable"));

        String token = JWT_FACTORY.token(organizerId, "guests:read");

        mockMvc.perform(get("/api/events/{eventId}/guests/stats", eventId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "30"));
    }

    @Test
    void handlesMultipartCsvImport() throws Exception {
        UUID organizerId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        when(guestService.importGuestsCsv(eq(organizerId), any(), eq(eventId), any()))
                .thenReturn(new CsvImportResponse(2, 2, 0, 0, List.of()));

        String token = JWT_FACTORY.token(organizerId, "guests:write");
        MockMultipartFile file = new MockMultipartFile(
                "file", "guests.csv", "text/csv", "email\na@example.com\nb@example.com\n".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/events/{eventId}/guests/import", eventId)
                        .file(file)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.importedCount").value(2));
    }
}
