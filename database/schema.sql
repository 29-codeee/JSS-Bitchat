-- PostgreSQL schema for JSS BitChat (Campus, connected)
-- Compatible with PostgreSQL 14+ and embedded PGlite

BEGIN;

-- ============================================================================
-- 1. Real Users & Campus Mesh Peers
-- ============================================================================
CREATE TABLE IF NOT EXISTS users (
    id              TEXT PRIMARY KEY,
    peer_hex_id     CHAR(32) UNIQUE,
    full_name       TEXT NOT NULL,
    initials        VARCHAR(4) NOT NULL,
    avatar_color    TEXT NOT NULL DEFAULT 'avatar-me',
    role_label      TEXT NOT NULL,
    campus          TEXT NOT NULL DEFAULT 'JSSATE Bengaluru',
    status_label    TEXT NOT NULL DEFAULT 'Active now',
    is_self         BOOLEAN NOT NULL DEFAULT FALSE,
    is_nearby       BOOLEAN NOT NULL DEFAULT TRUE,
    signal_bars     SMALLINT NOT NULL DEFAULT 5 CHECK (signal_bars BETWEEN 0 AND 5),
    last_seen_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- ============================================================================
-- 2. Uploaded Files (Stored in PostgreSQL for real offline/cloud persistence)
-- ============================================================================
CREATE TABLE IF NOT EXISTS uploaded_files (
    id              TEXT PRIMARY KEY,
    file_name       TEXT NOT NULL,
    mime_type       TEXT NOT NULL DEFAULT 'application/octet-stream',
    size_bytes      BIGINT NOT NULL DEFAULT 0 CHECK (size_bytes >= 0),
    data_base64     TEXT NOT NULL,
    uploaded_by     TEXT REFERENCES users(id) ON DELETE SET NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- ============================================================================
-- 3. Conversations (1-to-1 and Group Chats) & Mesh Relay Paths
-- ============================================================================
CREATE TABLE IF NOT EXISTS conversations (
    id                  TEXT PRIMARY KEY,
    title               TEXT NOT NULL,
    initials            VARCHAR(4) NOT NULL,
    avatar_color        TEXT NOT NULL,
    role_label          TEXT NOT NULL,
    status_label        TEXT NOT NULL DEFAULT 'Active now',
    is_group            BOOLEAN NOT NULL DEFAULT FALSE,
    member_count        INTEGER NOT NULL DEFAULT 1 CHECK (member_count >= 1),
    unread              BOOLEAN NOT NULL DEFAULT FALSE,
    last_message_preview TEXT NOT NULL DEFAULT '',
    display_time        TEXT NOT NULL DEFAULT '',
    relay_summary       TEXT NOT NULL DEFAULT 'Direct campus mesh link',
    last_activity_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS conversation_members (
    conversation_id     TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id             TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    member_role         TEXT NOT NULL DEFAULT 'member' CHECK (member_role IN ('member', 'admin', 'faculty')),
    joined_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (conversation_id, user_id)
);

CREATE TABLE IF NOT EXISTS conversation_relay_hops (
    id                  BIGSERIAL PRIMARY KEY,
    conversation_id     TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    hop_order           SMALLINT NOT NULL CHECK (hop_order >= 1),
    user_id             TEXT REFERENCES users(id) ON DELETE SET NULL,
    display_name        TEXT NOT NULL,
    initials            VARCHAR(4) NOT NULL,
    avatar_style        TEXT NOT NULL DEFAULT 'a-green',
    is_relay            BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (conversation_id, hop_order)
);

-- ============================================================================
-- 4. Messages & Message Attachments
-- ============================================================================
CREATE TABLE IF NOT EXISTS messages (
    id                  BIGSERIAL PRIMARY KEY,
    packet_id           UUID NOT NULL DEFAULT gen_random_uuid(),
    conversation_id     TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    sender_id           TEXT REFERENCES users(id) ON DELETE SET NULL,
    sender_name         TEXT,
    entry_type          TEXT NOT NULL DEFAULT 'message'
                            CHECK (entry_type IN ('message', 'relay_notice', 'day_divider')),
    body                TEXT,
    day_label           TEXT,
    relay_via_user_id   TEXT REFERENCES users(id) ON DELETE SET NULL,
    relay_label         TEXT,
    has_attachment      BOOLEAN NOT NULL DEFAULT FALSE,
    delivery_status     TEXT NOT NULL DEFAULT 'delivered'
                            CHECK (delivery_status IN ('queued', 'relayed', 'delivered', 'read', 'failed')),
    display_time        TEXT NOT NULL DEFAULT '',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_messages_conversation_created
    ON messages (conversation_id, created_at ASC, id ASC);

CREATE TABLE IF NOT EXISTS message_attachments (
    id                  BIGSERIAL PRIMARY KEY,
    message_id          BIGINT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    file_id             TEXT REFERENCES uploaded_files(id) ON DELETE SET NULL,
    file_name           TEXT NOT NULL,
    file_badge          VARCHAR(8) NOT NULL DEFAULT 'FILE',
    badge_color         TEXT,
    mime_type           TEXT NOT NULL DEFAULT 'application/octet-stream',
    size_bytes          BIGINT NOT NULL DEFAULT 0 CHECK (size_bytes >= 0),
    size_label          TEXT NOT NULL,
    subtitle_label      TEXT NOT NULL DEFAULT 'Tap to download',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_message_attachments_message
    ON message_attachments (message_id);

-- ============================================================================
-- 5. Campus Announcements
-- ============================================================================
CREATE TABLE IF NOT EXISTS announcements (
    id                  BIGSERIAL PRIMARY KEY,
    tag                 TEXT NOT NULL CHECK (tag IN ('Campus update', 'Academic', 'Community')),
    title               VARCHAR(120) NOT NULL,
    body                TEXT NOT NULL,
    author_id           TEXT REFERENCES users(id) ON DELETE SET NULL,
    author_name         TEXT NOT NULL,
    author_initials     VARCHAR(4) NOT NULL,
    author_color        TEXT NOT NULL DEFAULT 'avatar-me',
    featured            BOOLEAN NOT NULL DEFAULT FALSE,
    display_date        TEXT NOT NULL DEFAULT 'Just now',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_announcements_created
    ON announcements (featured DESC, created_at DESC, id DESC);

-- ============================================================================
-- 6. Shared Study Notes
-- ============================================================================
CREATE TABLE IF NOT EXISTS shared_notes (
    id                  BIGSERIAL PRIMARY KEY,
    category            TEXT NOT NULL CHECK (category IN ('Computer Science', 'Biology', 'Mathematics')),
    title               VARCHAR(120) NOT NULL,
    description         TEXT NOT NULL,
    note_type           TEXT NOT NULL DEFAULT 'Shared note',
    author_id           TEXT REFERENCES users(id) ON DELETE SET NULL,
    author_name         TEXT NOT NULL,
    author_initials     VARCHAR(4) NOT NULL,
    author_color        TEXT NOT NULL DEFAULT 'avatar-me',
    file_id             TEXT REFERENCES uploaded_files(id) ON DELETE SET NULL,
    file_name           TEXT,
    mime_type           TEXT,
    size_bytes          BIGINT NOT NULL DEFAULT 0 CHECK (size_bytes >= 0),
    size_label          TEXT NOT NULL,
    available_offline   BOOLEAN NOT NULL DEFAULT TRUE,
    display_date        TEXT NOT NULL DEFAULT 'Just now',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_shared_notes_category_created
    ON shared_notes (category, created_at DESC, id DESC);

-- ============================================================================
-- 7. Peer-to-Peer File Transfers
-- ============================================================================
CREATE TABLE IF NOT EXISTS file_transfers (
    id                  TEXT PRIMARY KEY,
    direction           TEXT NOT NULL CHECK (direction IN ('incoming', 'outgoing')),
    sender_id           TEXT REFERENCES users(id) ON DELETE SET NULL,
    peer_id             TEXT REFERENCES users(id) ON DELETE SET NULL,
    peer_name           TEXT NOT NULL,
    peer_initials       VARCHAR(4) NOT NULL,
    peer_color          TEXT NOT NULL,
    status              TEXT NOT NULL CHECK (status IN ('waiting', 'sending', 'sent', 'received', 'declined')),
    progress            SMALLINT NOT NULL DEFAULT 0 CHECK (progress BETWEEN 0 AND 100),
    display_time        TEXT NOT NULL DEFAULT 'Just now',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_file_transfers_status_created
    ON file_transfers (status, created_at DESC);

CREATE TABLE IF NOT EXISTS transfer_files (
    id                  BIGSERIAL PRIMARY KEY,
    transfer_id         TEXT NOT NULL REFERENCES file_transfers(id) ON DELETE CASCADE,
    file_id             TEXT REFERENCES uploaded_files(id) ON DELETE SET NULL,
    file_name           TEXT NOT NULL,
    size_bytes          BIGINT NOT NULL CHECK (size_bytes >= 0),
    mime_type           TEXT NOT NULL DEFAULT 'application/octet-stream'
);

CREATE INDEX IF NOT EXISTS idx_transfer_files_transfer_id
    ON transfer_files (transfer_id);

-- ============================================================================
-- 8. Triggers & Convenience Views
-- ============================================================================
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_conversations_updated_at ON conversations;
CREATE TRIGGER trg_conversations_updated_at
    BEFORE UPDATE ON conversations
    FOR EACH ROW
    EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_file_transfers_updated_at ON file_transfers;
CREATE TRIGGER trg_file_transfers_updated_at
    BEFORE UPDATE ON file_transfers
    FOR EACH ROW
    EXECUTE FUNCTION set_updated_at();

CREATE OR REPLACE VIEW v_mesh_status AS
SELECT
    COUNT(*) FILTER (WHERE is_nearby = TRUE) AS nearby_peer_count,
    COALESCE(ROUND(AVG(signal_bars) FILTER (WHERE is_nearby = TRUE))::INT, 0) AS avg_signal_bars
FROM users;

COMMIT;
