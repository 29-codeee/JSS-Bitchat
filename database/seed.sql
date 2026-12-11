-- Seed data for Common (Campus, connected)
-- Mirrors the initial website data in app.js / index.html

BEGIN;

-- 1. Users / Peers
INSERT INTO users (id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, is_self, is_nearby, signal_bars)
VALUES
    ('me',              'a1b2c3d4e5f60001a1b2c3d4e5f60001', 'Arjun Mehta',     'A',  'avatar-me',    'Computer Science · Year 2', 'Northfield College', 'Active now',       TRUE,  TRUE, 5),
    ('maya',            'a1b2c3d4e5f60002a1b2c3d4e5f60002', 'Maya Iyer',       'MI', 'avatar-maya',  'Computer Science · Year 2', 'Northfield College', 'Active now',       FALSE, TRUE, 5),
    ('rohan',           'a1b2c3d4e5f60003a1b2c3d4e5f60003', 'Rohan Das',       'RD', 'avatar-rohan', 'Computer Science · Year 2', 'Northfield College', 'Active now',       FALSE, TRUE, 4),
    ('prof',            'a1b2c3d4e5f60004a1b2c3d4e5f60004', 'Prof. Sen',       'PS', 'avatar-prof',  'Faculty · Computer Science','Northfield College', 'Last seen 1h ago', FALSE, TRUE, 3),
    ('anika',           'a1b2c3d4e5f60005a1b2c3d4e5f60005', 'Anika Roy',       'AR', 'avatar-anika', 'Biology · Year 3',          'Northfield College', 'Active now',       FALSE, TRUE, 4),
    ('student-affairs', 'a1b2c3d4e5f60006a1b2c3d4e5f60006', 'Student Affairs', 'SA', 'avatar-prof',  'Campus Administration',     'Northfield College', 'Active now',       FALSE, FALSE, 0)
ON CONFLICT (id) DO NOTHING;

-- 2. Conversations
INSERT INTO conversations (id, title, initials, avatar_color, role_label, status_label, is_group, member_count, unread, last_message_preview, display_time, relay_summary, last_activity_at)
VALUES
    ('maya',  'Maya Iyer',      'MI', 'avatar-maya',  'Computer Science · Year 2',   'Active now',       FALSE, 2, TRUE,  'I found a shortcut through the library!', '2m',        'Messages travel via Maya Iyer · 1 relay hop', NOW() - INTERVAL '2 minutes'),
    ('rohan', 'Rohan Das',      'RD', 'avatar-rohan', 'Computer Science · Year 2',   'Active now',       FALSE, 2, TRUE,  'Sending you the lecture notes in a sec',  '18m',       'Messages travel via Maya Iyer · 1 relay hop', NOW() - INTERVAL '18 minutes'),
    ('prof',  'Prof. Sen',      'PS', 'avatar-prof',  'Faculty · Computer Science',  'Last seen 1h ago', FALSE, 2, FALSE, 'Don''t forget, lab starts at 2 pm',       '1h',        'Direct campus link · 0 relay hops',           NOW() - INTERVAL '1 hour'),
    ('anika', 'Anika Roy',      'AR', 'avatar-anika', 'Biology · Year 3',            'Active now',       FALSE, 2, FALSE, 'That would be super helpful, thanks!',    '3h',        'Messages travel via Maya Iyer · 1 relay hop', NOW() - INTERVAL '3 hours'),
    ('study', 'CS Study Group', 'CS', 'avatar-study', 'Group · 8 members',           '8 members',        TRUE,  8, FALSE, 'Rohan: shared the revision sheet',        'Yesterday', 'Group mesh broadcast · 1 relay hop',          NOW() - INTERVAL '1 day')
ON CONFLICT (id) DO NOTHING;

-- 3. Conversation Members
INSERT INTO conversation_members (conversation_id, user_id, member_role)
VALUES
    ('maya',  'me',    'member'),
    ('maya',  'maya',  'member'),
    ('rohan', 'me',    'member'),
    ('rohan', 'rohan', 'member'),
    ('prof',  'me',    'member'),
    ('prof',  'prof',  'faculty'),
    ('anika', 'me',    'member'),
    ('anika', 'anika', 'member'),
    ('study', 'me',    'admin'),
    ('study', 'maya',  'member'),
    ('study', 'rohan', 'member'),
    ('study', 'prof',  'faculty')
