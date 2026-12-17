package com.eventflow.guest.web;

import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.RsvpStatus;
import com.eventflow.guest.security.CurrentOrganizerProvider;
import com.eventflow.guest.service.GuestService;
import com.eventflow.guest.web.dto.CreateGuestRequest;
import com.eventflow.guest.web.dto.CsvImportResponse;
import com.eventflow.guest.web.dto.GuestResponse;
import com.eventflow.guest.web.dto.GuestStatsResponse;
import com.eventflow.guest.web.dto.PageResponse;
import com.eventflow.guest.web.dto.UpdateGuestRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/events/{eventId}/guests")
@Tag(name = "Guests", description = "Event guest list, CSV import, RSVP and attendance management")
public class GuestController {

    private final GuestService guestService;
    private final CurrentOrganizerProvider organizerProvider;

    public GuestController(GuestService guestService, CurrentOrganizerProvider organizerProvider) {
        this.guestService = guestService;
        this.organizerProvider = organizerProvider;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_guests:write')")
    @Operation(summary = "Add a guest manually to an event")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Guest created"),
            @ApiResponse(responseCode = "400", description = "Invalid payload"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid JWT"),
            @ApiResponse(responseCode = "403", description = "Missing guests:write scope"),
            @ApiResponse(responseCode = "404", description = "Event not found or not owned by caller"),
            @ApiResponse(responseCode = "409", description = "Guest email already exists for this event"),
            @ApiResponse(responseCode = "422", description = "Maximum guests per event reached"),
            @ApiResponse(responseCode = "503", description = "Event Service unavailable")
    })
    public ResponseEntity<GuestResponse> addGuest(
            Authentication authentication,
            @PathVariable UUID eventId,
            @Valid @RequestBody CreateGuestRequest request
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        GuestResponse created = guestService.addGuest(organizerId, token, eventId, request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.id())
                .toUri();
        return ResponseEntity.created(location).body(created);
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_guests:write')")
    @Operation(summary = "Import guests for an event from a CSV file",
            description = "Accepts headered (email,fullName,notes) or headerless CSV files. Deduplicates normalized emails idempotently.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "CSV processed (returns import summary and any row errors)"),
            @ApiResponse(responseCode = "400", description = "Empty or malformed CSV, or row/file limit exceeded"),
            @ApiResponse(responseCode = "404", description = "Event not found or not owned by caller"),
            @ApiResponse(responseCode = "422", description = "Import would exceed maximum guests per event"),
            @ApiResponse(responseCode = "503", description = "CSV import disabled or Event Service unavailable")
    })
    public ResponseEntity<CsvImportResponse> importCsv(
            Authentication authentication,
            @PathVariable UUID eventId,
            @RequestParam("file") MultipartFile file
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        return ResponseEntity.ok(guestService.importGuestsCsv(organizerId, token, eventId, file));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_guests:read')")
    @Operation(summary = "List guests for an event with pagination and filters")
    public ResponseEntity<PageResponse<GuestResponse>> listGuests(
            Authentication authentication,
            @PathVariable UUID eventId,
            @RequestParam(required = false) RsvpStatus rsvpStatus,
            @RequestParam(required = false) AttendanceStatus attendanceStatus,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        return ResponseEntity.ok(
                guestService.listGuests(organizerId, token, eventId, rsvpStatus, attendanceStatus, search, page, size)
        );
    }

    @GetMapping("/stats")
    @PreAuthorize("hasAuthority('SCOPE_guests:read')")
    @Operation(summary = "Retrieve aggregated RSVP and attendance counts for an event")
    public ResponseEntity<GuestStatsResponse> getStats(
            Authentication authentication,
            @PathVariable UUID eventId
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        return ResponseEntity.ok(guestService.getGuestStats(organizerId, token, eventId));
    }

    @GetMapping("/{guestId}")
    @PreAuthorize("hasAuthority('SCOPE_guests:read')")
    @Operation(summary = "Retrieve a single guest scoped to an event")
    public ResponseEntity<GuestResponse> getGuest(
            Authentication authentication,
            @PathVariable UUID eventId,
            @PathVariable UUID guestId
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        return ResponseEntity.ok(guestService.getGuest(organizerId, token, eventId, guestId));
    }

    @PatchMapping("/{guestId}")
    @PreAuthorize("hasAuthority('SCOPE_guests:write')")
    @Operation(summary = "Update guest details, RSVP status, or attendance check-in")
    public ResponseEntity<GuestResponse> updateGuest(
            Authentication authentication,
            @PathVariable UUID eventId,
            @PathVariable UUID guestId,
            @Valid @RequestBody UpdateGuestRequest request
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        return ResponseEntity.ok(guestService.updateGuest(organizerId, token, eventId, guestId, request));
    }

    @DeleteMapping("/{guestId}")
    @PreAuthorize("hasAuthority('SCOPE_guests:write')")
    @Operation(summary = "Remove a guest from an event")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Guest removed"),
            @ApiResponse(responseCode = "404", description = "Event or guest not found")
    })
    public ResponseEntity<Void> removeGuest(
            Authentication authentication,
            @PathVariable UUID eventId,
            @PathVariable UUID guestId
    ) {
        UUID organizerId = organizerProvider.requireOrganizerId(authentication);
        String token = organizerProvider.requireBearerToken(authentication);
        guestService.removeGuest(organizerId, token, eventId, guestId);
        return ResponseEntity.noContent().build();
    }
}
