package com.eventflow.guest.service;

import com.eventflow.guest.domain.GuestEntity;
import com.eventflow.guest.web.dto.GuestResponse;
import org.springframework.stereotype.Component;

@Component
public class GuestMapper {

    public GuestResponse toResponse(GuestEntity entity) {
        return new GuestResponse(
                entity.getId(),
                entity.getEventId(),
                entity.getEmail(),
                entity.getFullName(),
                entity.getRsvpStatus(),
                entity.getAttendanceStatus(),
                entity.getRsvpRespondedAt(),
                entity.getCheckedInAt(),
                entity.getNotes(),
                entity.getVersion(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
