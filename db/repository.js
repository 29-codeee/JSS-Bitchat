import crypto from "node:crypto";

/**
 * Real PostgreSQL data access repository for JSS BitChat.
 * Zero hardcoded dummy users, messages, announcements, notes, or transfers.
 */

const AVATAR_PALETTE = [
  "avatar-maya",
  "avatar-rohan",
  "avatar-prof",
  "avatar-anika",
  "avatar-study",
  "avatar-me",
];

function formatFileSize(bytes) {
  if (!bytes) return "0 B";
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function formatShortTime(date = new Date()) {
  return date.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
}

function computeInitials(name) {
  const parts = String(name || "")
    .trim()
    .split(/\s+/)
    .filter(Boolean);
  if (!parts.length) return "ME";
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return `${parts[0][0]}${parts[1][0]}`.toUpperCase();
}

function pickAvatarColor(seed) {
  let hash = 0;
  for (const ch of String(seed || "")) {
    hash = (hash * 31 + ch.charCodeAt(0)) | 0;
  }
  return AVATAR_PALETTE[Math.abs(hash) % AVATAR_PALETTE.length];
}

function mapUserRow(row) {
  return {
    id: row.id,
    peerHexId: row.peer_hex_id,
    name: row.full_name,
    initials: row.initials,
    color: row.avatar_color,
    role: row.role_label,
    campus: row.campus,
    status: row.status_label,
    signalBars: Number(row.signal_bars || 5),
    isNearby: Boolean(row.is_nearby),
  };
}

function mapMessageRow(row) {
  if (row.entry_type === "day_divider") {
    return { id: Number(row.id), day: row.day_label };
  }
  if (row.entry_type === "relay_notice") {
    return { id: Number(row.id), relay: true, relayLabel: row.relay_label || "Message relayed via campus mesh" };
  }
  return {
    id: Number(row.id),
    from: row.sender_id,
    senderName: row.sender_name || row.user_full_name || "Campus member",
    senderInitials: row.user_initials || computeInitials(row.sender_name || "CM"),
    senderColor: row.user_color || "avatar-maya",
    text: row.body,
    time: row.display_time,
    deliveryStatus: row.delivery_status,
    attachment: Boolean(row.has_attachment),
    attachmentFile: row.attachment_name
      ? {
          fileId: row.attachment_file_id || null,
          url: row.attachment_file_id ? `/api/files/${encodeURIComponent(row.attachment_file_id)}` : null,
          name: row.attachment_name,
          badge: row.attachment_badge || "FILE",
          size: row.attachment_size_label || "0 B",
          subtitle: row.attachment_subtitle || "Tap to download",
        }
      : null,
  };
}

function mapAnnouncementRow(row) {
  return {
    id: Number(row.id),
    tag: row.tag,
    title: row.title,
    text: row.body,
    authorId: row.author_id,
    author: row.author_name,
    initials: row.author_initials,
    color: row.author_color,
    date: row.display_date,
    featured: Boolean(row.featured),
  };
}

function mapNoteRow(row) {
  return {
    id: Number(row.id),
    category: row.category,
    title: row.title,
    text: row.description,
    authorId: row.author_id,
    author: row.author_name,
    initials: row.author_initials,
    color: row.author_color,
    date: row.display_date,
    type: row.note_type,
    size: row.size_label,
    fileId: row.file_id || null,
    fileUrl: row.file_id ? `/api/files/${encodeURIComponent(row.file_id)}` : null,
    fileName: row.file_name,
    mimeType: row.mime_type,
    availableOffline: Boolean(row.available_offline),
  };
}

export function createRepository(db) {
  async function getUserById(userId) {
    if (!userId) return null;
    const { rows } = await db.query(
      `SELECT id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, signal_bars, is_nearby
       FROM users
       WHERE id = $1
       LIMIT 1`,
      [userId]
    );
    return rows[0] ? mapUserRow(rows[0]) : null;
  }

  async function listUsers() {
    const { rows } = await db.query(
      `SELECT id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, signal_bars, is_nearby
       FROM users
       ORDER BY last_seen_at DESC, full_name ASC`
    );
    return rows.map(mapUserRow);
  }

  async function registerOrUpdateUser({ id, fullName, roleLabel = "Student", campus = "JSSATE Bengaluru" }) {
    const cleanName = typeof fullName === "string" ? fullName.trim() : "";
    if (!cleanName) {
      const error = new Error("Full name is required");
      error.statusCode = 400;
      throw error;
    }
    const cleanRole = (typeof roleLabel === "string" ? roleLabel.trim() : "") || "Student";
    const cleanCampus = (typeof campus === "string" ? campus.trim() : "") || "JSSATE Bengaluru";
    const initials = computeInitials(cleanName);
    const resolvedId = typeof id === "string" && id.trim() ? id.trim() : `u-${crypto.randomUUID().slice(0, 12)}`;
    const peerHex = crypto.randomBytes(16).toString("hex");
    const color = pickAvatarColor(resolvedId);

    return db.withTransaction(async (client) => {
      const { rows } = await client.query(
        `INSERT INTO users (id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, is_nearby, signal_bars, last_seen_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, 'Active now', TRUE, 5, NOW())
         ON CONFLICT (id) DO UPDATE SET
           full_name = EXCLUDED.full_name,
           initials = EXCLUDED.initials,
           role_label = EXCLUDED.role_label,
           campus = EXCLUDED.campus,
           status_label = 'Active now',
           is_nearby = TRUE,
           last_seen_at = NOW()
         RETURNING id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, signal_bars, is_nearby`,
        [resolvedId, peerHex, cleanName, initials, color, cleanRole, cleanCampus]
      );

      // Ensure user belongs to the shared campus broadcast channel
      await client.query(
        `INSERT INTO conversation_members (conversation_id, user_id, member_role)
         SELECT 'campus-broadcast', $1, 'member'
         WHERE EXISTS (SELECT 1 FROM conversations WHERE id = 'campus-broadcast')
         ON CONFLICT (conversation_id, user_id) DO NOTHING`,
        [resolvedId]
      );
      await client.query(
        `UPDATE conversations
         SET member_count = GREATEST(1, (SELECT COUNT(*)::INT FROM conversation_members WHERE conversation_id = 'campus-broadcast'))
         WHERE id = 'campus-broadcast'`
      );

      return mapUserRow(rows[0]);
    });
  }

  async function saveUploadedFile({ fileName, mimeType = "application/octet-stream", sizeBytes = 0, dataBase64, uploadedBy = null }) {
    const cleanName = typeof fileName === "string" ? fileName.trim() : "";
    if (!cleanName || typeof dataBase64 !== "string" || !dataBase64.length) {
      const error = new Error("fileName and dataBase64 are required");
      error.statusCode = 400;
      throw error;
    }
    const id = `f-${crypto.randomUUID().slice(0, 12)}`;
    const resolvedSize = Math.max(0, Number(sizeBytes) || Buffer.from(dataBase64, "base64").length);
    const { rows } = await db.query(
      `INSERT INTO uploaded_files (id, file_name, mime_type, size_bytes, data_base64, uploaded_by)
       VALUES ($1, $2, $3, $4, $5, $6)
       RETURNING id, file_name, mime_type, size_bytes`,
      [id, cleanName, mimeType || "application/octet-stream", resolvedSize, dataBase64, uploadedBy]
    );
    const f = rows[0];
    return {
      id: f.id,
      fileName: f.file_name,
      mimeType: f.mime_type,
      sizeBytes: Number(f.size_bytes),
      sizeLabel: formatFileSize(Number(f.size_bytes)),
      url: `/api/files/${encodeURIComponent(f.id)}`,
    };
  }

  async function getUploadedFile(fileId) {
    const { rows } = await db.query(
      `SELECT id, file_name, mime_type, size_bytes, data_base64
       FROM uploaded_files
       WHERE id = $1
       LIMIT 1`,
      [fileId]
    );
    return rows[0] || null;
  }

  async function getMeshStatus(currentUserId = null) {
    const { rows: peersRows } = await db.query(
      `SELECT id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, signal_bars, is_nearby
       FROM users
       WHERE is_nearby = TRUE AND ($1::TEXT IS NULL OR id <> $1)
       ORDER BY signal_bars DESC, full_name ASC`,
      [currentUserId]
    );
    const avgSignal = peersRows.length
      ? Math.round(peersRows.reduce((acc, p) => acc + Number(p.signal_bars || 5), 0) / peersRows.length)
      : 0;
    return {
      nearbyCount: peersRows.length,
      signalBars: avgSignal,
      peers: peersRows.map(mapUserRow),
    };
  }

  async function listConversations(currentUserId = null) {
    const [convRes, membersRes, hopsRes, filesRes] = await Promise.all([
      db.query(
        `SELECT c.id, c.title, c.initials, c.avatar_color, c.role_label, c.status_label,
                c.is_group, c.member_count, c.unread, c.last_message_preview,
                c.display_time, c.relay_summary
         FROM conversations c
         WHERE c.id = 'campus-broadcast'
            OR (
              $1::TEXT IS NOT NULL
              AND EXISTS (
                SELECT 1 FROM conversation_members cm
                WHERE cm.conversation_id = c.id AND cm.user_id = $1
              )
            )
         ORDER BY c.last_activity_at DESC, c.id ASC`,
        [currentUserId]
      ),
      db.query(
        `SELECT cm.conversation_id, cm.member_role, u.id, u.full_name, u.initials, u.avatar_color, u.role_label, u.status_label
         FROM conversation_members cm
         JOIN users u ON u.id = cm.user_id
         ORDER BY CASE cm.member_role WHEN 'admin' THEN 0 ELSE 1 END, u.full_name ASC`
      ),
      db.query(
        `SELECT conversation_id, hop_order, user_id, display_name, initials, avatar_style, is_relay
         FROM conversation_relay_hops
         ORDER BY conversation_id ASC, hop_order ASC`
      ),
      db.query(
        `SELECT m.conversation_id, a.file_id, a.file_name, a.file_badge, a.size_label, m.display_time
         FROM message_attachments a
         JOIN messages m ON m.id = a.message_id
         ORDER BY a.created_at DESC, a.id DESC`
      ),
    ]);

    const membersByConv = new Map();
    for (const m of membersRes.rows) {
      if (!membersByConv.has(m.conversation_id)) membersByConv.set(m.conversation_id, []);
      membersByConv.get(m.conversation_id).push(m);
    }

    const hopsByConv = new Map();
    for (const hop of hopsRes.rows) {
      if (!hopsByConv.has(hop.conversation_id)) hopsByConv.set(hop.conversation_id, []);
      hopsByConv.get(hop.conversation_id).push({
        userId: hop.user_id,
        name: hop.display_name,
        initials: hop.initials,
        avatarStyle: hop.avatar_style,
        isRelay: Boolean(hop.is_relay),
      });
    }

    const filesByConv = new Map();
    for (const file of filesRes.rows) {
      if (!filesByConv.has(file.conversation_id)) filesByConv.set(file.conversation_id, []);
      filesByConv.get(file.conversation_id).push({
        fileId: file.file_id || null,
        url: file.file_id ? `/api/files/${encodeURIComponent(file.file_id)}` : null,
        name: file.file_name,
        badge: file.file_badge,
        size: file.size_label,
        time: file.display_time,
      });
    }

    return convRes.rows.map((c) => {
      const members = membersByConv.get(c.id) || [];
      // For direct 1:1 chats, display the OTHER person's name/avatar relative to currentUserId
      const otherMember = !c.is_group && currentUserId
        ? members.find((m) => m.id !== currentUserId)
        : null;

      return {
        id: c.id,
        name: otherMember ? otherMember.full_name : c.title,
        initials: otherMember ? otherMember.initials : c.initials,
        color: otherMember ? otherMember.avatar_color : c.avatar_color,
        role: otherMember ? otherMember.role_label : c.role_label,
        status: otherMember ? otherMember.status_label : c.status_label,
        group: Boolean(c.is_group),
        memberCount: c.is_group && members.length ? members.length : Number(c.member_count),
        members: members.map((m) => ({
          id: m.id,
          name: m.full_name,
          initials: m.initials,
          color: m.avatar_color,
          role: m.role_label,
          status: m.status_label,
          memberRole: m.member_role,
        })),
        unread: Boolean(c.unread),
        preview: c.last_message_preview,
        time: c.display_time,
        relaySummary: c.relay_summary,
        relayPath: hopsByConv.get(c.id) || [],
        sharedFiles: filesByConv.get(c.id) || [],
      };
    });
  }

  async function createConversation({ currentUserId, targetUserId = null, isGroup = false, title = "", memberIds = [] }) {
    if (!currentUserId) {
      const error = new Error("Sign in first before creating a conversation");
      error.statusCode = 400;
      throw error;
    }

    return db.withTransaction(async (client) => {
      if (!isGroup && targetUserId) {
        if (targetUserId === currentUserId) {
          const error = new Error("Cannot start a direct chat with yourself");
          error.statusCode = 400;
          throw error;
        }
        const sortedIds = [currentUserId, targetUserId].sort();
        const convId = `dm-${sortedIds[0]}-${sortedIds[1]}`;
        const existing = await client.query(`SELECT id FROM conversations WHERE id = $1`, [convId]);
        if (existing.rows.length) {
          return { id: convId, created: false };
        }
        const targetRes = await client.query(
          `SELECT id, full_name, initials, avatar_color, role_label, status_label FROM users WHERE id = $1`,
          [targetUserId]
        );
        const target = targetRes.rows[0];
        if (!target) {
          const error = new Error("Target campus member not found");
          error.statusCode = 404;
          throw error;
        }

        await client.query(
          `INSERT INTO conversations (id, title, initials, avatar_color, role_label, status_label, is_group, member_count, unread, last_message_preview, display_time, relay_summary)
           VALUES ($1, $2, $3, $4, $5, $6, FALSE, 2, FALSE, 'Conversation started', 'Just now', 'Direct campus mesh link')`,
          [convId, target.full_name, target.initials, target.avatar_color, target.role_label, target.status_label]
        );
        await client.query(
          `INSERT INTO conversation_members (conversation_id, user_id, member_role)
           VALUES ($1, $2, 'member'), ($1, $3, 'member')
           ON CONFLICT DO NOTHING`,
          [convId, currentUserId, targetUserId]
        );
        return { id: convId, created: true };
      }

      const cleanTitle = String(title || "").trim();
      if (!cleanTitle) {
        const error = new Error("Group name is required");
        error.statusCode = 400;
        throw error;
      }
      const requestedIds = Array.from(
        new Set([currentUserId, ...(Array.isArray(memberIds) ? memberIds.map((id) => String(id).trim()).filter(Boolean) : [])])
      );
      const validUsersRes = await client.query(
        `SELECT id, full_name FROM users WHERE id = ANY($1::TEXT[])`,
        [requestedIds]
      );
      const validIds = validUsersRes.rows.map((u) => u.id);
      if (!validIds.includes(currentUserId)) {
        const error = new Error("Creator profile not found — please sign in again");
        error.statusCode = 400;
        throw error;
      }
      const creatorName = validUsersRes.rows.find((u) => u.id === currentUserId)?.full_name || "A member";
      const memberCount = validIds.length;
      const convId = `grp-${crypto.randomUUID().slice(0, 10)}`;
      const displayTime = formatShortTime();
      await client.query(
        `INSERT INTO conversations (id, title, initials, avatar_color, role_label, status_label, is_group, member_count, unread, last_message_preview, display_time, relay_summary)
         VALUES ($1, $2, $3, $4, $5, $6, TRUE, $7, FALSE, $8, $9, $10)`,
        [
          convId,
          cleanTitle,
          computeInitials(cleanTitle),
          pickAvatarColor(convId),
          `Private group · ${memberCount} member${memberCount === 1 ? "" : "s"}`,
          `${memberCount} member${memberCount === 1 ? "" : "s"}`,
          memberCount,
          `${creatorName} created the group`,
          displayTime,
          `Private group · ${memberCount} member${memberCount === 1 ? "" : "s"}`,
        ]
      );
      for (const uid of validIds) {
        await client.query(
          `INSERT INTO conversation_members (conversation_id, user_id, member_role)
           VALUES ($1, $2, $3)
           ON CONFLICT DO NOTHING`,
          [convId, uid, uid === currentUserId ? "admin" : "member"]
        );
      }
      await client.query(
        `INSERT INTO messages (conversation_id, entry_type, relay_label, display_time)
         VALUES ($1, 'relay_notice', $2, $3)`,
        [convId, `${creatorName} created "${cleanTitle}" (${memberCount} member${memberCount === 1 ? "" : "s"})`, displayTime]
      );
      return { id: convId, created: true, memberCount };
    });
  }

  async function addGroupMembers(conversationId, { memberIds = [], actorUserId = null } = {}) {
    if (conversationId === "campus-broadcast") {
      const error = new Error("Cannot manually edit campus broadcast membership");
      error.statusCode = 400;
      throw error;
    }
    const cleanIds = Array.from(
      new Set((Array.isArray(memberIds) ? memberIds : []).map((id) => String(id).trim()).filter(Boolean))
    );
    if (!cleanIds.length) {
      const error = new Error("Select at least one person to add");
      error.statusCode = 400;
      throw error;
    }

    return db.withTransaction(async (client) => {
      const convRes = await client.query(
        `SELECT id, title, is_group FROM conversations WHERE id = $1`,
        [conversationId]
      );
      const conv = convRes.rows[0];
      if (!conv) return null;
      if (!conv.is_group) {
        const error = new Error("Cannot add members to a direct conversation");
        error.statusCode = 400;
        throw error;
      }

      const validUsersRes = await client.query(
        `SELECT id, full_name FROM users WHERE id = ANY($1::TEXT[])`,
        [cleanIds]
      );
      const addedNames = [];
      for (const u of validUsersRes.rows) {
        const ins = await client.query(
          `INSERT INTO conversation_members (conversation_id, user_id, member_role)
           VALUES ($1, $2, 'member')
           ON CONFLICT (conversation_id, user_id) DO NOTHING
           RETURNING user_id`,
          [conversationId, u.id]
        );
        if (ins.rows.length) addedNames.push(u.full_name);
      }

      const countRes = await client.query(
        `SELECT COUNT(*)::INT AS cnt FROM conversation_members WHERE conversation_id = $1`,
        [conversationId]
      );
      const memberCount = Math.max(1, countRes.rows[0]?.cnt || 1);
      const displayTime = formatShortTime();

      if (addedNames.length) {
        const actorRes = actorUserId
          ? await client.query(`SELECT full_name FROM users WHERE id = $1`, [actorUserId])
          : { rows: [] };
        const actorName = actorRes.rows[0]?.full_name || "A member";
        const notice = `${actorName} added ${addedNames.join(", ")}`;
        await client.query(
          `INSERT INTO messages (conversation_id, entry_type, relay_label, display_time)
           VALUES ($1, 'relay_notice', $2, $3)`,
          [conversationId, notice, displayTime]
        );
        await client.query(
          `UPDATE conversations
           SET member_count = $2,
               role_label = $3,
               status_label = $4,
               relay_summary = $3,
               last_message_preview = $5,
               display_time = $6,
               last_activity_at = NOW()
           WHERE id = $1`,
          [
            conversationId,
            memberCount,
            `Private group · ${memberCount} member${memberCount === 1 ? "" : "s"}`,
            `${memberCount} member${memberCount === 1 ? "" : "s"}`,
            notice,
            displayTime,
          ]
        );
      }

      return { id: conversationId, addedCount: addedNames.length, memberCount };
    });
  }

  async function removeGroupMember(conversationId, targetUserId, { actorUserId = null } = {}) {
    if (conversationId === "campus-broadcast") {
      const error = new Error("Cannot leave the campus broadcast channel");
      error.statusCode = 400;
      throw error;
    }

    return db.withTransaction(async (client) => {
      const convRes = await client.query(
        `SELECT id, title, is_group FROM conversations WHERE id = $1`,
        [conversationId]
      );
      const conv = convRes.rows[0];
      if (!conv) return null;
      if (!conv.is_group) {
        const error = new Error("Cannot remove members from a direct conversation");
        error.statusCode = 400;
        throw error;
      }

      const targetRes = await client.query(`SELECT full_name FROM users WHERE id = $1`, [targetUserId]);
      const targetName = targetRes.rows[0]?.full_name || "A member";

      const delRes = await client.query(
        `DELETE FROM conversation_members
         WHERE conversation_id = $1 AND user_id = $2
         RETURNING user_id`,
        [conversationId, targetUserId]
      );
      if (!delRes.rows.length) {
        return { id: conversationId, removed: false };
      }

      const countRes = await client.query(
        `SELECT COUNT(*)::INT AS cnt FROM conversation_members WHERE conversation_id = $1`,
        [conversationId]
      );
      const remaining = countRes.rows[0]?.cnt || 0;
      if (remaining === 0) {
        await client.query(`DELETE FROM conversations WHERE id = $1`, [conversationId]);
        return { id: conversationId, removed: true, memberCount: 0, deletedGroup: true };
      }

      const displayTime = formatShortTime();
      const notice =
        actorUserId && actorUserId !== targetUserId
          ? `${targetName} was removed from the group`
          : `${targetName} left the group`;
      await client.query(
        `INSERT INTO messages (conversation_id, entry_type, relay_label, display_time)
         VALUES ($1, 'relay_notice', $2, $3)`,
        [conversationId, notice, displayTime]
      );
      await client.query(
        `UPDATE conversations
         SET member_count = $2,
             role_label = $3,
             status_label = $4,
             relay_summary = $3,
             last_message_preview = $5,
             display_time = $6,
             last_activity_at = NOW()
         WHERE id = $1`,
        [
          conversationId,
          remaining,
          `Private group · ${remaining} member${remaining === 1 ? "" : "s"}`,
          `${remaining} member${remaining === 1 ? "" : "s"}`,
          notice,
          displayTime,
        ]
      );
      return { id: conversationId, removed: true, memberCount: remaining, deletedGroup: false };
    });
  }

  async function listMessages(conversationId, searchTerm = "") {
    const convCheck = await db.query(`SELECT id FROM conversations WHERE id = $1`, [conversationId]);
    if (!convCheck.rows.length) return null;

    const params = [conversationId];
    let searchClause = "";
    if (searchTerm.trim()) {
      params.push(`%${searchTerm.trim()}%`);
      searchClause = `AND (m.entry_type = 'message' AND (m.body ILIKE $2 OR a.file_name ILIKE $2))`;
    }

    const { rows } = await db.query(
      `SELECT m.id, m.sender_id, m.sender_name, m.entry_type, m.body, m.day_label,
              m.relay_label, m.has_attachment, m.delivery_status, m.display_time,
              u.full_name AS user_full_name, u.initials AS user_initials, u.avatar_color AS user_color,
              a.file_id AS attachment_file_id, a.file_name AS attachment_name, a.file_badge AS attachment_badge,
              a.size_label AS attachment_size_label, a.subtitle_label AS attachment_subtitle
       FROM messages m
       LEFT JOIN users u ON u.id = m.sender_id
       LEFT JOIN message_attachments a ON a.message_id = m.id
       WHERE m.conversation_id = $1 ${searchClause}
       ORDER BY m.created_at ASC, m.id ASC`,
      params
    );

    return rows.map(mapMessageRow);
  }

  async function markConversationRead(conversationId) {
    const { rows } = await db.query(
      `UPDATE conversations
       SET unread = FALSE
       WHERE id = $1
       RETURNING id, unread`,
      [conversationId]
    );
    return rows[0] || null;
  }

  async function createMessage(conversationId, { text, senderId, attachment = null }) {
    const trimmedText = typeof text === "string" ? text.trim() : "";
    if (!trimmedText && !attachment) {
      const error = new Error("Message text or attachment is required");
      error.statusCode = 400;
      throw error;
    }

    const displayTime = formatShortTime();

    return db.withTransaction(async (client) => {
      const convRes = await client.query(`SELECT id FROM conversations WHERE id = $1`, [conversationId]);
      if (!convRes.rows.length) return null;

      let sender = null;
      if (senderId) {
        const uRes = await client.query(
          `SELECT id, full_name, initials, avatar_color FROM users WHERE id = $1`,
          [senderId]
        );
        sender = uRes.rows[0] || null;
      }

      const hasAttachment = Boolean(attachment);
      const insertMsg = await client.query(
        `INSERT INTO messages (
           conversation_id, sender_id, sender_name, entry_type, body, has_attachment, delivery_status, display_time
         )
         VALUES ($1, $2, $3, 'message', $4, $5, 'delivered', $6)
         RETURNING id, sender_id, sender_name, entry_type, body, day_label, relay_label, has_attachment, delivery_status, display_time`,
        [conversationId, sender?.id || null, sender?.full_name || "Campus member", trimmedText || null, hasAttachment, displayTime]
      );
      const msgRow = insertMsg.rows[0];
      msgRow.user_full_name = sender?.full_name || "Campus member";
      msgRow.user_initials = sender?.initials || "CM";
      msgRow.user_color = sender?.avatar_color || "avatar-me";

      if (attachment) {
        const sizeBytes = Number(attachment.sizeBytes || 0);
        const sizeLabel = attachment.sizeLabel || formatFileSize(sizeBytes);
        const badge = (attachment.badge || "FILE").toUpperCase().slice(0, 8);
        const attRes = await client.query(
          `INSERT INTO message_attachments (
             message_id, file_id, file_name, file_badge, mime_type, size_bytes, size_label, subtitle_label
           )
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
           RETURNING file_id, file_name, file_badge, size_label, subtitle_label`,
          [
            msgRow.id,
            attachment.fileId || null,
            attachment.fileName,
            badge,
            attachment.mimeType || "application/octet-stream",
            sizeBytes,
            sizeLabel,
            `${sizeLabel} · Click to download`,
          ]
        );
        const att = attRes.rows[0];
        msgRow.attachment_file_id = att.file_id;
        msgRow.attachment_name = att.file_name;
        msgRow.attachment_badge = att.file_badge;
        msgRow.attachment_size_label = att.size_label;
        msgRow.attachment_subtitle = att.subtitle_label;
      }

      const preview = trimmedText || `Shared ${attachment.fileName}`;
      await client.query(
        `UPDATE conversations
         SET last_message_preview = $2,
             display_time = $3,
             last_activity_at = NOW(),
             unread = FALSE
         WHERE id = $1`,
        [conversationId, preview, displayTime]
      );

      return mapMessageRow(msgRow);
    });
  }

  async function listAnnouncements() {
    const { rows } = await db.query(
      `SELECT id, tag, title, body, author_id, author_name, author_initials, author_color, featured, display_date
       FROM announcements
       ORDER BY featured DESC, created_at DESC, id DESC`
    );
    return rows.map(mapAnnouncementRow);
  }

  async function createAnnouncement({ tag, title, text, authorId }) {
    const cleanTitle = typeof title === "string" ? title.trim() : "";
    const cleanBody = typeof text === "string" ? text.trim() : "";
    if (!cleanTitle || !cleanBody) {
      const error = new Error("Announcement title and details are required");
      error.statusCode = 400;
      throw error;
    }

    const userRes = authorId
      ? await db.query(`SELECT id, full_name, initials, avatar_color FROM users WHERE id = $1`, [authorId])
      : { rows: [] };
    const author = userRes.rows[0];
    if (!author) {
      const error = new Error("Please set up your profile before posting an announcement");
      error.statusCode = 400;
      throw error;
    }

    const displayDate = `Today · ${formatShortTime()}`;
    const { rows } = await db.query(
      `INSERT INTO announcements (
         tag, title, body, author_id, author_name, author_initials, author_color, featured, display_date
       )
       VALUES ($1, $2, $3, $4, $5, $6, $7, FALSE, $8)
       RETURNING id, tag, title, body, author_id, author_name, author_initials, author_color, featured, display_date`,
      [tag, cleanTitle, cleanBody, author.id, author.full_name, author.initials, author.avatar_color, displayDate]
    );
    return mapAnnouncementRow(rows[0]);
  }

  async function listNotes(category = "All notes") {
    const params = [];
    let where = "";
    if (category && category !== "All notes") {
      params.push(category);
      where = `WHERE category = $1`;
    }
    const { rows } = await db.query(
      `SELECT id, category, title, description, note_type, author_id, author_name, author_initials,
              author_color, file_id, file_name, mime_type, size_label, available_offline, display_date
       FROM shared_notes
       ${where}
       ORDER BY created_at DESC, id DESC`,
      params
    );
    return rows.map(mapNoteRow);
  }

  async function createNote({
    category,
    title,
    text,
    type = "Shared note",
    fileId = null,
    fileName = null,
    mimeType = null,
    sizeBytes = 0,
    sizeLabel = null,
    authorId,
  }) {
    const cleanTitle = typeof title === "string" ? title.trim() : "";
    const cleanDesc = typeof text === "string" ? text.trim() : "";
    if (!cleanTitle || !cleanDesc) {
      const error = new Error("Note title and description are required");
      error.statusCode = 400;
      throw error;
    }

    const userRes = authorId
      ? await db.query(`SELECT id, full_name, initials, avatar_color FROM users WHERE id = $1`, [authorId])
      : { rows: [] };
    const author = userRes.rows[0];
    if (!author) {
      const error = new Error("Please set up your profile before sharing notes");
      error.statusCode = 400;
      throw error;
    }

    const numericSize = Math.max(0, Number(sizeBytes) || 0);
    const resolvedSizeLabel = sizeLabel || formatFileSize(numericSize);

    const { rows } = await db.query(
      `INSERT INTO shared_notes (
         category, title, description, note_type, author_id, author_name,
         author_initials, author_color, file_id, file_name, mime_type, size_bytes, size_label, display_date
       )
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14)
       RETURNING id, category, title, description, note_type, author_id, author_name, author_initials,
                 author_color, file_id, file_name, mime_type, size_label, available_offline, display_date`,
      [
        category,
        cleanTitle,
        cleanDesc,
        type,
        author.id,
        author.full_name,
        author.initials,
        author.avatar_color,
        fileId,
        fileName,
        mimeType,
        numericSize,
        resolvedSizeLabel,
        formatShortTime(),
      ]
    );
    return mapNoteRow(rows[0]);
  }

  async function listTransfers(currentUserId = null) {
    const [transfersRes, filesRes] = await Promise.all([
      db.query(
        `SELECT t.id, t.direction, t.sender_id, t.peer_id, t.peer_name, t.peer_initials, t.peer_color,
                t.status, t.progress, t.display_time,
                s.full_name AS sender_name, s.initials AS sender_initials, s.avatar_color AS sender_color
         FROM file_transfers t
         LEFT JOIN users s ON s.id = t.sender_id
         WHERE $1::TEXT IS NULL OR t.sender_id = $1 OR t.peer_id = $1
         ORDER BY t.created_at DESC, t.id DESC`,
        [currentUserId]
      ),
      db.query(
        `SELECT transfer_id, file_id, file_name, size_bytes, mime_type
         FROM transfer_files
         ORDER BY id ASC`
      ),
    ]);

    const filesByTransfer = new Map();
    for (const f of filesRes.rows) {
      if (!filesByTransfer.has(f.transfer_id)) filesByTransfer.set(f.transfer_id, []);
      filesByTransfer.get(f.transfer_id).push({
        fileId: f.file_id || null,
        url: f.file_id ? `/api/files/${encodeURIComponent(f.file_id)}` : null,
        name: f.file_name,
        size: Number(f.size_bytes),
        type: f.mime_type,
      });
    }

    return transfersRes.rows.map((t) => {
      const isIncomingForViewer = currentUserId && t.peer_id === currentUserId && t.sender_id !== currentUserId;
      return {
        id: t.id,
        direction: isIncomingForViewer ? "incoming" : t.direction,
        senderId: t.sender_id,
        peerId: t.peer_id,
        name: isIncomingForViewer ? (t.sender_name || t.peer_name) : t.peer_name,
        initials: isIncomingForViewer ? (t.sender_initials || t.peer_initials) : t.peer_initials,
        color: isIncomingForViewer ? (t.sender_color || t.peer_color) : t.peer_color,
        status: t.status,
        progress: Number(t.progress),
        time: t.display_time,
        files: filesByTransfer.get(t.id) || [],
      };
    });
  }

  async function createTransfer({ senderId = null, direction = "outgoing", peerId, files = [], status = "waiting", progress = 100 }) {
    if (!peerId || !Array.isArray(files) || !files.length) {
      const error = new Error("peerId and at least one file are required");
      error.statusCode = 400;
      throw error;
    }

    return db.withTransaction(async (client) => {
      const peerRes = await client.query(
        `SELECT id, full_name, initials, avatar_color FROM users WHERE id = $1`,
        [peerId]
      );
      const peer = peerRes.rows[0];
      if (!peer) return null;

      const transferId = `tx-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
      const displayTime = formatShortTime();
      const transferRes = await client.query(
        `INSERT INTO file_transfers (
           id, direction, sender_id, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time
         )
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)
         RETURNING id, direction, sender_id, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time`,
        [
          transferId,
          direction,
          senderId,
          peer.id,
          peer.full_name,
          peer.initials,
          peer.avatar_color,
          status,
          Math.max(0, Math.min(100, Number(progress) || 0)),
          displayTime,
        ]
      );

      const insertedFiles = [];
      for (const file of files) {
        const sizeBytes = Math.max(0, Number(file.size) || 0);
        const mimeType = file.type || "application/octet-stream";
        await client.query(
          `INSERT INTO transfer_files (transfer_id, file_id, file_name, size_bytes, mime_type)
           VALUES ($1, $2, $3, $4, $5)`,
          [transferId, file.fileId || null, file.name, sizeBytes, mimeType]
        );
        insertedFiles.push({
          fileId: file.fileId || null,
          url: file.fileId ? `/api/files/${encodeURIComponent(file.fileId)}` : null,
          name: file.name,
          size: sizeBytes,
          type: mimeType,
        });
      }

      const row = transferRes.rows[0];
      return {
        id: row.id,
        direction: row.direction,
        senderId: row.sender_id,
        peerId: row.peer_id,
        name: row.peer_name,
        initials: row.peer_initials,
        color: row.peer_color,
        status: row.status,
        progress: Number(row.progress),
        time: row.display_time,
        files: insertedFiles,
      };
    });
  }

  async function updateTransferStatus(transferId, { status, progress }) {
    const allowed = new Set(["waiting", "sending", "sent", "received", "declined"]);
    if (!allowed.has(status)) {
      const error = new Error("Invalid transfer status");
      error.statusCode = 400;
      throw error;
    }

    const resolvedProgress =
      progress !== undefined
        ? Math.max(0, Math.min(100, Number(progress) || 0))
        : status === "sent" || status === "received"
          ? 100
          : 0;

    const { rows } = await db.query(
      `UPDATE file_transfers
       SET status = $2,
           progress = $3,
           display_time = $4
       WHERE id = $1
       RETURNING id, direction, sender_id, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time`,
      [transferId, status, resolvedProgress, formatShortTime()]
    );
    if (!rows.length) return null;

    const filesRes = await db.query(
      `SELECT file_id, file_name, size_bytes, mime_type FROM transfer_files WHERE transfer_id = $1 ORDER BY id ASC`,
      [transferId]
    );
    const t = rows[0];
    return {
      id: t.id,
      direction: t.direction,
      senderId: t.sender_id,
      peerId: t.peer_id,
      name: t.peer_name,
      initials: t.peer_initials,
      color: t.peer_color,
      status: t.status,
      progress: Number(t.progress),
      time: t.display_time,
      files: filesRes.rows.map((f) => ({
        fileId: f.file_id || null,
        url: f.file_id ? `/api/files/${encodeURIComponent(f.file_id)}` : null,
        name: f.file_name,
        size: Number(f.size_bytes),
        type: f.mime_type,
      })),
    };
  }

  async function deleteConversation(conversationId) {
    return db.withTransaction(async (client) => {
      const check = await client.query(`SELECT id, title FROM conversations WHERE id = $1`, [conversationId]);
      if (!check.rows.length) return null;

      if (conversationId === "campus-broadcast") {
        await client.query(`DELETE FROM messages WHERE conversation_id = $1`, [conversationId]);
        await client.query(
          `UPDATE conversations
           SET last_message_preview = 'Chat cleared', display_time = '', unread = FALSE
           WHERE id = $1`,
          [conversationId]
        );
        return { id: conversationId, cleared: true, deleted: false };
      }

      await client.query(`DELETE FROM conversations WHERE id = $1`, [conversationId]);
      return { id: conversationId, cleared: false, deleted: true };
    });
  }

  async function deleteMessage(messageId) {
    return db.withTransaction(async (client) => {
      const msgRes = await client.query(
        `DELETE FROM messages WHERE id = $1 RETURNING id, conversation_id`,
        [messageId]
      );
      if (!msgRes.rows.length) return null;
      const convId = msgRes.rows[0].conversation_id;
      const latest = await client.query(
        `SELECT m.body, m.display_time, a.file_name
         FROM messages m
         LEFT JOIN message_attachments a ON a.message_id = m.id
         WHERE m.conversation_id = $1 AND m.entry_type = 'message'
         ORDER BY m.created_at DESC, m.id DESC
         LIMIT 1`,
        [convId]
      );
      const last = latest.rows[0];
      const preview = last ? (last.body || (last.file_name ? `Shared ${last.file_name}` : "No messages yet")) : "No messages yet";
      await client.query(
        `UPDATE conversations SET last_message_preview = $2, display_time = $3 WHERE id = $1`,
        [convId, preview, last?.display_time || ""]
      );
      return { id: Number(messageId), conversationId: convId, deleted: true };
    });
  }

  async function deleteAnnouncement(announcementId) {
    const { rows } = await db.query(
      `DELETE FROM announcements WHERE id = $1 RETURNING id`,
      [announcementId]
    );
    return rows.length ? { id: Number(announcementId), deleted: true } : null;
  }

  async function deleteNote(noteId) {
    const { rows } = await db.query(
      `DELETE FROM shared_notes WHERE id = $1 RETURNING id`,
      [noteId]
    );
    return rows.length ? { id: Number(noteId), deleted: true } : null;
  }

  async function deleteTransfer(transferId) {
    const { rows } = await db.query(
      `DELETE FROM file_transfers WHERE id = $1 RETURNING id`,
      [transferId]
    );
    return rows.length ? { id: transferId, deleted: true } : null;
  }

  async function clearCompletedTransfers(currentUserId = null) {
    const { rows } = await db.query(
      `DELETE FROM file_transfers
       WHERE status NOT IN ('waiting', 'sending')
         AND ($1::TEXT IS NULL OR sender_id = $1 OR peer_id = $1)
       RETURNING id`,
      [currentUserId]
    );
    return { deletedCount: rows.length };
  }

  async function syncMeshPeer({ peerHexId, fullName, roleLabel = "Nearby BLE Peer", campus = "JSSATE Bengaluru", signalBars = 5 }) {
    const cleanHex = typeof peerHexId === "string" ? peerHexId.trim().toLowerCase() : "";
    if (!/^[0-9a-f]{32}$/.test(cleanHex)) {
      const error = new Error("peerHexId must be a 32-character lowercase hex PeerId");
      error.statusCode = 400;
      throw error;
    }
    const cleanName = typeof fullName === "string" && fullName.trim() ? fullName.trim() : `Peer ${cleanHex.slice(0, 6).toUpperCase()}`;
    const initials = computeInitials(cleanName);
    const id = `peer-${cleanHex.slice(0, 12)}`;

    const { rows } = await db.query(
      `INSERT INTO users (id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, is_self, is_nearby, signal_bars, last_seen_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, 'BLE Connected', FALSE, TRUE, $8, NOW())
       ON CONFLICT (peer_hex_id) DO UPDATE SET
         full_name = EXCLUDED.full_name,
         initials = EXCLUDED.initials,
         role_label = EXCLUDED.role_label,
         campus = EXCLUDED.campus,
         status_label = 'BLE Connected',
         is_nearby = TRUE,
         signal_bars = EXCLUDED.signal_bars,
         last_seen_at = NOW()
       RETURNING id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, signal_bars, is_nearby`,
      [id, cleanHex, cleanName, initials, pickAvatarColor(cleanHex), roleLabel, campus, Math.max(0, Math.min(5, Number(signalBars) || 5))]
    );
    return mapUserRow(rows[0]);
  }

  async function getBootstrap(currentUserId = null) {
    const [me, users, mesh, people, allMessagesRes, announcements, notes, fileTransfers] = await Promise.all([
      getUserById(currentUserId),
      listUsers(),
      getMeshStatus(currentUserId),
      listConversations(currentUserId),
      db.query(
        `SELECT m.id, m.conversation_id, m.sender_id, m.sender_name, m.entry_type, m.body, m.day_label,
                m.relay_label, m.has_attachment, m.delivery_status, m.display_time,
                u.full_name AS user_full_name, u.initials AS user_initials, u.avatar_color AS user_color,
                a.file_id AS attachment_file_id, a.file_name AS attachment_name, a.file_badge AS attachment_badge,
                a.size_label AS attachment_size_label, a.subtitle_label AS attachment_subtitle
         FROM messages m
         LEFT JOIN users u ON u.id = m.sender_id
         LEFT JOIN message_attachments a ON a.message_id = m.id
         ORDER BY m.conversation_id ASC, m.created_at ASC, m.id ASC`
      ),
      listAnnouncements(),
      listNotes(),
      listTransfers(currentUserId),
    ]);

    const allowedConvIds = new Set(people.map((c) => c.id));
    const messagesByPerson = {};
    for (const conv of people) {
      messagesByPerson[conv.id] = [];
    }
    for (const row of allMessagesRes.rows) {
      if (!allowedConvIds.has(row.conversation_id)) continue;
      messagesByPerson[row.conversation_id].push(mapMessageRow(row));
    }

    return {
      me,
      users,
      mesh,
      people,
      messagesByPerson,
      announcements,
      notes,
      fileTransfers,
    };
  }

  return {
    getUserById,
    listUsers,
    registerOrUpdateUser,
    saveUploadedFile,
    getUploadedFile,
    getBootstrap,
    getMeshStatus,
    syncMeshPeer,
    listConversations,
    createConversation,
    deleteConversation,
    addGroupMembers,
    removeGroupMember,
    markConversationRead,
    listMessages,
    createMessage,
    deleteMessage,
    listAnnouncements,
    createAnnouncement,
    deleteAnnouncement,
    listNotes,
    createNote,
    deleteNote,
    listTransfers,
    createTransfer,
    updateTransferStatus,
    deleteTransfer,
    clearCompletedTransfers,
  };
}
