package com.eventflow.guest.repository;

import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.GuestEntity;
import com.eventflow.guest.domain.RsvpStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GuestRepository extends JpaRepository<GuestEntity, UUID> {

    Optional<GuestEntity> findByIdAndEventId(UUID id, UUID eventId);

    boolean existsByEventIdAndNormalizedEmail(UUID eventId, String normalizedEmail);

    boolean existsByEventIdAndNormalizedEmailAndIdNot(UUID eventId, String normalizedEmail, UUID id);

    long countByEventId(UUID eventId);

    @Query("SELECT g.normalizedEmail FROM GuestEntity g WHERE g.eventId = :eventId AND g.normalizedEmail IN :emails")
    Set<String> findNormalizedEmailsByEventIdAndNormalizedEmailIn(
            @Param("eventId") UUID eventId,
            @Param("emails") Collection<String> emails
    );

    @Query("""
            SELECT g FROM GuestEntity g
            WHERE g.eventId = :eventId
              AND (:rsvpStatus IS NULL OR g.rsvpStatus = :rsvpStatus)
              AND (:attendanceStatus IS NULL OR g.attendanceStatus = :attendanceStatus)
              AND (:search IS NULL OR LOWER(g.email) LIKE :search OR LOWER(COALESCE(g.fullName, '')) LIKE :search)
            """)
    Page<GuestEntity> searchByEventId(
            @Param("eventId") UUID eventId,
            @Param("rsvpStatus") RsvpStatus rsvpStatus,
            @Param("attendanceStatus") AttendanceStatus attendanceStatus,
            @Param("search") String searchPattern,
            Pageable pageable
    );

    @Query("SELECT g.rsvpStatus, COUNT(g) FROM GuestEntity g WHERE g.eventId = :eventId GROUP BY g.rsvpStatus")
    List<Object[]> countGroupedByRsvpStatus(@Param("eventId") UUID eventId);

    @Query("SELECT g.attendanceStatus, COUNT(g) FROM GuestEntity g WHERE g.eventId = :eventId GROUP BY g.attendanceStatus")
    List<Object[]> countGroupedByAttendanceStatus(@Param("eventId") UUID eventId);
}
