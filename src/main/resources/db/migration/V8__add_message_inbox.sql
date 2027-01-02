CREATE TABLE inbox_message (
    sequence INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    thread_id TEXT NOT NULL,
    parent_id TEXT REFERENCES inbox_message(id),
    sender_address TEXT NOT NULL,
    sender_session TEXT,
    sender_provenance TEXT NOT NULL CHECK (sender_provenance IN ('LOCAL_UNVERIFIED', 'AUTHENTICATED', 'OPERATOR')),
    recipient TEXT NOT NULL,
    recipient_provenance TEXT CHECK (recipient_provenance IN ('LOCAL_UNVERIFIED', 'AUTHENTICATED', 'OPERATOR')),
    subject TEXT NOT NULL,
    body TEXT NOT NULL,
    project_id TEXT,
    blueprint_id TEXT,
    task_id TEXT,
    request_id TEXT NOT NULL,
    created_at TEXT NOT NULL,
    CHECK (recipient_provenance IS NOT NULL OR (recipient = '*' AND sender_provenance = 'OPERATOR')),
    UNIQUE (sender_provenance, sender_address, request_id)
);

CREATE INDEX inbox_message_recipient ON inbox_message(recipient, sequence);
CREATE INDEX inbox_message_sender ON inbox_message(sender_provenance, sender_address, sequence);

CREATE TABLE inbox_acknowledgement (
    message_id TEXT NOT NULL REFERENCES inbox_message(id) ON DELETE CASCADE,
    recipient_provenance TEXT NOT NULL CHECK (recipient_provenance IN ('LOCAL_UNVERIFIED', 'AUTHENTICATED', 'OPERATOR')),
    recipient_address TEXT NOT NULL,
    acknowledged_at TEXT NOT NULL,
    PRIMARY KEY (message_id, recipient_provenance, recipient_address)
);
