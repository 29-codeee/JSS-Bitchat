-- Minimal real bootstrap seed for JSS BitChat
-- Creates only the shared campus broadcast channel — zero dummy users, messages, announcements, or files.

BEGIN;

INSERT INTO conversations (
    id,
    title,
    initials,
    avatar_color,
    role_label,
    status_label,
    is_group,
    member_count,
    unread,
    last_message_preview,
    display_time,
    relay_summary,
    last_activity_at
)
VALUES (
    'campus-broadcast',
    'JSS Campus Broadcast',
    'JB',
    'avatar-study',
    'Campus-wide broadcast channel',
    'Live channel',
    TRUE,
    1,
    FALSE,
    'No messages yet — say hello to your campus!',
    '',
    'Multi-hop campus broadcast channel',
    NOW()
)
ON CONFLICT (id) DO NOTHING;

COMMIT;
