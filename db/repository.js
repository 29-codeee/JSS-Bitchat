/**
 * PostgreSQL data access repository for Common (Campus, connected).
 * Expects a db client exposing { query(sql, params), withTransaction(fn) }.
 */

function formatFileSize(bytes) {
  if (!bytes) return "0 B";
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function formatShortTime(date = new Date()) {
  return date.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
}

function mapMessageRow(row) {
  if (row.entry_type === "day_divider") {
    return { id: Number(row.id), day: row.day_label };
  }
  if (row.entry_type === "relay_notice") {
    return { id: Number(row.id), relay: true, relayLabel: row.relay_label || "Message relayed via Maya Iyer" };
  }
  return {
    id: Number(row.id),
    from: row.sender_id,
    text: row.body,
    time: row.display_time,
    deliveryStatus: row.delivery_status,
    attachment: Boolean(row.has_attachment),
    attachmentFile: row.attachment_name
      ? {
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
    author: row.author_name,
    initials: row.author_initials,
    color: row.author_color,
    date: row.display_date,
    type: row.note_type,
    size: row.size_label,
    fileName: row.file_name,
    availableOffline: Boolean(row.available_offline),
  };
}

export function createRepository(db) {
  async function getSelfUser() {
    const { rows } = await db.query(
      `SELECT id, full_name, initials, avatar_color, role_label, campus
       FROM users
       WHERE is_self = TRUE
       LIMIT 1`
    );
    const user = rows[0];
    if (!user) {
      return {
        id: "me",
        name: "Arjun Mehta",
        initials: "A",
        color: "avatar-me",
        role: "Computer Science · Year 2",
        campus: "Northfield College",
      };
    }
    return {
      id: user.id,
      name: user.full_name,
      initials: user.initials,
      color: user.avatar_color,
      role: user.role_label,
      campus: user.campus,
    };
  }

  async function getMeshStatus() {
    const [summaryRes, peersRes] = await Promise.all([
      db.query(`SELECT nearby_peer_count, avg_signal_bars FROM v_mesh_status`),
      db.query(
        `SELECT id, full_name, initials, avatar_color, status_label, signal_bars
         FROM users
         WHERE is_self = FALSE AND is_nearby = TRUE
         ORDER BY signal_bars DESC, full_name ASC`
      ),
    ]);

    const summary = summaryRes.rows[0] || { nearby_peer_count: 0, avg_signal_bars: 0 };
    return {
      nearbyCount: Number(summary.nearby_peer_count || 0),
      signalBars: Number(summary.avg_signal_bars || 0),
      peers: peersRes.rows.map((p) => ({
        id: p.id,
        name: p.full_name,
        initials: p.initials,
        color: p.avatar_color,
        status: p.status_label,
        signalBars: Number(p.signal_bars),
      })),
    };
  }

  async function listConversations() {
    const [convRes, hopsRes, filesRes] = await Promise.all([
      db.query(
        `SELECT id, title, initials, avatar_color, role_label, status_label,
                is_group, member_count, unread, last_message_preview,
                display_time, relay_summary
         FROM conversations
         ORDER BY last_activity_at DESC, id ASC`
      ),
      db.query(
        `SELECT conversation_id, hop_order, user_id, display_name, initials, avatar_style, is_relay
         FROM conversation_relay_hops
         ORDER BY conversation_id ASC, hop_order ASC`
      ),
      db.query(
        `SELECT m.conversation_id, a.file_name, a.file_badge, a.size_label, m.display_time
         FROM message_attachments a
         JOIN messages m ON m.id = a.message_id
         ORDER BY a.created_at DESC, a.id DESC`
      ),
    ]);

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
        name: file.file_name,
        badge: file.file_badge,
        size: file.size_label,
        time: file.display_time,
      });
    }

    return convRes.rows.map((c) => ({
      id: c.id,
      name: c.title,
      initials: c.initials,
      color: c.avatar_color,
      role: c.role_label,
      status: c.status_label,
      group: Boolean(c.is_group),
      memberCount: Number(c.member_count),
      unread: Boolean(c.unread),
      preview: c.last_message_preview,
      time: c.display_time,
      relaySummary: c.relay_summary,
      relayPath: hopsByConv.get(c.id) || [],
      sharedFiles: filesByConv.get(c.id) || [],
    }));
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
      `SELECT m.id, m.sender_id, m.entry_type, m.body, m.day_label,
              m.relay_label, m.has_attachment, m.delivery_status, m.display_time,
              a.file_name AS attachment_name, a.file_badge AS attachment_badge,
              a.size_label AS attachment_size_label, a.subtitle_label AS attachment_subtitle
       FROM messages m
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

  async function createMessage(conversationId, { text, senderId = "me", attachment = null }) {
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

      const hasAttachment = Boolean(attachment);
      const insertMsg = await client.query(
        `INSERT INTO messages (
           conversation_id, sender_id, entry_type, body, has_attachment, delivery_status, display_time
         )
         VALUES ($1, $2, 'message', $3, $4, 'delivered', $5)
         RETURNING id, sender_id, entry_type, body, day_label, relay_label, has_attachment, delivery_status, display_time`,
        [conversationId, senderId, trimmedText || null, hasAttachment, displayTime]
      );
      const msgRow = insertMsg.rows[0];

      if (attachment) {
        const sizeBytes = Number(attachment.sizeBytes || 0);
        const sizeLabel = attachment.sizeLabel || formatFileSize(sizeBytes);
        const badge = (attachment.badge || "FILE").toUpperCase().slice(0, 8);
        const attRes = await client.query(
          `INSERT INTO message_attachments (
             message_id, file_name, file_badge, mime_type, size_bytes, size_label, subtitle_label
           )
           VALUES ($1, $2, $3, $4, $5, $6, $7)
           RETURNING file_name, file_badge, size_label, subtitle_label`,
          [
            msgRow.id,
            attachment.fileName,
            badge,
            attachment.mimeType || "application/octet-stream",
            sizeBytes,
            sizeLabel,
            `${sizeLabel} · Tap to download`,
          ]
        );
        const att = attRes.rows[0];
        msgRow.attachment_name = att.file_name;
        msgRow.attachment_badge = att.file_badge;
        msgRow.attachment_size_label = att.size_label;
        msgRow.attachment_subtitle = att.subtitle_label;
      }

      const preview = trimmedText || `Shared ${attachment.fileName}`;
      await client.query(
        `UPDATE conversations
         SET last_message_preview = $2,
             display_time = 'Just now',
             last_activity_at = NOW(),
             unread = FALSE
         WHERE id = $1`,
        [conversationId, preview]
      );

      return mapMessageRow(msgRow);
    });
  }

  async function listAnnouncements() {
    const { rows } = await db.query(
      `SELECT id, tag, title, body, author_name, author_initials, author_color, featured, display_date
       FROM announcements
       ORDER BY featured DESC, created_at DESC, id DESC`
    );
    return rows.map(mapAnnouncementRow);
  }

  async function createAnnouncement({ tag, title, text, authorId = "me" }) {
    const cleanTitle = typeof title === "string" ? title.trim() : "";
    const cleanBody = typeof text === "string" ? text.trim() : "";
    if (!cleanTitle || !cleanBody) {
      const error = new Error("Announcement title and details are required");
      error.statusCode = 400;
      throw error;
    }

    const userRes = await db.query(
      `SELECT id, full_name, initials, avatar_color FROM users WHERE id = $1`,
      [authorId]
    );
    const author = userRes.rows[0] || {
      id: null,
      full_name: "Arjun Mehta",
      initials: "A",
      avatar_color: "avatar-me",
    };

    const { rows } = await db.query(
      `INSERT INTO announcements (
         tag, title, body, author_id, author_name, author_initials, author_color, featured, display_date
       )
       VALUES ($1, $2, $3, $4, $5, $6, $7, FALSE, 'Just now')
       RETURNING id, tag, title, body, author_name, author_initials, author_color, featured, display_date`,
      [tag, cleanTitle, cleanBody, author.id, author.full_name, author.initials, author.avatar_color]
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
      `SELECT id, category, title, description, note_type, author_name, author_initials,
              author_color, file_name, size_label, available_offline, display_date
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
    fileName = null,
    mimeType = null,
    sizeBytes = 0,
    sizeLabel = null,
    authorId = "me",
  }) {
    const cleanTitle = typeof title === "string" ? title.trim() : "";
    const cleanDesc = typeof text === "string" ? text.trim() : "";
    if (!cleanTitle || !cleanDesc) {
      const error = new Error("Note title and description are required");
      error.statusCode = 400;
      throw error;
    }

    const userRes = await db.query(
      `SELECT id, full_name, initials, avatar_color FROM users WHERE id = $1`,
      [authorId]
    );
    const author = userRes.rows[0] || {
      id: null,
      full_name: "Arjun Mehta",
      initials: "A",
      avatar_color: "avatar-me",
    };

    const numericSize = Math.max(0, Number(sizeBytes) || 0);
    const resolvedSizeLabel = sizeLabel || formatFileSize(numericSize);

    const { rows } = await db.query(
      `INSERT INTO shared_notes (
         category, title, description, note_type, author_id, author_name,
         author_initials, author_color, file_name, mime_type, size_bytes, size_label, display_date
       )
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, 'Just now')
       RETURNING id, category, title, description, note_type, author_name, author_initials,
                 author_color, file_name, size_label, available_offline, display_date`,
      [
        category,
        cleanTitle,
        cleanDesc,
        type,
        author.id,
        author.full_name,
        author.initials,
        author.avatar_color,
        fileName,
        mimeType,
        numericSize,
        resolvedSizeLabel,
      ]
    );
    return mapNoteRow(rows[0]);
  }

  async function listTransfers() {
    const [transfersRes, filesRes] = await Promise.all([
      db.query(
        `SELECT id, direction, peer_id, peer_name, peer_initials, peer_color,
                status, progress, display_time
         FROM file_transfers
         ORDER BY created_at DESC, id DESC`
      ),
      db.query(
        `SELECT transfer_id, file_name, size_bytes, mime_type
         FROM transfer_files
         ORDER BY id ASC`
      ),
    ]);

    const filesByTransfer = new Map();
    for (const f of filesRes.rows) {
      if (!filesByTransfer.has(f.transfer_id)) filesByTransfer.set(f.transfer_id, []);
      filesByTransfer.get(f.transfer_id).push({
        name: f.file_name,
        size: Number(f.size_bytes),
        type: f.mime_type,
      });
    }

    return transfersRes.rows.map((t) => ({
      id: t.id,
      direction: t.direction,
      peerId: t.peer_id,
      name: t.peer_name,
      initials: t.peer_initials,
      color: t.peer_color,
      status: t.status,
      progress: Number(t.progress),
      time: t.display_time,
      files: filesByTransfer.get(t.id) || [],
    }));
  }

  async function createTransfer({ direction = "outgoing", peerId, files = [], status = "sent", progress = 100 }) {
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

      const transferId = `${direction}-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
      const transferRes = await client.query(
        `INSERT INTO file_transfers (
           id, direction, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time
         )
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, 'Just now')
         RETURNING id, direction, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time`,
        [
          transferId,
          direction,
          peer.id,
          peer.full_name,
          peer.initials,
          peer.avatar_color,
          status,
          Math.max(0, Math.min(100, Number(progress) || 0)),
        ]
      );

      const insertedFiles = [];
      for (const file of files) {
        const sizeBytes = Math.max(0, Number(file.size) || 0);
        const mimeType = file.type || "application/octet-stream";
        await client.query(
          `INSERT INTO transfer_files (transfer_id, file_name, size_bytes, mime_type)
           VALUES ($1, $2, $3, $4)`,
          [transferId, file.name, sizeBytes, mimeType]
        );
        insertedFiles.push({ name: file.name, size: sizeBytes, type: mimeType });
      }

      const row = transferRes.rows[0];
      return {
        id: row.id,
        direction: row.direction,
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
           display_time = 'Just now'
       WHERE id = $1
       RETURNING id, direction, peer_id, peer_name, peer_initials, peer_color, status, progress, display_time`,
      [transferId, status, resolvedProgress]
    );
    if (!rows.length) return null;

    const filesRes = await db.query(
      `SELECT file_name, size_bytes, mime_type FROM transfer_files WHERE transfer_id = $1 ORDER BY id ASC`,
      [transferId]
    );
    const t = rows[0];
    return {
      id: t.id,
      direction: t.direction,
      peerId: t.peer_id,
      name: t.peer_name,
      initials: t.peer_initials,
      color: t.peer_color,
      status: t.status,
      progress: Number(t.progress),
      time: t.display_time,
      files: filesRes.rows.map((f) => ({
        name: f.file_name,
        size: Number(f.size_bytes),
        type: f.mime_type,
      })),
    };
  }

  async function clearCompletedTransfers() {
    const { rows } = await db.query(
      `DELETE FROM file_transfers
       WHERE status NOT IN ('waiting', 'sending')
       RETURNING id`
    );
    return { deletedCount: rows.length };
  }

  async function getBootstrap() {
    const [me, mesh, people, allMessagesRes, announcements, notes, fileTransfers] = await Promise.all([
      getSelfUser(),
      getMeshStatus(),
      listConversations(),
      db.query(
        `SELECT m.id, m.conversation_id, m.sender_id, m.entry_type, m.body, m.day_label,
                m.relay_label, m.has_attachment, m.delivery_status, m.display_time,
                a.file_name AS attachment_name, a.file_badge AS attachment_badge,
                a.size_label AS attachment_size_label, a.subtitle_label AS attachment_subtitle
         FROM messages m
         LEFT JOIN message_attachments a ON a.message_id = m.id
         ORDER BY m.conversation_id ASC, m.created_at ASC, m.id ASC`
      ),
      listAnnouncements(),
      listNotes(),
      listTransfers(),
    ]);

    const messagesByPerson = {};
    for (const conv of people) {
      messagesByPerson[conv.id] = [];
    }
    for (const row of allMessagesRes.rows) {
      if (!messagesByPerson[row.conversation_id]) {
        messagesByPerson[row.conversation_id] = [];
      }
      messagesByPerson[row.conversation_id].push(mapMessageRow(row));
    }

    return {
      me,
      mesh,
      people,
      messagesByPerson,
      announcements,
      notes,
      fileTransfers,
    };
  }

  async function syncMeshPeer({ peerHexId, fullName, roleLabel = "Nearby BLE Peer", campus = "JSS Campus", signalBars = 5 }) {
    const cleanHex = typeof peerHexId === "string" ? peerHexId.trim().toLowerCase() : "";
    if (!/^[0-9a-f]{32}$/.test(cleanHex)) {
      const error = new Error("peerHexId must be a 32-character lowercase hex PeerId");
      error.statusCode = 400;
      throw error;
    }
    const cleanName = typeof fullName === "string" && fullName.trim() ? fullName.trim() : `Peer ${cleanHex.slice(0, 6).toUpperCase()}`;
    const parts = cleanName.split(/\s+/).filter(Boolean);
    const initials = (parts.length > 1 ? `${parts[0][0]}${parts[1][0]}` : cleanName.slice(0, 2)).toUpperCase();
    const id = `peer-${cleanHex.slice(0, 12)}`;

    const { rows } = await db.query(
      `INSERT INTO users (id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, is_self, is_nearby, signal_bars, last_seen_at)
       VALUES ($1, $2, $3, $4, 'avatar-maya', $5, $6, 'BLE Connected', FALSE, TRUE, $7, NOW())
       ON CONFLICT (peer_hex_id) DO UPDATE SET
         full_name = EXCLUDED.full_name,
         initials = EXCLUDED.initials,
         role_label = EXCLUDED.role_label,
         campus = EXCLUDED.campus,
         status_label = 'BLE Connected',
         is_nearby = TRUE,
         signal_bars = EXCLUDED.signal_bars,
         last_seen_at = NOW()
       RETURNING id, peer_hex_id, full_name, initials, avatar_color, role_label, campus, status_label, signal_bars`,
      [id, cleanHex, cleanName, initials, roleLabel, campus, Math.max(0, Math.min(5, Number(signalBars) || 5))]
    );
    const p = rows[0];
    return {
      id: p.id,
      peerHexId: p.peer_hex_id,
      name: p.full_name,
      initials: p.initials,
      color: p.avatar_color,
      role: p.role_label,
      campus: p.campus,
      status: p.status_label,
      signalBars: Number(p.signal_bars),
    };
  }

  return {
    getBootstrap,
    getMeshStatus,
    syncMeshPeer,
    listConversations,
    markConversationRead,
    listMessages,
    createMessage,
    listAnnouncements,
    createAnnouncement,
    listNotes,
    createNote,
    listTransfers,
    createTransfer,
    updateTransferStatus,
    clearCompletedTransfers,
  };
}
