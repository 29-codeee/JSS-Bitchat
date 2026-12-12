// JSS BitChat — 100% Real PostgreSQL + Live SSE Frontend (Zero Dummy Data)

const STORAGE_USER_ID = "jss_bitchat_user_id";

let currentUser = null;
let allUsers = [];
let people = [];
let messagesByPerson = {};
let announcements = [];
let notes = [];
let fileTransfers = [];
let meshState = { nearbyCount: 0, signalBars: 0, peers: [] };

let activePerson = null;
let activeView = "messages";
let activeConvFilter = "all";
let activeNoteCategory = "All notes";
let shareMode = "send";
let selectedPeer = null;
let selectedFiles = [];
let toastTimer;
let sseSource = null;

function getStoredUserId() {
  return localStorage.getItem(STORAGE_USER_ID) || "";
}

async function apiRequest(url, options = {}) {
  const userId = getStoredUserId();
  const headers = {
    "Content-Type": "application/json",
    ...(userId ? { "x-user-id": userId } : {}),
    ...(options.headers || {}),
  };
  const response = await fetch(url, { ...options, headers });
  if (!response.ok) {
    const payload = await response.json().catch(() => ({}));
    throw new Error(payload.error || `Request failed (${response.status})`);
  }
  return response.json();
}

function fileToBase64(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = String(reader.result || "");
      const idx = result.indexOf(",");
      resolve(idx >= 0 ? result.slice(idx + 1) : result);
    };
    reader.onerror = () => reject(new Error(`Could not read ${file.name}`));
    reader.readAsDataURL(file);
  });
}

async function uploadRealFile(file) {
  if (file.size > 10 * 1024 * 1024) {
    throw new Error(`${file.name} exceeds 10 MB upload limit`);
  }
  const dataBase64 = await fileToBase64(file);
  const { file: saved } = await apiRequest("/api/files", {
    method: "POST",
    body: JSON.stringify({
      fileName: file.name,
      mimeType: file.type || "application/octet-stream",
      sizeBytes: file.size,
      dataBase64,
    }),
  });
  return saved;
}

