package com.eventflow.guest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Full PostgreSQL + Flyway + JWKS + Event Service stub integration test executed during `mvn verify`.
 */
@SpringBootTest
@AutoConfigureMockMvc
class GuestServiceIntegrationIT {

    private static final TestJwtFactory JWT_FACTORY = new TestJwtFactory();
    private static final UUID OWNED_EVENT_ID = UUID.randomUUID();
    private static final UUID ORGANIZER_A = UUID.randomUUID();
    private static final UUID ORGANIZER_B = UUID.randomUUID();

    private static HttpServer mockServer;

    @BeforeAll
    static void startMockServers() throws IOException {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        byte[] jwks = JWT_FACTORY.jwksJson().getBytes(StandardCharsets.UTF_8);
        mockServer.createContext("/.well-known/jwks.json", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(jwks);
            }
        });

        mockServer.createContext("/internal/events/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String path = exchange.getRequestURI().getPath();
            boolean allowed = path.contains(OWNED_EVENT_ID.toString()) && isOrganizerA(auth);
            if (allowed) {
                byte[] body = ("{\"eventId\":\"" + OWNED_EVENT_ID + "\",\"organizerId\":\"" + ORGANIZER_A
                        + "\",\"name\":\"Launch\",\"location\":\"FRI\",\"status\":\"ACTIVE\",\"ownedByCaller\":true}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            } else {
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(404, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            }
        });

        mockServer.start();
    }

    private static boolean isOrganizerA(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return false;
        }
        try {
            String[] parts = authHeader.substring(7).split("\\.");
            String payload = new String(java.util.Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            return payload.contains(ORGANIZER_A.toString());
        } catch (Exception ex) {
            return false;
        }
    }

    @AfterAll
    static void stopMockServers() {
        if (mockServer != null) {
            mockServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + mockServer.getAddress().getPort();
        registry.add("app.security.jwt.jwks-uri", () -> base + "/.well-known/jwks.json");
        registry.add("app.security.jwt.issuer", () -> TestJwtFactory.DEFAULT_ISSUER);
        registry.add("app.security.jwt.audience", () -> TestJwtFactory.DEFAULT_AUDIENCE);
        registry.add("app.event-service.base-url", () -> base);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void probesAndOpenApiWorkWithoutAuth() throws Exception {
        mockMvc.perform(get("/livez")).andExpect(status().isOk());
        mockMvc.perform(get("/readyz")).andExpect(status().isOk());
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }

    @Test
    void fullGuestLifecycleCsvImportAndCrossOrganizerIsolation() throws Exception {
        String tokenA = JWT_FACTORY.token(ORGANIZER_A, "guests:read guests:write");
        String tokenB = JWT_FACTORY.token(ORGANIZER_B, "guests:read guests:write");

        // Add guest manually
        MvcResult createResult = mockMvc.perform(post("/api/events/{eventId}/guests", OWNED_EVENT_ID)
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"Ana.Novak@example.com\",\"fullName\":\"Ana Novak\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode created = objectMapper.readTree(createResult.getResponse().getContentAsString());
        String guestId = created.get("id").asString();

        // Duplicate normalized email rejected with 409
        mockMvc.perform(post("/api/events/{eventId}/guests", OWNED_EVENT_ID)
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ana.novak@EXAMPLE.com\",\"fullName\":\"Dup\"}"))
                .andExpect(status().isConflict());

        // CSV import skips existing Ana and imports Boris
        String csv = "email,fullName\nana.novak@example.com,Ana\nboris@example.com,Boris\n";
        MockMultipartFile file = new MockMultipartFile("file", "list.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/events/{eventId}/guests/import", OWNED_EVENT_ID)
                        .file(file)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.importedCount").value(1))
                .andExpect(jsonPath("$.skippedDuplicateCount").value(1));

        // Update RSVP & attendance
        mockMvc.perform(patch("/api/events/{eventId}/guests/{guestId}", OWNED_EVENT_ID, guestId)
                        .header("Authorization", "Bearer " + tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rsvpStatus\":\"CONFIRMED\",\"attendanceStatus\":\"CHECKED_IN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rsvpStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.attendanceStatus").value("CHECKED_IN"));

        // Verify stats
        mockMvc.perform(get("/api/events/{eventId}/guests/stats", OWNED_EVENT_ID)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalGuests").value(2))
                .andExpect(jsonPath("$.confirmedRsvp").value(1))
                .andExpect(jsonPath("$.checkedIn").value(1));

        // Organizer B is blocked with 404
        mockMvc.perform(get("/api/events/{eventId}/guests", OWNED_EVENT_ID)
                        .header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound());

        // Delete guest
        mockMvc.perform(delete("/api/events/{eventId}/guests/{guestId}", OWNED_EVENT_ID, guestId)
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isNoContent());
    }
}
