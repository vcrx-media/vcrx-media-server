-- Phone remote (docs/REMOTE-CONTROL.md): which sign-in may control which TV.
-- A pairing joins two sign-ins and is worth no more than either: the row goes
-- when one is signed out, revoked, expired and purged, or replaced by a
-- profile switch (which carries over only the pairings that cover the new
-- profile). What a TV is playing is never stored; it lives in memory.
CREATE TABLE remote_pairings (
    id                    INTEGER PRIMARY KEY AUTOINCREMENT,
    tv_session_id         INTEGER NOT NULL REFERENCES auth_sessions(id) ON DELETE CASCADE,
    controller_session_id INTEGER NOT NULL REFERENCES auth_sessions(id) ON DELETE CASCADE,
    created_at            INTEGER NOT NULL,
    UNIQUE (tv_session_id, controller_session_id),
    CHECK (tv_session_id <> controller_session_id)
);
CREATE INDEX remote_pairings_controller ON remote_pairings (controller_session_id);
