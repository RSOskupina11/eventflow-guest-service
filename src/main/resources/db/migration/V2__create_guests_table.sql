CREATE TABLE IF NOT EXISTS guests (
    id                 UUID         PRIMARY KEY,
    event_id           UUID         NOT NULL,
    email              VARCHAR(320) NOT NULL,
    normalized_email   VARCHAR(320) NOT NULL,
    full_name          VARCHAR(200),
    rsvp_status        VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    attendance_status  VARCHAR(32)  NOT NULL DEFAULT 'NOT_CHECKED_IN',
    rsvp_responded_at  TIMESTAMPTZ,
    checked_in_at      TIMESTAMPTZ,
    notes              VARCHAR(500),
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_guests_event_email UNIQUE (event_id, normalized_email),
    CONSTRAINT chk_guests_rsvp_status CHECK (rsvp_status IN ('PENDING', 'CONFIRMED', 'DECLINED')),
    CONSTRAINT chk_guests_attendance_status CHECK (attendance_status IN ('NOT_CHECKED_IN', 'CHECKED_IN', 'NO_SHOW'))
);

CREATE INDEX IF NOT EXISTS idx_guests_event_rsvp
    ON guests (event_id, rsvp_status);

CREATE INDEX IF NOT EXISTS idx_guests_event_attendance
    ON guests (event_id, attendance_status);

CREATE INDEX IF NOT EXISTS idx_guests_event_created
    ON guests (event_id, created_at DESC);