function escapeHtml(text) {
  return String(text ?? "").replace(/[&<>"']/g, (char) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  })[char]);
}

function formatFileSize(bytes) {
  if (!bytes) return "0 B";
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function avatar(entity, extra = "") {
  if (!entity) return `<span class="avatar avatar-me ${extra}">?</span>`;
  return `<span class="avatar ${escapeHtml(entity.color || "avatar-me")} ${extra}">${escapeHtml(entity.initials || "?")}</span>`;
}

function showToast(message) {
  const toast = document.querySelector("#toast");
  if (!toast) return;
  toast.textContent = message;
  toast.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.remove("show"), 3000);
}

function updateChrome() {
  const labels = {
    messages: "Messages",
    announcements: "Announcements",
    notes: "Shared notes",
    files: "File sharing",
  };
  document.querySelector("#page-label").textContent = labels[activeView] || "Messages";
  document.querySelector("#campus-label").textContent = currentUser?.campus || "JSSATE Bengaluru";

  const unreadCount = people.filter((p) => p.unread).length;
  const msgCountEl = document.querySelector('[data-view="messages"] .nav-count');
  if (msgCountEl) {
    msgCountEl.textContent = String(unreadCount);
    msgCountEl.style.display = unreadCount > 0 ? "" : "none";
  }
  const annCountEl = document.querySelector('[data-view="announcements"] .nav-count');
  if (annCountEl) {
    annCountEl.textContent = String(announcements.length);
  }

  const nearbyCount = meshState.nearbyCount ?? 0;
  const meshSub = document.querySelector(".mesh-subtitle");
  if (meshSub) {
    meshSub.textContent = `${nearbyCount} peer${nearbyCount === 1 ? "" : "s"} active`;
  }
  const avatarsWrap = document.querySelector("#mesh-avatars");
  if (avatarsWrap) {
    const shown = (meshState.peers || []).slice(0, 3);
    const extra = Math.max(0, (meshState.peers || []).length - 3);
    const styles = ["a-green", "a-peach", "a-blue"];
    avatarsWrap.innerHTML =
      shown.map((p, i) => `<span class="tiny-avatar ${styles[i % styles.length]}" title="${escapeHtml(p.name)}">${escapeHtml(p.initials)}</span>`).join("") +
      (extra > 0 ? `<span class="tiny-avatar a-yellow">+${extra}</span>` : "");
  }

  const profileAvatar = document.querySelector("#profile-avatar");
  const profileName = document.querySelector("#profile-name");
  const profileRole = document.querySelector("#profile-role");
  if (currentUser) {
    profileAvatar.textContent = currentUser.initials;
    profileAvatar.className = `avatar ${currentUser.color || "avatar-me"}`;
    profileName.textContent = currentUser.name;
    profileRole.textContent = currentUser.role;
  } else {
    profileAvatar.textContent = "?";
    profileName.textContent = "Set up profile";
    profileRole.textContent = "Click to join campus";
  }
}

async function refreshFromServer(silent = false) {
  try {
    const data = await apiRequest("/api/bootstrap");
    currentUser = data.me || null;
    allUsers = Array.isArray(data.users) ? data.users : [];
    people = Array.isArray(data.people) ? data.people : [];
    messagesByPerson = data.messagesByPerson || {};
    announcements = Array.isArray(data.announcements) ? data.announcements : [];
    notes = Array.isArray(data.notes) ? data.notes : [];
    fileTransfers = Array.isArray(data.fileTransfers) ? data.fileTransfers : [];
    meshState = data.mesh || { nearbyCount: 0, signalBars: 0, peers: [] };

    if (!activePerson || !people.some((p) => p.id === activePerson)) {
      activePerson = people[0]?.id || null;
    }
    const otherUsers = allUsers.filter((u) => !currentUser || u.id !== currentUser.id);
    if (!selectedPeer || !otherUsers.some((u) => u.id === selectedPeer)) {
      selectedPeer = otherUsers[0]?.id || null;
    }

    const pill = document.querySelector("#connection-pill");
    if (pill) pill.innerHTML = `<span class="live-dot"></span> Live · PostgreSQL`;
    render();

    if (!currentUser && !document.querySelector(".modal-backdrop")) {
      openProfileModal(true);
    }
  } catch (err) {
    const pill = document.querySelector("#connection-pill");
    if (pill) pill.innerHTML = `<span class="live-dot" style="background:#c46a64"></span> Server offline`;
    if (!silent) showToast(err.message || "Could not connect to server");
  }
}

function connectLiveEvents() {
  if (sseSource) sseSource.close();
  try {
    sseSource = new EventSource("/api/events");
    for (const evt of [
      "user_updated",
      "peer_synced",
      "conversation_created",
      "conversation_updated",
      "message_created",
      "announcement_created",
      "note_created",
      "transfer_created",
      "transfer_updated",
    ]) {
      sseSource.addEventListener(evt, () => {
        refreshFromServer(true);
      });
    }
  } catch {
    // Fallback if SSE unavailable
  }
}

function renderMessage(message) {
  if (message.day) return `<div class="day-divider">${escapeHtml(message.day)}</div>`;
  if (message.relay) {
    return `<div class="relay-banner"><svg viewBox="0 0 24 24"><circle cx="6" cy="12" r="2"/><circle cx="18" cy="6" r="2"/><circle cx="18" cy="18" r="2"/><path d="m8 11 8-4M8 13l8 4"/></svg><span>${escapeHtml(message.relayLabel || "Relayed via campus mesh")}</span></div>`;
  }
  const isMine = currentUser && message.from === currentUser.id;
  const senderAvatar = isMine
    ? avatar(currentUser)
    : avatar({ initials: message.senderInitials || "?", color: message.senderColor || "avatar-maya" });

  let bubbleHtml = "";
  if (message.attachment && message.attachmentFile) {
    const f = message.attachmentFile;
    const inner = `<span class="file-icon">${escapeHtml(f.badge)}</span><span class="file-copy"><strong>${escapeHtml(f.name)}</strong><small>${escapeHtml(f.subtitle)}</small></span>`;
    bubbleHtml += f.url
      ? `<a class="message-bubble attachment-bubble" href="${escapeHtml(f.url)}" download="${escapeHtml(f.name)}" style="text-decoration:none;color:inherit">${inner}</a>`
      : `<div class="message-bubble attachment-bubble">${inner}</div>`;
  }
  if (message.text) {
    bubbleHtml += `<div class="message-bubble">${escapeHtml(message.text)}</div>`;
  }

  return `<div class="message-row ${isMine ? "mine" : ""}">${senderAvatar}<div class="message-content">${isMine ? "" : `<span class="message-sender">${escapeHtml(message.senderName || "Campus member")}</span>`}${bubbleHtml}<div class="message-meta">${escapeHtml(message.time)}${isMine ? ' <span class="read-mark">✓✓</span>' : ""}<button type="button" class="msg-delete-btn" data-action="delete-message" data-message-id="${escapeHtml(message.id)}" title="Delete message">Delete</button></div></div></div>`;
}

function renderSharedFiles(person) {
  const files = Array.isArray(person.sharedFiles) ? person.sharedFiles : [];
  if (!files.length) return `<div class="empty-state" style="padding:10px 0">No shared files in this chat yet.</div>`;
  return files
    .map((f) => {
      const tag = f.url ? `a href="${escapeHtml(f.url)}" download="${escapeHtml(f.name)}" style="text-decoration:none;color:inherit"` : "div";
      const end = f.url ? "a" : "div";
      return `<${tag} class="shared-file"><span class="file-icon">${escapeHtml(f.badge)}</span><span><strong>${escapeHtml(f.name)}</strong><small>${escapeHtml(f.size)} · ${escapeHtml(f.time)}</small></span></${end}>`;
    })
    .join("");
}

function renderGroupMembersSection(person) {
  if (!person.group) return "";
  const isCustomGroup = person.id !== "campus-broadcast";
  const members = Array.isArray(person.members) ? person.members : [];
  const memberRows = members.length
    ? members
        .map((m) => {
          const isMe = currentUser && m.id === currentUser.id;
          return `<div class="group-member-row">${avatar(m)}<span class="group-member-copy"><strong>${escapeHtml(m.name)}${isMe ? " (You)" : ""}</strong><small>${escapeHtml(m.role)}</small></span>${m.memberRole === "admin" ? '<span class="member-badge">Admin</span>' : ""}</div>`;
        })
        .join("")
    : `<div class="empty-state" style="padding:8px 0">No members listed yet.</div>`;

  return `<div class="info-section">
    <div class="info-section-head">
      <h3>Members (${members.length || person.memberCount || 1})</h3>
      ${isCustomGroup ? `<button class="text-button" data-action="add-group-members">+ Add people</button>` : ""}
    </div>
    <div class="group-members-list">${memberRows}</div>
    ${isCustomGroup ? `<button class="secondary-button leave-group-btn" data-action="leave-group">Leave group</button>` : ""}
  </div>`;
}

function renderContactRow(p) {
  const badge = p.group
    ? `<span class="group-pill">${p.id === "campus-broadcast" ? "Campus" : `Group · ${p.memberCount || 1}`}</span>`
    : "";
  return `<div class="contact-row ${p.id === activePerson ? "selected" : ""}" data-person="${escapeHtml(p.id)}" tabindex="0" role="button">${avatar(p)}<div class="contact-copy"><div class="contact-title"><strong>${escapeHtml(p.name)}</strong>${badge}<time>${escapeHtml(p.time)}</time></div><span class="contact-preview">${escapeHtml(p.preview)}</span></div>${p.unread ? '<span class="unread-dot"></span>' : ""}</div>`;
}

function renderMessages() {
  const person = people.find((item) => item.id === activePerson) || people[0];
  const msgs = person ? messagesByPerson[person.id] || [] : [];
  const visibleContacts =
    activeConvFilter === "groups"
      ? people.filter((p) => p.group)
      : activeConvFilter === "unread"
        ? people.filter((p) => p.unread)
        : people;
  const isCustomGroup = person && person.group && person.id !== "campus-broadcast";

  return `<div class="messages-layout">
    <section class="conversation-list" aria-label="Conversations">
      <div class="list-heading">
        <h1>Messages</h1>
        <div class="list-heading-actions">
          <button class="new-group-btn" aria-label="Create group" data-action="new-group" title="Create a group with people">New group</button>
          <button class="new-message" aria-label="New chat" data-action="new-message" title="Start direct chat or group">+</button>
        </div>
      </div>
      <label class="list-search"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10.8" cy="10.8" r="6.8"/><path d="m16 16 4 4"/></svg><input id="contact-search" placeholder="Search conversations..." aria-label="Search conversations" /></label>
      <div class="list-filter">
        <button class="filter-tab ${activeConvFilter === "all" ? "active" : ""}" data-filter="all">All</button>
        <button class="filter-tab ${activeConvFilter === "groups" ? "active" : ""}" data-filter="groups">Groups</button>
        <button class="filter-tab ${activeConvFilter === "unread" ? "active" : ""}" data-filter="unread">Unread</button>
      </div>
      <div id="contacts">${visibleContacts.map(renderContactRow).join("") || `<div class="empty-state">${activeConvFilter === "groups" ? 'No groups yet. Click "New group" to create one.' : activeConvFilter === "unread" ? "All caught up." : "Click + to start a conversation."}</div>`}</div>
    </section>
    ${person ? `<section class="chat-panel" aria-label="Chat with ${escapeHtml(person.name)}">
      <div class="chat-heading">${avatar(person)}<div class="chat-person"><strong>${escapeHtml(person.name)}</strong><small><span class="online-dot"></span>${escapeHtml(person.status)}</small></div>
        <div class="chat-actions">
          ${isCustomGroup ? `<button class="secondary-button chat-add-btn" data-action="add-group-members" title="Add people to group">+ Add people</button>` : ""}
          <button class="secondary-button chat-delete-btn" data-action="delete-chat" title="${person.id === "campus-broadcast" ? "Clear messages" : "Delete chat"}">${person.id === "campus-broadcast" ? "Clear chat" : "Delete chat"}</button>
          <button class="icon-button" aria-label="Search conversation" data-action="search-chat"><svg viewBox="0 0 24 24"><circle cx="10.8" cy="10.8" r="6.8"/><path d="m16 16 4 4"/></svg></button>
        </div>
      </div>
      <div class="relay-banner"><svg viewBox="0 0 24 24"><circle cx="6" cy="12" r="2"/><circle cx="18" cy="6" r="2"/><circle cx="18" cy="18" r="2"/><path d="m8 11 8-4M8 13l8 4"/></svg><span>${escapeHtml(person.relaySummary || "Campus mesh channel")}</span></div>
      <div class="message-stream" id="message-stream">${msgs.length ? msgs.map((m) => renderMessage(m)).join("") : '<div class="empty-state">No messages yet. Write the first message below!</div>'}</div>
      <div class="composer-wrap"><form class="composer" id="message-form"><input id="chat-attach-input" type="file" hidden /><textarea id="message-input" rows="1" placeholder="Write a message..." aria-label="Write a message"></textarea><div class="composer-bottom"><div class="composer-tools"><button type="button" class="tool-button" aria-label="Attach a file" data-action="attach" title="Attach file">＋</button><button type="button" class="tool-button" aria-label="Add emoji" data-action="emoji" title="Emoji">☺</button></div><button type="submit" class="send-button">Send <svg viewBox="0 0 24 24"><path d="m22 2-7 20-4-9-9-4Z"/><path d="M22 2 11 13"/></svg></button></div></form><div class="composer-hint">Persisted in PostgreSQL · Syncs live across connected devices</div></div>
    </section>
    <aside class="info-panel"><div class="info-title">${person.group ? "Group details" : "Conversation details"}</div><div class="info-person">${avatar(person)}<strong>${escapeHtml(person.name)}</strong><small>${escapeHtml(person.role)}</small></div>${renderGroupMembersSection(person)}<div class="info-section"><h3>Shared files</h3>${renderSharedFiles(person)}</div></aside>` : `<section class="chat-panel"><div class="empty-state">Select or create a conversation to start messaging.</div></section>`}
  </div>`;
}

function renderAnnouncements() {
  return `<div class="page-content"><div class="page-heading"><div><div class="eyebrow">Campus bulletin</div><h1>Announcements</h1><p>Real campus updates persisted in PostgreSQL and synced live.</p></div><button class="primary-button" data-action="new-announcement"><span>＋</span> Post an update</button></div>${announcements.length ? `<div class="announcement-grid">${announcements.map((item) => `<article class="announcement-card ${item.featured ? "featured" : ""}"><div class="card-topline"><span class="tag ${item.tag === "Academic" ? "orange" : ""}">${escapeHtml(item.tag)}</span><time class="card-date">${escapeHtml(item.date)}</time></div><h2>${escapeHtml(item.title)}</h2><p>${escapeHtml(item.text)}</p><div class="announcement-footer"><span class="avatar ${escapeHtml(item.color)}">${escapeHtml(item.initials)}</span><span>Posted by <strong>${escapeHtml(item.author)}</strong></span><button class="card-action" data-action="announcement-share">Copy ↗</button><button class="card-action danger-link" data-action="delete-announcement" data-announcement-id="${escapeHtml(item.id)}">Delete</button></div></article>`).join("")}</div>` : '<div class="empty-state">No announcements posted yet. Click "Post an update" to publish the first one.</div>'}</div>`;
}

function renderNotes(category = activeNoteCategory) {
  activeNoteCategory = category;
  const visible = category === "All notes" ? notes : notes.filter((n) => n.category === category);
  return `<div class="page-content"><div class="page-heading"><div><div class="eyebrow">Knowledge, passed along</div><h1>Shared notes</h1><p>Upload real study PDFs and notes so classmates can download them anytime.</p></div><button class="primary-button" data-action="upload-note"><span>＋</span> Share notes</button></div><div class="note-toolbar"><div class="note-categories">${["All notes", "Computer Science", "Biology", "Mathematics"].map((item) => `<button class="category-chip ${category === item ? "active" : ""}" data-category="${item}">${item}</button>`).join("")}</div></div>${visible.length ? `<div class="notes-grid">${visible.map((note) => `<article class="note-card" data-note-url="${escapeHtml(note.fileUrl || "")}" data-note-name="${escapeHtml(note.fileName || note.title)}" tabindex="0"><span class="note-type">${escapeHtml(note.type)} · ${escapeHtml(note.category)}</span><h2>${escapeHtml(note.title)}</h2><p>${escapeHtml(note.text)}</p><div class="note-meta"><span class="avatar ${escapeHtml(note.color)}">${escapeHtml(note.initials)}</span><strong>${escapeHtml(note.author)}</strong><span>${escapeHtml(note.date)} · ${escapeHtml(note.size)}${note.fileUrl ? " · ↓" : ""}</span><button type="button" class="card-action danger-link" data-action="delete-note" data-note-id="${escapeHtml(note.id)}">Delete</button></div></article>`).join("")}</div>` : '<div class="empty-state">No study notes uploaded in this subject yet. Click "Share notes" to upload one.</div>'}</div>`;
}

function fileKind(file) {
  const type = file.type || "";
  const extension = (file.name || "").split(".").pop().toLowerCase();
  if (type.startsWith("image/") || ["jpg", "jpeg", "png", "gif", "webp", "heic"].includes(extension)) return "photo";
  if (type.startsWith("video/") || ["mp4", "mov", "webm", "mkv", "avi"].includes(extension)) return "video";
  return "document";
}

function fileBadge(file) {
  const kind = fileKind(file);
  const ext = (file.name || "FILE").split(".").pop().toUpperCase().slice(0, 4);
  return `<span class="transfer-file-icon ${kind}">${kind === "photo" ? "IMG" : kind === "video" ? "VID" : escapeHtml(ext)}</span>`;
}

function transferFileMarkup(file) {
  const dl = file.url
    ? `<a href="${escapeHtml(file.url)}" download="${escapeHtml(file.name)}" class="text-button" style="margin-left:auto">Download ↓</a>`
    : "";
  return `<div class="transfer-file">${fileBadge(file)}<span class="transfer-file-copy"><strong title="${escapeHtml(file.name)}">${escapeHtml(file.name)}</strong><small>${formatFileSize(file.size)}</small></span>${dl}</div>`;
}

function renderTransferCard(transfer) {
  const totalSize = transfer.files.reduce((sum, f) => sum + Number(f.size || 0), 0);
  const isWaitingIncoming = transfer.direction === "incoming" && transfer.status === "waiting";
  const statusLabel = {
    waiting: transfer.direction === "incoming" ? "Sent you files" : "Waiting for peer to accept",
    sending: `Transferring · ${transfer.progress || 0}%`,
    sent: "Sent",
    received: "Received",
    declined: "Declined",
  }[transfer.status] || transfer.status;

  return `<article class="transfer-card ${isWaitingIncoming ? "incoming-request" : ""}">
    <div class="transfer-card-head"><span class="transfer-peer">${avatar({ initials: transfer.initials, color: transfer.color })}<span><strong>${escapeHtml(transfer.name)}</strong><small>${escapeHtml(statusLabel)} · ${escapeHtml(transfer.time)}</small></span></span><span class="transfer-state ${escapeHtml(transfer.status)}">${isWaitingIncoming ? "INCOMING" : escapeHtml(transfer.status.toUpperCase())}</span></div>
    <div class="transfer-files">${transfer.files.map(transferFileMarkup).join("")}</div>
    <div class="transfer-card-foot"><span>${transfer.files.length} file${transfer.files.length === 1 ? "" : "s"} · ${formatFileSize(totalSize)}</span>
    ${isWaitingIncoming ? `<span class="transfer-actions"><button class="secondary-button" data-transfer-action="decline" data-transfer-id="${escapeHtml(transfer.id)}">Decline</button><button class="primary-button" data-transfer-action="accept" data-transfer-id="${escapeHtml(transfer.id)}">Accept files</button><button class="card-action danger-link" data-action="delete-transfer" data-transfer-id="${escapeHtml(transfer.id)}">Delete</button></span>` : `<span class="transfer-actions"><span class="transfer-finished">${transfer.status === "declined" ? "Not accepted" : transfer.status === "waiting" ? "Pending" : "✓ Ready"}</span><button class="card-action danger-link" data-action="delete-transfer" data-transfer-id="${escapeHtml(transfer.id)}">Delete</button></span>`}</div>
  </article>`;
}

function renderFileSharing() {
  const peers = allUsers.filter((u) => !currentUser || u.id !== currentUser.id);
  const waitingIncoming = fileTransfers.filter((t) => t.direction === "incoming" && t.status === "waiting");
  const completedOrOutgoing = fileTransfers.filter((t) => !(t.direction === "incoming" && t.status === "waiting"));

  return `<div class="page-content share-page">
    <div class="page-heading"><div><div class="eyebrow">Real peer-to-peer transfers</div><h1>Share files</h1><p>Upload and send real files to registered classmates or nearby BLE peers.</p></div><span class="share-peer-status"><span class="live-dot"></span> ${peers.length} peer${peers.length === 1 ? "" : "s"} available</span></div>
    <div class="share-mode-tabs" role="tablist"><button class="share-mode ${shareMode === "send" ? "active" : ""}" data-share-mode="send"><span class="mode-icon">↑</span><span><strong>Send files</strong><small>Upload & deliver to a peer</small></span></button><button class="share-mode ${shareMode === "receive" ? "active" : ""}" data-share-mode="receive"><span class="mode-icon">↓</span><span><strong>Receive & history</strong><small>Accept & download files</small></span>${waitingIncoming.length ? `<span class="incoming-count">${waitingIncoming.length}</span>` : ""}</button></div>
    ${shareMode === "send" ? `<div class="share-content">
      <section class="share-main-column">
        <div class="section-heading"><span><strong>Choose files to send</strong><small>Up to 10 MB per file</small></span></div>
        <div class="drop-zone" id="file-drop-zone"><input id="share-file-input" type="file" multiple hidden /><span class="drop-icon">↑</span><strong>Drop files here to share</strong><small>Photos, PDFs, slides, and documents</small><button class="secondary-button" type="button" data-action="pick-files">Browse files</button></div>
        ${selectedFiles.length ? `<div class="selected-files"><div class="selected-files-heading"><strong>Selected files <span>${selectedFiles.length}</span></strong><button class="text-button" data-action="clear-files">Remove all</button></div>${selectedFiles.map((entry, idx) => `<div class="selected-file-row">${entry.previewUrl ? `<img class="selected-file-thumb" src="${entry.previewUrl}" alt="" />` : fileBadge(entry.file)}<span class="transfer-file-copy"><strong>${escapeHtml(entry.file.name)}</strong><small>${fileKind(entry.file)} · ${formatFileSize(entry.file.size)}</small></span><button class="remove-file" data-action="remove-file" data-file-index="${idx}">×</button></div>`).join("")}</div>` : ""}
      </section>
      <aside class="send-sidebar"><div class="section-heading"><span><strong>Send to</strong><small>Choose a campus peer</small></span></div><div class="peer-list">${peers.length ? peers.map((peer) => `<button class="peer-option ${selectedPeer === peer.id ? "selected" : ""}" data-peer-select="${escapeHtml(peer.id)}">${avatar(peer)}<span><strong>${escapeHtml(peer.name)}</strong><small><span class="online-dot"></span>${escapeHtml(peer.status)}</small></span><span class="peer-check">${selectedPeer === peer.id ? "✓" : ""}</span></button>`).join("") : '<div class="empty-state" style="padding:14px 4px">No other peers registered yet. Open this app in another tab/device and sign in to test live transfers!</div>'}</div><div class="send-summary"><span>Selected</span><strong>${selectedFiles.length} file${selectedFiles.length === 1 ? "" : "s"}</strong><small>${formatFileSize(selectedFiles.reduce((s, e) => s + e.file.size, 0))} total</small></div><button class="primary-button send-files-button" data-action="send-files" ${selectedFiles.length && selectedPeer ? "" : "disabled"}>Send files <span>→</span></button></aside>
    </div>` : `<div class="receive-content">${waitingIncoming.length ? `<div class="section-heading"><span><strong>Incoming requests</strong><small>Accept to save & download</small></span></div><div class="transfer-list">${waitingIncoming.map(renderTransferCard).join("")}</div>` : `<div class="receive-empty"><span class="receive-empty-icon">↓</span><strong>Ready to receive</strong><p>Incoming file transfers from classmates will appear here automatically in real time.</p></div>`}<div class="section-heading history-heading"><span><strong>Recent transfers</strong><small>Your sent and received files</small></span><button class="text-button" data-action="clear-history">Clear history</button></div><div class="transfer-list">${completedOrOutgoing.length ? completedOrOutgoing.map(renderTransferCard).join("") : '<div class="empty-state">No file transfers yet.</div>'}</div></div>`}
  </div>`;
}

function render() {
  const root = document.querySelector("#view-root");
  if (!root) return;
  root.innerHTML =
    activeView === "messages"
      ? renderMessages()
      : activeView === "announcements"
        ? renderAnnouncements()
        : activeView === "notes"
          ? renderNotes()
          : renderFileSharing();
  updateChrome();
  document.querySelectorAll(".nav-link").forEach((link) => {
    link.classList.toggle("active", link.dataset.view === activeView);
  });
  if (activeView === "messages") {
    const stream = document.querySelector("#message-stream");
    if (stream) stream.scrollTop = stream.scrollHeight;
  }
}

function showModal(title, body, submitLabel, onSubmit, { dismissible = true } = {}) {
  document.querySelector(".modal-backdrop")?.remove();
  const backdrop = document.createElement("div");
  backdrop.className = "modal-backdrop";
  backdrop.innerHTML = `<form class="modal"><div class="modal-head"><h2>${escapeHtml(title)}</h2>${dismissible ? '<button class="modal-close" type="button" aria-label="Close">×</button>' : ""}</div>${body}<div class="modal-actions">${dismissible ? '<button type="button" class="secondary-button modal-cancel">Cancel</button>' : ""}<button type="submit" class="primary-button">${escapeHtml(submitLabel)}</button></div></form>`;
  document.body.append(backdrop);
  const close = () => backdrop.remove();
  if (dismissible) {
    backdrop.querySelector(".modal-close")?.addEventListener("click", close);
    backdrop.querySelector(".modal-cancel")?.addEventListener("click", close);
    backdrop.addEventListener("click", (e) => {
      if (e.target === backdrop) close();
    });
  }
  backdrop.querySelector("form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const res = await onSubmit(backdrop);
    if (res !== false) close();
  });
  backdrop.querySelector("input,textarea,select")?.focus();
}

function openProfileModal(required = false) {
  showModal(
    currentUser ? "Edit your campus profile" : "Join JSS BitChat",
    `<label for="prof-name">Your full name</label>
     <input id="prof-name" required maxlength="60" value="${escapeHtml(currentUser?.name || "")}" placeholder="e.g. Shreya R" />
     <label for="prof-role">Department & year / role</label>
     <input id="prof-role" required maxlength="60" value="${escapeHtml(currentUser?.role || "")}" placeholder="e.g. Computer Science · Year 3" />
     <label for="prof-campus">Campus</label>
     <input id="prof-campus" required maxlength="60" value="${escapeHtml(currentUser?.campus || "JSSATE Bengaluru")}" />`,
    currentUser ? "Save profile" : "Enter Campus",
    async (modal) => {
      const fullName = modal.querySelector("#prof-name").value.trim();
      const roleLabel = modal.querySelector("#prof-role").value.trim();
      const campus = modal.querySelector("#prof-campus").value.trim();
      if (!fullName) return false;
      try {
        const { user } = await apiRequest("/api/users/register", {
          method: "POST",
          body: JSON.stringify({
            id: currentUser?.id || undefined,
            fullName,
            roleLabel,
            campus,
          }),
        });
        localStorage.setItem(STORAGE_USER_ID, user.id);
        currentUser = user;
        await refreshFromServer(true);
        showToast(`Signed in as ${user.name}`);
        return true;
      } catch (err) {
        showToast(err.message);
        return false;
      }
    },
    { dismissible: !required }
  );
}

function openNewConversationModal(initialMode = "dm") {
  if (!currentUser) {
    openProfileModal(true);
    return;
  }
  let mode = initialMode === "group" ? "group" : "dm";
  const otherUsers = allUsers.filter((u) => u.id !== currentUser.id);
  const userOptions = otherUsers.length
    ? otherUsers.map((u) => `<option value="${escapeHtml(u.id)}">${escapeHtml(u.name)} (${escapeHtml(u.role)})</option>`).join("")
    : "";

  const memberChecklist = otherUsers.length
    ? `<div class="member-picker-head">
         <label for="group-member-search" style="margin:0">Add people to group</label>
         <span id="group-selected-count" class="member-selected-count">0 selected</span>
       </div>
       ${otherUsers.length > 3 ? `<input id="group-member-search" placeholder="Search people by name..." style="margin-bottom:8px" />` : ""}
       <div class="member-picker-list" id="group-member-list">
         ${otherUsers
           .map(
             (u) => `<label class="member-pick-row" data-member-name="${escapeHtml(`${u.name} ${u.role}`.toLowerCase())}">
               <input type="checkbox" class="group-member-checkbox" value="${escapeHtml(u.id)}" />
               ${avatar(u)}
               <span class="member-pick-copy"><strong>${escapeHtml(u.name)}</strong><small>${escapeHtml(u.role)}</small></span>
             </label>`
           )
           .join("")}
       </div>`
    : `<p class="modal-helper">No other campus members registered yet. You can still create the group now and add people once they sign in.</p>`;

  showModal(
    mode === "group" ? "Create a group" : "Start a conversation",
    `<div class="modal-tabs" role="tablist">
       <button type="button" class="modal-tab ${mode === "dm" ? "active" : ""}" data-modal-tab="dm">Direct chat</button>
       <button type="button" class="modal-tab ${mode === "group" ? "active" : ""}" data-modal-tab="group">Create group</button>
     </div>
     <div id="tab-panel-dm" style="display:${mode === "dm" ? "block" : "none"}">
       ${otherUsers.length ? `<label for="dm-target">Choose a campus member</label><select id="dm-target">${userOptions}</select>` : '<p class="modal-helper">No other members registered yet. Open this app in another tab/device and sign in, or switch to Create group.</p>'}
     </div>
     <div id="tab-panel-group" style="display:${mode === "group" ? "block" : "none"}">
       <label for="group-name">Group name</label>
       <input id="group-name" maxlength="60" placeholder="e.g. CSE 6th Sem Lab Group" />
       <div style="margin-top:14px">${memberChecklist}</div>
     </div>`,
    mode === "group" ? "Create group" : "Start chat",
    async (modal) => {
      if (mode === "dm") {
        const targetUserId = modal.querySelector("#dm-target")?.value || "";
        if (!targetUserId) {
          showToast("Pick a campus member or switch to Create group");
          return false;
        }
        try {
          const res = await apiRequest("/api/conversations", {
            method: "POST",
            body: JSON.stringify({ isGroup: false, targetUserId }),
          });
          activePerson = res.id;
          await refreshFromServer(true);
          return true;
        } catch (err) {
          showToast(err.message);
          return false;
        }
      }

      const groupTitle = modal.querySelector("#group-name")?.value.trim() || "";
      if (!groupTitle) {
        showToast("Enter a group name");
        return false;
      }
      const selectedMemberIds = Array.from(modal.querySelectorAll(".group-member-checkbox:checked")).map((cb) => cb.value);
      try {
        const res = await apiRequest("/api/conversations", {
          method: "POST",
          body: JSON.stringify({ isGroup: true, title: groupTitle, memberIds: selectedMemberIds }),
        });
        activePerson = res.id;
        await refreshFromServer(true);
        showToast(`Created group "${groupTitle}" (${res.memberCount || selectedMemberIds.length + 1} members)`);
        return true;
      } catch (err) {
        showToast(err.message);
        return false;
      }
    }
  );

  const backdrop = document.querySelector(".modal-backdrop");
  if (!backdrop) return;
  const submitBtn = backdrop.querySelector('button[type="submit"]');
  const titleEl = backdrop.querySelector(".modal-head h2");

  backdrop.querySelectorAll("[data-modal-tab]").forEach((tabBtn) => {
    tabBtn.addEventListener("click", () => {
      mode = tabBtn.dataset.modalTab;
      backdrop.querySelectorAll("[data-modal-tab]").forEach((b) => b.classList.toggle("active", b === tabBtn));
      backdrop.querySelector("#tab-panel-dm").style.display = mode === "dm" ? "block" : "none";
      backdrop.querySelector("#tab-panel-group").style.display = mode === "group" ? "block" : "none";
      if (titleEl) titleEl.textContent = mode === "group" ? "Create a group" : "Start a conversation";
      if (submitBtn) submitBtn.textContent = mode === "group" ? "Create group" : "Start chat";
      if (mode === "group") backdrop.querySelector("#group-name")?.focus();
    });
  });

  const updateCount = () => {
    const count = backdrop.querySelectorAll(".group-member-checkbox:checked").length;
    const countEl = backdrop.querySelector("#group-selected-count");
    if (countEl) countEl.textContent = `${count} selected`;
  };
  backdrop.querySelectorAll(".group-member-checkbox").forEach((cb) => cb.addEventListener("change", updateCount));

  backdrop.querySelector("#group-member-search")?.addEventListener("input", (e) => {
    const q = e.target.value.toLowerCase();
    backdrop.querySelectorAll(".member-pick-row").forEach((row) => {
      row.style.display = (row.dataset.memberName || "").includes(q) ? "" : "none";
    });
  });
}

function openAddGroupMembersModal(conversation) {
  if (!currentUser) return openProfileModal(true);
  if (!conversation || !conversation.group || conversation.id === "campus-broadcast") return;

  const existingIds = new Set((conversation.members || []).map((m) => m.id));
  const candidates = allUsers.filter((u) => !existingIds.has(u.id));

  showModal(
    `Add people to ${conversation.name}`,
    candidates.length
      ? `<div class="member-picker-head">
           <label style="margin:0">Select people to add</label>
           <span id="add-selected-count" class="member-selected-count">0 selected</span>
         </div>
         <div class="member-picker-list">
           ${candidates
             .map(
               (u) => `<label class="member-pick-row">
                 <input type="checkbox" class="add-member-checkbox" value="${escapeHtml(u.id)}" />
                 ${avatar(u)}
                 <span class="member-pick-copy"><strong>${escapeHtml(u.name)}</strong><small>${escapeHtml(u.role)}</small></span>
               </label>`
             )
             .join("")}
         </div>`
      : `<p class="modal-helper">Everyone registered on this campus is already in "${escapeHtml(conversation.name)}".</p>`,
    "Add people",
    async (modal) => {
      const selectedIds = Array.from(modal.querySelectorAll(".add-member-checkbox:checked")).map((cb) => cb.value);
      if (!selectedIds.length) {
        if (!candidates.length) return true;
        showToast("Select at least one person to add");
        return false;
      }
      try {
        const res = await apiRequest(`/api/conversations/${encodeURIComponent(conversation.id)}/members`, {
          method: "POST",
          body: JSON.stringify({ memberIds: selectedIds }),
        });
        await refreshFromServer(true);
        showToast(`Added ${res.addedCount} member${res.addedCount === 1 ? "" : "s"} to ${conversation.name}`);
        return true;
      } catch (err) {
        showToast(err.message);
        return false;
      }
    }
  );

  const backdrop = document.querySelector(".modal-backdrop");
  backdrop?.querySelectorAll(".add-member-checkbox").forEach((cb) => {
    cb.addEventListener("change", () => {
      const count = backdrop.querySelectorAll(".add-member-checkbox:checked").length;
      const el = backdrop.querySelector("#add-selected-count");
      if (el) el.textContent = `${count} selected`;
    });
  });
}

function openAnnouncementModal() {
  if (!currentUser) return openProfileModal(true);
  showModal(
    "Post an announcement",
    `<label for="announcement-title">Headline</label><input id="announcement-title" required maxlength="90" placeholder="What should everyone know?" />
     <label for="announcement-body">Details</label><textarea id="announcement-body" required maxlength="500" placeholder="Add the important details..."></textarea>
     <label for="announcement-type">Category</label><select id="announcement-type"><option>Campus update</option><option>Academic</option><option>Community</option></select>`,
    "Post update",
    async (modal) => {
      const title = modal.querySelector("#announcement-title").value.trim();
      const text = modal.querySelector("#announcement-body").value.trim();
      const tag = modal.querySelector("#announcement-type").value;
      if (!title || !text) return false;
      try {
        await apiRequest("/api/announcements", {
          method: "POST",
          body: JSON.stringify({ tag, title, text }),
        });
        await refreshFromServer(true);
        showToast("Announcement published");
        return true;
      } catch (err) {
        showToast(err.message);
        return false;
      }
    }
  );
}

function openNotesModal() {
  if (!currentUser) return openProfileModal(true);
  showModal(
    "Share study notes",
    `<label for="note-title">Note title</label><input id="note-title" required maxlength="80" placeholder="e.g. Unit 4 — Computer Networks" />
     <label for="note-category">Subject</label><select id="note-category"><option>Computer Science</option><option>Biology</option><option>Mathematics</option></select>
     <label for="note-description">Short description</label><textarea id="note-description" required maxlength="240" placeholder="What will classmates find inside?"></textarea>
     <label for="note-file">Attach a file (PDF, DOC, PPT, TXT — up to 10 MB)</label><input id="note-file" type="file" required />`,
    "Upload & share",
    async (modal) => {
      const title = modal.querySelector("#note-title").value.trim();
      const text = modal.querySelector("#note-description").value.trim();
      const category = modal.querySelector("#note-category").value;
      const file = modal.querySelector("#note-file").files?.[0];
      if (!title || !text || !file) return false;
      try {
        const uploaded = await uploadRealFile(file);
        await apiRequest("/api/notes", {
          method: "POST",
          body: JSON.stringify({
            category,
            title,
            text,
            type: "Shared note",
            fileId: uploaded.id,
            fileName: uploaded.fileName,
            mimeType: uploaded.mimeType,
            sizeBytes: uploaded.sizeBytes,
            sizeLabel: uploaded.sizeLabel,
          }),
        });
        await refreshFromServer(true);
        showToast("Study note uploaded and shared");
        return true;
      } catch (err) {
        showToast(err.message);
        return false;
      }
    }
  );
}

function addSharedFiles(files) {
  Array.from(files).forEach((file) => {
    if (file.size > 10 * 1024 * 1024) {
      showToast(`${file.name} exceeds 10 MB limit`);
      return;
    }
    selectedFiles.push({
      file,
      previewUrl: file.type.startsWith("image/") ? URL.createObjectURL(file) : "",
    });
  });
  render();
}

function clearSelectedFiles() {
  selectedFiles.forEach((e) => {
    if (e.previewUrl) URL.revokeObjectURL(e.previewUrl);
  });
  selectedFiles = [];
}

async function startRealFileTransfer() {
  if (!currentUser) return openProfileModal(true);
  if (!selectedFiles.length || !selectedPeer) {
    showToast("Choose a file and a recipient peer");
    return;
  }
  try {
    showToast("Uploading files…");
    const uploadedFiles = [];
    for (const entry of selectedFiles) {
      const saved = await uploadRealFile(entry.file);
      uploadedFiles.push({
        fileId: saved.id,
        name: saved.fileName,
        size: saved.sizeBytes,
        type: saved.mimeType,
      });
    }
    await apiRequest("/api/transfers", {
      method: "POST",
      body: JSON.stringify({
        direction: "outgoing",
        peerId: selectedPeer,
        files: uploadedFiles,
        status: "waiting",
        progress: 100,
      }),
    });
    clearSelectedFiles();
    shareMode = "receive";
    await refreshFromServer(true);
    showToast("Files sent — waiting for recipient to accept");
  } catch (err) {
    showToast(err.message);
  }
}

document.addEventListener("click", async (event) => {
  const nav = event.target.closest("[data-view]");
  if (nav) {
    activeView = nav.dataset.view;
    render();
    return;
  }
  const shareModeBtn = event.target.closest("[data-share-mode]");
  if (shareModeBtn) {
    shareMode = shareModeBtn.dataset.shareMode;
    render();
    return;
  }
  const peerBtn = event.target.closest("[data-peer-select]");
  if (peerBtn) {
    selectedPeer = peerBtn.dataset.peerSelect;
    render();
    return;
  }
  const transferBtn = event.target.closest("[data-transfer-action]");
  if (transferBtn) {
    const id = transferBtn.dataset.transferId;
    const nextStatus = transferBtn.dataset.transferAction === "accept" ? "received" : "declined";
    try {
      await apiRequest(`/api/transfers/${encodeURIComponent(id)}`, {
        method: "PATCH",
        body: JSON.stringify({ status: nextStatus, progress: nextStatus === "received" ? 100 : 0 }),
      });
      await refreshFromServer(true);
      showToast(nextStatus === "received" ? "Accepted — click Download on any file" : "Transfer declined");
    } catch (err) {
      showToast(err.message);
    }
    return;
  }
  const personRow = event.target.closest("[data-person]");
  if (personRow) {
    activePerson = personRow.dataset.person;
    const p = people.find((item) => item.id === activePerson);
    if (p?.unread) {
      p.unread = false;
      apiRequest(`/api/conversations/${encodeURIComponent(activePerson)}/read`, { method: "PATCH" }).catch(() => {});
    }
    render();
    return;
  }
  const categoryBtn = event.target.closest("[data-category]");
  if (categoryBtn) {
    activeNoteCategory = categoryBtn.dataset.category;
    render();
    return;
  }
  const filterBtn = event.target.closest("[data-filter]");
  if (filterBtn) {
    activeConvFilter = filterBtn.dataset.filter || "all";
    render();
    return;
  }
  const action = event.target.closest("[data-action]")?.dataset.action;
  if (!action) {
    const noteCard = event.target.closest("[data-note-url]");
    if (noteCard) {
      const url = noteCard.dataset.noteUrl;
      if (url) {
        const a = document.createElement("a");
        a.href = url;
        a.download = noteCard.dataset.noteName || "note";
        a.click();
        showToast(`Downloading ${noteCard.dataset.noteName}`);
      } else {
        showToast("No file attached to this note");
      }
    }
    return;
  }

  if (action === "edit-profile") openProfileModal(false);
  else if (action === "new-message") openNewConversationModal("dm");
  else if (action === "new-group") openNewConversationModal("group");
  else if (action === "add-group-members") {
    const conv = people.find((item) => item.id === activePerson);
    openAddGroupMembersModal(conv);
  }
  else if (action === "leave-group") {
    const conv = people.find((item) => item.id === activePerson);
    if (conv && currentUser && conv.group && conv.id !== "campus-broadcast") {
      try {
        await apiRequest(`/api/conversations/${encodeURIComponent(conv.id)}/members/${encodeURIComponent(currentUser.id)}`, {
          method: "DELETE",
        });
        activePerson = null;
        await refreshFromServer(true);
        showToast(`Left "${conv.name}"`);
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "delete-chat" && activePerson) {
    const conv = people.find((item) => item.id === activePerson);
    const label = conv?.id === "campus-broadcast" ? `Clear all messages in "${conv.name}"?` : `Delete chat "${conv?.name || "this conversation"}"?`;
    if (confirm(label)) {
      try {
        await apiRequest(`/api/conversations/${encodeURIComponent(activePerson)}`, { method: "DELETE" });
        if (conv?.id !== "campus-broadcast") activePerson = null;
        await refreshFromServer(true);
        showToast(conv?.id === "campus-broadcast" ? "Chat cleared" : "Chat deleted");
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "delete-message") {
    const msgId = event.target.closest("[data-action]").dataset.messageId;
    if (msgId && confirm("Delete this message?")) {
      try {
        await apiRequest(`/api/messages/${encodeURIComponent(msgId)}`, { method: "DELETE" });
        await refreshFromServer(true);
        showToast("Message deleted");
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "delete-announcement") {
    const annId = event.target.closest("[data-action]").dataset.announcementId;
    if (annId && confirm("Delete this announcement?")) {
      try {
        await apiRequest(`/api/announcements/${encodeURIComponent(annId)}`, { method: "DELETE" });
        await refreshFromServer(true);
        showToast("Announcement deleted");
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "delete-note") {
    const noteId = event.target.closest("[data-action]").dataset.noteId;
    if (noteId && confirm("Delete this study note?")) {
      try {
        await apiRequest(`/api/notes/${encodeURIComponent(noteId)}`, { method: "DELETE" });
        await refreshFromServer(true);
        showToast("Study note deleted");
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "delete-transfer") {
    const transferId = event.target.closest("[data-action]").dataset.transferId;
    if (transferId && confirm("Delete this shared file record?")) {
      try {
        await apiRequest(`/api/transfers/${encodeURIComponent(transferId)}`, { method: "DELETE" });
        await refreshFromServer(true);
        showToast("Shared file entry deleted");
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "new-announcement") openAnnouncementModal();
  else if (action === "upload-note") openNotesModal();
  else if (action === "pick-files") document.querySelector("#share-file-input")?.click();
  else if (action === "send-files") startRealFileTransfer();
  else if (action === "clear-files") { clearSelectedFiles(); render(); }
  else if (action === "remove-file") {
    const idx = Number(event.target.closest("[data-action]").dataset.fileIndex);
    const [removed] = selectedFiles.splice(idx, 1);
    if (removed?.previewUrl) URL.revokeObjectURL(removed.previewUrl);
    render();
  }
  else if (action === "clear-history") {
    await apiRequest("/api/transfers/history", { method: "DELETE" }).catch(() => {});
    await refreshFromServer(true);
    showToast("Completed transfer history cleared");
  }
  else if (action === "attach") document.querySelector("#chat-attach-input")?.click();
  else if (action === "emoji") {
    const input = document.querySelector("#message-input");
    if (input) { input.value += "😊"; input.focus(); }
  }
  else if (action === "search-chat" && activePerson) {
    const term = prompt("Search this conversation:");
    if (term) {
      try {
        const { messages } = await apiRequest(`/api/conversations/${encodeURIComponent(activePerson)}/messages?q=${encodeURIComponent(term)}`);
        showToast(`Found ${messages.length} matching message${messages.length === 1 ? "" : "s"}`);
      } catch (err) {
        showToast(err.message);
      }
    }
  }
  else if (action === "announcement-share") {
    const headline = event.target.closest(".announcement-card")?.querySelector("h2")?.textContent || "";
    if (navigator.clipboard?.writeText && headline) navigator.clipboard.writeText(headline).catch(() => {});
    showToast("Announcement copied");
  }
  else if (action === "mesh-details") {
    const names = (meshState.peers || []).map((p) => `<li>${escapeHtml(p.name)} — ${escapeHtml(p.status)}</li>`).join("");
    showModal(
      "Active campus peers",
      `<p style="color:#9aa79e;font-size:12px">Active users & synced Android BLE peers:</p><ul style="color:#e4ebe5;font-size:12px;padding-left:18px">${names || "<li>No other peers active yet.</li>"}</ul>`,
      "Done",
      () => true
    );
  }
});

document.addEventListener("submit", async (event) => {
  if (event.target.id !== "message-form") return;
  event.preventDefault();
  if (!currentUser) return openProfileModal(true);
  if (!activePerson) return;
  const input = document.querySelector("#message-input");
  const text = input.value.trim();
  if (!text) return;

  try {
    await apiRequest(`/api/conversations/${encodeURIComponent(activePerson)}/messages`, {
      method: "POST",
      body: JSON.stringify({ text }),
    });
    input.value = "";
    await refreshFromServer(true);
  } catch (err) {
    showToast(err.message);
  }
});

document.addEventListener("input", (event) => {
  if (event.target.id !== "contact-search") return;
  const value = event.target.value.toLowerCase();
  document.querySelectorAll(".contact-row").forEach((row) => {
    row.style.display = row.querySelector(".contact-title strong").textContent.toLowerCase().includes(value) ? "" : "none";
  });
});

document.addEventListener("change", async (event) => {
  if (event.target.id === "share-file-input") {
    addSharedFiles(event.target.files);
    event.target.value = "";
    return;
  }
  if (event.target.id === "chat-attach-input") {
    if (!currentUser) return openProfileModal(true);
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file || !activePerson) return;
    try {
      showToast(`Uploading ${file.name}…`);
      const uploaded = await uploadRealFile(file);
      const badge = file.name.split(".").pop().toUpperCase().slice(0, 4) || "FILE";
      await apiRequest(`/api/conversations/${encodeURIComponent(activePerson)}/messages`, {
        method: "POST",
        body: JSON.stringify({
          attachment: {
            fileId: uploaded.id,
            fileName: uploaded.fileName,
            badge,
            mimeType: uploaded.mimeType,
            sizeBytes: uploaded.sizeBytes,
            sizeLabel: uploaded.sizeLabel,
          },
        }),
      });
      await refreshFromServer(true);
      showToast(`Sent ${file.name}`);
    } catch (err) {
      showToast(err.message);
    }
  }
});

document.addEventListener("dragover", (event) => {
  if (!event.target.closest("#file-drop-zone")) return;
  event.preventDefault();
  document.querySelector("#file-drop-zone")?.classList.add("drag-over");
});

document.addEventListener("dragleave", (event) => {
  const zone = event.target.closest("#file-drop-zone");
  if (zone && !zone.contains(event.relatedTarget)) zone.classList.remove("drag-over");
});

document.addEventListener("drop", (event) => {
  const zone = event.target.closest("#file-drop-zone");
  if (!zone) return;
  event.preventDefault();
  zone.classList.remove("drag-over");
  if (event.dataTransfer?.files.length) addSharedFiles(event.dataTransfer.files);
});

render();
refreshFromServer();
connectLiveEvents();