ON CONFLICT (conversation_id, user_id) DO NOTHING;

-- 4. Conversation Relay Hops (for info-panel route visualization)
INSERT INTO conversation_relay_hops (conversation_id, hop_order, user_id, display_name, initials, avatar_style, is_relay)
VALUES
    ('maya',  1, 'me',    'You',       'A',  'a-green', FALSE),
    ('maya',  2, 'maya',  'Maya Iyer', 'M',  'a-peach', TRUE),
    ('rohan', 1, 'me',    'You',       'A',  'a-green', FALSE),
    ('rohan', 2, 'maya',  'Maya Iyer', 'M',  'a-peach', TRUE),
    ('rohan', 3, 'rohan', 'Rohan Das', 'RD', 'a-blue',  FALSE),
    ('prof',  1, 'me',    'You',       'A',  'a-green', FALSE),
    ('prof',  2, 'prof',  'Prof. Sen', 'PS', 'a-yellow',FALSE),
    ('anika', 1, 'me',    'You',       'A',  'a-green', FALSE),
    ('anika', 2, 'maya',  'Maya Iyer', 'M',  'a-peach', TRUE),
    ('anika', 3, 'anika', 'Anika Roy', 'AR', 'a-blue',  FALSE),
    ('study', 1, 'me',    'You',       'A',  'a-green', FALSE),
    ('study', 2, 'maya',  'Maya Iyer', 'M',  'a-peach', TRUE),
    ('study', 3, NULL,    'CS Study Group', 'CS', 'a-green', FALSE)
ON CONFLICT (conversation_id, hop_order) DO NOTHING;

-- 5. Messages & Attachments (seeded only if messages table is empty)
DO $$
DECLARE
    msg_id BIGINT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM messages) THEN
        -- Maya conversation
        INSERT INTO messages (conversation_id, sender_id, entry_type, day_label, display_time, created_at)
        VALUES ('maya', NULL, 'day_divider', 'TODAY, 10:14 AM', '', NOW() - INTERVAL '30 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('maya', 'maya', 'message', 'Hey! Are you heading to the library after class?', 'read', '10:14 AM', NOW() - INTERVAL '29 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('maya', 'me', 'message', 'Yeah, probably around 12. Want me to save you a spot?', 'read', '10:16 AM', NOW() - INTERVAL '27 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('maya', 'maya', 'message', 'That''d be amazing! The Wi-Fi''s been down again on the second floor 😅', 'read', '10:17 AM', NOW() - INTERVAL '26 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, relay_via_user_id, relay_label, display_time, created_at)
        VALUES ('maya', NULL, 'relay_notice', 'maya', 'Message relayed via Maya Iyer', '', NOW() - INTERVAL '25 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('maya', 'maya', 'message', 'I found a shortcut through the library! Come in from the east entrance, it''s much quieter.', 'read', '10:19 AM', NOW() - INTERVAL '24 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, has_attachment, delivery_status, display_time, created_at)
        VALUES ('maya', 'me', 'message', NULL, TRUE, 'read', '10:21 AM', NOW() - INTERVAL '22 minutes')
        RETURNING id INTO msg_id;

        INSERT INTO message_attachments (message_id, file_name, file_badge, mime_type, size_bytes, size_label, subtitle_label)
        VALUES (msg_id, 'Lecture 04 — Networks', 'PDF', 'application/pdf', 2516582, '2.4 MB', '2.4 MB · Tap to download');

        -- Rohan conversation
        INSERT INTO messages (conversation_id, sender_id, entry_type, day_label, display_time, created_at)
        VALUES ('rohan', NULL, 'day_divider', 'TODAY, 9:42 AM', '', NOW() - INTERVAL '50 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('rohan', 'rohan', 'message', 'Hey Arjun, did you get the notes from yesterday''s lecture?', 'read', '9:42 AM', NOW() - INTERVAL '49 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('rohan', 'me', 'message', 'Not yet, the network''s been patchy in my block.', 'read', '9:45 AM', NOW() - INTERVAL '46 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, relay_via_user_id, relay_label, display_time, created_at)
        VALUES ('rohan', NULL, 'relay_notice', 'maya', 'Message relayed via Maya Iyer', '', NOW() - INTERVAL '45 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('rohan', 'rohan', 'message', 'Sending you the lecture notes in a sec. They''ll hop over via Maya.', 'delivered', '9:47 AM', NOW() - INTERVAL '44 minutes');

        -- Prof. Sen conversation
        INSERT INTO messages (conversation_id, sender_id, entry_type, day_label, display_time, created_at)
        VALUES ('prof', NULL, 'day_divider', 'TODAY, 8:32 AM', '', NOW() - INTERVAL '90 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('prof', 'prof', 'message', 'Good morning, everyone. Don''t forget, lab starts at 2 pm in the computer lab.', 'read', '8:32 AM', NOW() - INTERVAL '89 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('prof', 'me', 'message', 'Thanks, Professor. See you there!', 'read', '8:36 AM', NOW() - INTERVAL '85 minutes');

        -- Anika conversation
        INSERT INTO messages (conversation_id, sender_id, entry_type, day_label, display_time, created_at)
        VALUES ('anika', NULL, 'day_divider', 'YESTERDAY, 3:10 PM', '', NOW() - INTERVAL '1 day 3 hours');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('anika', 'me', 'message', 'I can share my notes from the biology seminar if you need them.', 'read', '3:10 PM', NOW() - INTERVAL '1 day 2 hours 55 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('anika', 'anika', 'message', 'That would be super helpful, thanks!', 'read', '3:14 PM', NOW() - INTERVAL '1 day 2 hours 50 minutes');

        -- CS Study Group conversation
        INSERT INTO messages (conversation_id, sender_id, entry_type, day_label, display_time, created_at)
        VALUES ('study', NULL, 'day_divider', 'YESTERDAY, 4:18 PM', '', NOW() - INTERVAL '1 day 2 hours');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('study', 'rohan', 'message', 'Just shared the revision sheet in notes. Let me know if you can open it.', 'read', '4:18 PM', NOW() - INTERVAL '1 day 1 hour 55 minutes');

        INSERT INTO messages (conversation_id, sender_id, entry_type, body, delivery_status, display_time, created_at)
        VALUES ('study', 'maya', 'message', 'Got it! Downloaded for offline.', 'read', '4:22 PM', NOW() - INTERVAL '1 day 1 hour 50 minutes');
    END IF;
END $$;

-- 6. Announcements (seeded only if table is empty)
INSERT INTO announcements (tag, title, body, author_id, author_name, author_initials, author_color, featured, display_date, created_at)
SELECT * FROM (VALUES
    ('Campus update', 'Power restoration in the north block', 'The electricity board has confirmed that power will be restored by 3:30 pm today. The library and student centre are open as usual. Please charge your devices at the student centre if needed.', 'student-affairs', 'Student Affairs', 'SA', 'avatar-prof', TRUE,  'Today · 9:20 am',    NOW() - INTERVAL '1 hour'),
    ('Academic',      'CS lab moved to Room 204',              'Today''s networks lab will meet in the second-floor lab instead. Same time, 2 pm.',                                                                                          'prof',            'Prof. Sen',       'PS', 'avatar-prof', FALSE, 'Today · 8:32 am',    NOW() - INTERVAL '2 hours'),
    ('Community',     'Book exchange this Friday',             'Bring books you no longer need to the courtyard between 12 and 2. Everyone welcome!',                                                                                       'maya',            'Maya Iyer',       'MI', 'avatar-maya', FALSE, 'Yesterday · 4:15 pm',NOW() - INTERVAL '1 day')
) AS v(tag, title, body, author_id, author_name, author_initials, author_color, featured, display_date, created_at)
WHERE NOT EXISTS (SELECT 1 FROM announcements);

-- 7. Shared Notes (seeded only if table is empty)
INSERT INTO shared_notes (category, title, description, note_type, author_id, author_name, author_initials, author_color, file_name, mime_type, size_bytes, size_label, available_offline, display_date, created_at)
SELECT * FROM (VALUES
    ('Computer Science', 'Computer Networks — Unit 4',       'Routing algorithms, distance vector and link state protocols, subnetting examples, and key exam questions.', 'Lecture notes',  'rohan', 'Rohan Das', 'RD', 'avatar-rohan', 'Networks_Unit_4.pdf',       'application/pdf', 2516582, '2.4 MB', TRUE, 'Today',     NOW() - INTERVAL '2 hours'),
    ('Computer Science', 'Data Structures — Quick revision', 'A concise guide to trees, graph traversal, sorting complexity, and common interview problems.',         'Study guide',    'maya',  'Maya Iyer', 'MI', 'avatar-maya',  'Data_Structures_Rev.pdf',   'application/pdf', 1153434, '1.1 MB', TRUE, 'Yesterday', NOW() - INTERVAL '1 day'),
    ('Biology',          'Cell Biology — Lecture 08',        'Annotated diagrams and lecture summary covering membrane transport and cell signalling.',                 'Lecture notes',  'anika', 'Anika Roy', 'AR', 'avatar-anika', 'Cell_Biology_Lec08.pdf',    'application/pdf', 3984589, '3.8 MB', TRUE, 'Yesterday', NOW() - INTERVAL '1 day 2 hours'),
    ('Computer Science', 'Networks Lab — Practice sheet',    'Practice exercises for configuring a local network, IP addressing, and packet analysis.',                'Practice sheet', 'prof',  'Prof. Sen', 'PS', 'avatar-prof',  'Networks_Lab_Practice.pdf', 'application/pdf', 798720,  '780 KB', TRUE, 'Mon',       NOW() - INTERVAL '3 days'),
    ('Mathematics',      'Linear Algebra — Formula sheet',   'Eigenvalues, matrix decompositions, and the most-used formulas from this semester.',                    'Reference',      'rohan', 'Rohan Das', 'RD', 'avatar-rohan', 'Linear_Algebra_Formulas.pdf','application/pdf',942080,  '920 KB', TRUE, 'Mon',       NOW() - INTERVAL '3 days 2 hours'),
    ('Biology',          'Seminar — Field research notes',   'Shared observations, references, and a summary from last week''s campus field study.',                  'Study guide',    'anika', 'Anika Roy', 'AR', 'avatar-anika', 'Field_Research_Notes.pdf',  'application/pdf', 1677722, '1.6 MB', TRUE, 'Fri',       NOW() - INTERVAL '5 days')
) AS v(category, title, description, note_type, author_id, author_name, author_initials, author_color, file_name, mime_type, size_bytes, size_label, available_offline, display_date, created_at)
WHERE NOT EXISTS (SELECT 1 FROM shared_notes);

-- 8. File Transfers & Files
INSERT INTO file_transfers (id, direction, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time, created_at)
VALUES
    ('incoming-maya',  'incoming', 'maya',  'Maya Iyer', 'MI', 'avatar-maya',  'waiting',  0,   'Just now',  NOW()),
    ('received-rohan', 'incoming', 'rohan', 'Rohan Das', 'RD', 'avatar-rohan', 'received', 100, 'Yesterday', NOW() - INTERVAL '1 day'),
    ('sent-maya',      'outgoing', 'maya',  'Maya Iyer', 'MI', 'avatar-maya',  'sent',     100, 'Yesterday', NOW() - INTERVAL '1 day 1 hour')
ON CONFLICT (id) DO NOTHING;

INSERT INTO transfer_files (transfer_id, file_name, size_bytes, mime_type)
SELECT v.transfer_id, v.file_name, v.size_bytes, v.mime_type
FROM (VALUES
    ('incoming-maya',  'Campus_photos.zip',   13421773::BIGINT, 'application/zip'),
    ('received-rohan', 'Networks_Unit_4.pdf',  2516582::BIGINT, 'application/pdf'),
    ('sent-maya',      'Lab_diagram.png',      1677722::BIGINT, 'image/png')
) AS v(transfer_id, file_name, size_bytes, mime_type)
WHERE NOT EXISTS (
    SELECT 1 FROM transfer_files tf WHERE tf.transfer_id = v.transfer_id AND tf.file_name = v.file_name
);

COMMIT;
