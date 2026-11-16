const people = [
  { id: "maya", name: "Maya Iyer", initials: "MI", color: "avatar-maya", role: "Computer Science · Year 2", status: "Active now", time: "2m", preview: "I found a shortcut through the library!", unread: true },
  { id: "rohan", name: "Rohan Das", initials: "RD", color: "avatar-rohan", role: "Computer Science · Year 2", status: "Active now", time: "18m", preview: "Sending you the lecture notes in a sec", unread: true },
  { id: "prof", name: "Prof. Sen", initials: "PS", color: "avatar-prof", role: "Faculty · Computer Science", status: "Last seen 1h ago", time: "1h", preview: "Don't forget, lab starts at 2 pm", unread: false },
  { id: "anika", name: "Anika Roy", initials: "AR", color: "avatar-anika", role: "Biology · Year 3", status: "Active now", time: "3h", preview: "That would be super helpful, thanks!", unread: false },
  { id: "study", name: "CS Study Group", initials: "CS", color: "avatar-study", role: "Group · 8 members", status: "8 members", time: "Yesterday", preview: "Rohan: shared the revision sheet", unread: false, group: true },
];

let activePerson = "maya";
let activeView = "messages";
let toastTimer;
let shareMode = "send";
let selectedPeer = "maya";
let selectedFiles = [];
let transferId = 0;
const transferTimers = new Map();
const fileTransfers = [
  { id: "incoming-maya", direction: "incoming", name: "Maya Iyer", initials: "MI", color: "avatar-maya", files: [{ name: "Campus_photos.zip", size: 12.8 * 1024 * 1024, type: "application/zip" }], status: "waiting", time: "Just now" },
  { id: "received-rohan", direction: "incoming", name: "Rohan Das", initials: "RD", color: "avatar-rohan", files: [{ name: "Networks_Unit_4.pdf", size: 2.4 * 1024 * 1024, type: "application/pdf" }], status: "received", time: "Yesterday" },
  { id: "sent-maya", direction: "outgoing", name: "Maya Iyer", initials: "MI", color: "avatar-maya", files: [{ name: "Lab_diagram.png", size: 1.6 * 1024 * 1024, type: "image/png" }], status: "sent", time: "Yesterday" },
];
const messagesByPerson = {
  maya: [
    { day: "TODAY, 10:14 AM" },
    { from: "maya", text: "Hey! Are you heading to the library after class?", time: "10:14 AM" },
    { from: "me", text: "Yeah, probably around 12. Want me to save you a spot?", time: "10:16 AM" },
    { from: "maya", text: "That'd be amazing! The Wi-Fi's been down again on the second floor 😅", time: "10:17 AM" },
    { relay: true },
    { from: "maya", text: "I found a shortcut through the library! Come in from the east entrance, it's much quieter.", time: "10:19 AM" },
    { from: "me", attachment: true, time: "10:21 AM" },
  ],
  rohan: [
    { day: "TODAY, 9:42 AM" },
    { from: "rohan", text: "Hey Arjun, did you get the notes from yesterday's lecture?", time: "9:42 AM" },
    { from: "me", text: "Not yet, the network's been patchy in my block.", time: "9:45 AM" },
    { relay: true },
    { from: "rohan", text: "Sending you the lecture notes in a sec. They'll hop over via Maya.", time: "9:47 AM" },
  ],
  prof: [
    { day: "TODAY, 8:32 AM" },
    { from: "prof", text: "Good morning, everyone. Don't forget, lab starts at 2 pm in the computer lab.", time: "8:32 AM" },
    { from: "me", text: "Thanks, Professor. See you there!", time: "8:36 AM" },
  ],
  anika: [
    { day: "YESTERDAY, 3:10 PM" },
    { from: "me", text: "I can share my notes from the biology seminar if you need them.", time: "3:10 PM" },
    { from: "anika", text: "That would be super helpful, thanks!", time: "3:14 PM" },
  ],
  study: [
    { day: "YESTERDAY, 4:18 PM" },
    { from: "rohan", text: "Just shared the revision sheet in notes. Let me know if you can open it.", time: "4:18 PM" },
    { from: "maya", text: "Got it! Downloaded for offline.", time: "4:22 PM" },
  ],
};

function avatar(person, extra = "") {
  const found = typeof person === "string" ? people.find((item) => item.id === person) : person;
  if (!found) return `<span class="avatar avatar-me ${extra}">A</span>`;
  return `<span class="avatar ${found.color} ${extra}">${found.initials}</span>`;
}
function showToast(message) {
  const toast = document.querySelector("#toast");
  toast.textContent = message;
  toast.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.remove("show"), 2600);
}
function headerName(view) {
  const labels = { messages: "Messages", announcements: "Announcements", notes: "Shared notes", files: "File sharing" };
  document.querySelector("#page-label").textContent = labels[view];
}
function renderMessages() {
  const person = people.find((item) => item.id === activePerson);
  return `<div class="messages-layout">
    <section class="conversation-list" aria-label="Conversations">
      <div class="list-heading"><h1>Messages</h1><button class="new-message" aria-label="New message" data-action="new-message">+</button></div>
      <label class="list-search"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="10.8" cy="10.8" r="6.8"/><path d="m16 16 4 4"/></svg><input id="contact-search" placeholder="Search conversations..." aria-label="Search conversations" /></label>
      <div class="list-filter"><button class="filter-tab active" data-filter="all">All</button><button class="filter-tab" data-filter="unread">Unread</button></div>
      <div id="contacts">${people.map((p) => `<div class="contact-row ${p.id === activePerson ? "selected" : ""}" data-person="${p.id}" tabindex="0" role="button" aria-label="Open conversation with ${p.name}">${avatar(p)}<div class="contact-copy"><div class="contact-title"><strong>${p.name}</strong><time>${p.time}</time></div><span class="contact-preview">${p.preview}</span></div>${p.unread ? '<span class="unread-dot"></span>' : ""}</div>`).join("")}</div>
    </section>
    <section class="chat-panel" aria-label="Chat with ${person.name}">
      <div class="chat-heading">${avatar(person)}<div class="chat-person"><strong>${person.name}</strong><small><span class="online-dot"></span>${person.status}</small></div>
        <div class="chat-actions"><button class="icon-button" aria-label="Voice call" data-action="call"><svg viewBox="0 0 24 24"><path d="M5 4h4l2 5-2.5 1.5a14 14 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2Z"/></svg></button><button class="icon-button" aria-label="Search conversation" data-action="search-chat"><svg viewBox="0 0 24 24"><circle cx="10.8" cy="10.8" r="6.8"/><path d="m16 16 4 4"/></svg></button><button class="icon-button" aria-label="More options" data-action="more">···</button></div>
      </div>
      <div class="relay-banner"><svg viewBox="0 0 24 24"><circle cx="6" cy="12" r="2"/><circle cx="18" cy="6" r="2"/><circle cx="18" cy="18" r="2"/><path d="m8 11 8-4M8 13l8 4"/></svg><span>Messages travel via <strong>Maya Iyer</strong> · 1 relay hop</span></div>
      <div class="message-stream" id="message-stream">${(messagesByPerson[activePerson] || []).map((message) => renderMessage(message)).join("")}</div>
      <div class="composer-wrap"><form class="composer" id="message-form"><textarea id="message-input" rows="1" placeholder="Write a message..." aria-label="Write a message"></textarea><div class="composer-bottom"><div class="composer-tools"><button type="button" class="tool-button" aria-label="Attach a file" data-action="attach">＋</button><button type="button" class="tool-button" aria-label="Add emoji" data-action="emoji">☺</button></div><button type="submit" class="send-button">Send <svg viewBox="0 0 24 24"><path d="m22 2-7 20-4-9-9-4Z"/><path d="M22 2 11 13"/></svg></button></div></form><div class="composer-hint">Messages sync directly with nearby devices · No internet needed</div></div>
    </section>
    <aside class="info-panel"><div class="info-title">Conversation details <button data-action="close-details">×</button></div><div class="info-person">${avatar(person)}<strong>${person.name}</strong><small>${person.role}</small></div><div class="info-section"><h3>Relay path</h3><div class="route-line"><span class="tiny-avatar a-green">A</span><span>You</span></div><div class="route-connector"></div><div class="route-line"><span class="tiny-avatar a-peach">M</span><span>Maya Iyer <span style="color:#9aa39d">(relay)</span></span></div><div class="route-connector"></div><div class="route-line">${avatar(person, "tiny-avatar")}<span>${person.name}</span></div><div class="route-note">Your message finds its way across campus, device by device.</div></div><div class="info-section"><h3>Shared files</h3><div class="shared-file"><span class="file-icon">PDF</span><span><strong>Lecture 04 — Networks</strong><small>2.4 MB · Today</small></span></div><div class="shared-file"><span class="file-icon" style="color:#769a73">DOC</span><span><strong>Study group notes</strong><small>860 KB · Yesterday</small></span></div></div></aside>
  </div>`;
}
function renderMessage(message) {
  if (message.day) return `<div class="day-divider">${message.day}</div>`;
  if (message.relay) return `<div class="relay-banner"><svg viewBox="0 0 24 24"><circle cx="6" cy="12" r="2"/><circle cx="18" cy="6" r="2"/><circle cx="18" cy="18" r="2"/><path d="m8 11 8-4M8 13l8 4"/></svg><span>Message relayed via <strong>Maya Iyer</strong></span></div>`;
  const isMine = message.from === "me";
  if (message.attachment) return `<div class="message-row mine">${avatar({ initials: "A", color: "avatar-me" })}<div class="message-content"><div class="message-bubble attachment-bubble"><span class="file-icon">PDF</span><span class="file-copy"><strong>Lecture 04 — Networks</strong><small>2.4 MB · Tap to download</small></span></div><div class="message-meta">${message.time} <span class="read-mark">✓✓</span></div></div></div>`;
  return `<div class="message-row ${isMine ? "mine" : ""}">${avatar(message.from)}<div class="message-content">${isMine ? "" : `<span class="message-sender">${people.find((p) => p.id === message.from)?.name || "Campus friend"}</span>`}<div class="message-bubble">${escapeHtml(message.text)}</div><div class="message-meta">${message.time}${isMine ? ' <span class="read-mark">✓✓</span>' : ""}</div></div></div>`;
}
function escapeHtml(text) {
  return text.replace(/[&<>"']/g, (char) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);
}
const announcements = [
  { tag: "Campus update", title: "Power restoration in the north block", text: "The electricity board has confirmed that power will be restored by 3:30 pm today. The library and student centre are open as usual. Please charge your devices at the student centre if needed.", author: "Student Affairs", initials: "SA", color: "avatar-prof", date: "Today · 9:20 am", featured: true },
  { tag: "Academic", title: "CS lab moved to Room 204", text: "Today's networks lab will meet in the second-floor lab instead. Same time, 2 pm.", author: "Prof. Sen", initials: "PS", color: "avatar-prof", date: "Today · 8:32 am" },
  { tag: "Community", title: "Book exchange this Friday", text: "Bring books you no longer need to the courtyard between 12 and 2. Everyone welcome!", author: "Maya Iyer", initials: "MI", color: "avatar-maya", date: "Yesterday · 4:15 pm" },
];
function renderAnnouncements() {
  return `<div class="page-content"><div class="page-heading"><div><div class="eyebrow">Campus bulletin</div><h1>Announcements</h1><p>Important updates, shared across campus — even offline.</p></div><button class="primary-button" data-action="new-announcement"><span>＋</span> Post an update</button></div><div class="announcement-grid">${announcements.map((item) => `<article class="announcement-card ${item.featured ? "featured" : ""}"><div class="card-topline"><span class="tag ${item.tag === "Academic" ? "orange" : ""}">${item.tag}</span><time class="card-date">${item.date}</time></div><h2>${item.title}</h2><p>${item.text}</p><div class="announcement-footer"><span class="avatar ${item.color}">${item.initials}</span><span>Posted by <strong>${item.author}</strong></span><button class="card-action" data-action="announcement-share">Share ↗</button></div></article>`).join("")}</div></div>`;
}
const notes = [
  { category: "Computer Science", title: "Computer Networks — Unit 4", text: "Routing algorithms, distance vector and link state protocols, subnetting examples, and key exam questions.", author: "Rohan Das", initials: "RD", color: "avatar-rohan", date: "Today", type: "Lecture notes", size: "2.4 MB" },
  { category: "Computer Science", title: "Data Structures — Quick revision", text: "A concise guide to trees, graph traversal, sorting complexity, and common interview problems.", author: "Maya Iyer", initials: "MI", color: "avatar-maya", date: "Yesterday", type: "Study guide", size: "1.1 MB" },
  { category: "Biology", title: "Cell Biology — Lecture 08", text: "Annotated diagrams and lecture summary covering membrane transport and cell signalling.", author: "Anika Roy", initials: "AR", color: "avatar-anika", date: "Yesterday", type: "Lecture notes", size: "3.8 MB" },
  { category: "Computer Science", title: "Networks Lab — Practice sheet", text: "Practice exercises for configuring a local network, IP addressing, and packet analysis.", author: "Prof. Sen", initials: "PS", color: "avatar-prof", date: "Mon", type: "Practice sheet", size: "780 KB" },
  { category: "Mathematics", title: "Linear Algebra — Formula sheet", text: "Eigenvalues, matrix decompositions, and the most-used formulas from this semester.", author: "Rohan Das", initials: "RD", color: "avatar-rohan", date: "Mon", type: "Reference", size: "920 KB" },
  { category: "Biology", title: "Seminar — Field research notes", text: "Shared observations, references, and a summary from last week's campus field study.", author: "Anika Roy", initials: "AR", color: "avatar-anika", date: "Fri", type: "Study guide", size: "1.6 MB" },
];
function renderNotes(category = "All notes") {
  const visible = category === "All notes" ? notes : notes.filter((note) => note.category === category);
  return `<div class="page-content"><div class="page-heading"><div><div class="eyebrow">Knowledge, passed along</div><h1>Shared notes</h1><p>Save notes on your device and read them wherever you are.</p></div><button class="primary-button" data-action="upload-note"><span>＋</span> Share notes</button></div><div class="note-toolbar"><div class="note-categories">${["All notes", "Computer Science", "Biology", "Mathematics"].map((item) => `<button class="category-chip ${category === item ? "active" : ""}" data-category="${item}">${item}</button>`).join("")}</div><button class="secondary-button" data-action="download-all">↓ &nbsp;Available offline</button></div><div class="notes-grid">${visible.map((note) => `<article class="note-card" data-note="${note.title}" tabindex="0"><span class="note-type">${note.type} · ${note.category}</span><h2>${note.title}</h2><p>${note.text}</p><div class="note-meta"><span class="avatar ${note.color}">${note.initials}</span><strong>${note.author}</strong><span>${note.date} · ${note.size}</span></div></article>`).join("") || '<div class="empty-state">No notes in this subject yet.</div>'}</div></div>`;
}
function formatFileSize(bytes) {
  if (!bytes) return "0 B";
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}
function fileKind(file) {
  const type = file.type || "";
  const extension = file.name.split(".").pop().toLowerCase();
  if (type.startsWith("image/") || ["jpg", "jpeg", "png", "gif", "webp", "heic"].includes(extension)) return "photo";
  if (type.startsWith("video/") || ["mp4", "mov", "webm", "mkv", "avi"].includes(extension)) return "video";
  return "document";
}
function fileBadge(file) {
  const kind = fileKind(file);
  return `<span class="transfer-file-icon ${kind}">${kind === "photo" ? "IMG" : kind === "video" ? "VID" : escapeHtml(file.name.split(".").pop().toUpperCase().slice(0, 4))}</span>`;
}
function transferFileMarkup(file) {
  return `<div class="transfer-file">${fileBadge(file)}<span class="transfer-file-copy"><strong title="${escapeHtml(file.name)}">${escapeHtml(file.name)}</strong><small>${formatFileSize(file.size)}</small></span></div>`;
}
function renderTransferCard(transfer) {
  const totalSize = transfer.files.reduce((sum, file) => sum + file.size, 0);
  const isWaiting = transfer.status === "waiting";
  const isSending = transfer.status === "sending";
  const statusLabel = { waiting: "Wants to send you files", sending: `Sending · ${transfer.progress || 0}%`, sent: "Sent", received: "Received", declined: "Declined" }[transfer.status];
  return `<article class="transfer-card ${isWaiting ? "incoming-request" : ""}">
    <div class="transfer-card-head"><span class="transfer-peer">${avatar({ initials: transfer.initials, color: transfer.color })}<span><strong>${escapeHtml(transfer.name)}</strong><small>${statusLabel} · ${transfer.time}</small></span></span><span class="transfer-state ${transfer.status}">${transfer.status === "waiting" ? "INCOMING" : transfer.status.toUpperCase()}</span></div>
    <div class="transfer-files">${transfer.files.map(transferFileMarkup).join("")}</div>
    <div class="transfer-card-foot"><span>${transfer.files.length} file${transfer.files.length === 1 ? "" : "s"} · ${formatFileSize(totalSize)}</span>
    ${isWaiting ? `<span class="transfer-actions"><button class="secondary-button" data-transfer-action="decline" data-transfer-id="${transfer.id}">Decline</button><button class="primary-button" data-transfer-action="accept" data-transfer-id="${transfer.id}">Accept files</button></span>` : isSending ? `<div class="transfer-progress"><span style="width:${transfer.progress || 0}%"></span></div>` : `<span class="transfer-finished">${transfer.status === "declined" ? "Not accepted" : "✓ Done"}</span>`}</div>
  </article>`;
}
function renderFileSharing() {
  const peers = people.filter((person) => person.id !== "study");
  const waiting = fileTransfers.filter((transfer) => transfer.direction === "incoming" && transfer.status === "waiting");
  const completed = fileTransfers.filter((transfer) => transfer.status !== "waiting");
  const fileTypes = ["photo", "video", "document"];
  const counts = Object.fromEntries(fileTypes.map((type) => [type, selectedFiles.filter((entry) => fileKind(entry.file) === type).length]));
  return `<div class="page-content share-page">
    <div class="page-heading"><div><div class="eyebrow">Nearby, no internet needed</div><h1>Share files</h1><p>Send photos, videos, and documents directly to people on your campus mesh.</p></div><span class="share-peer-status"><span class="live-dot"></span> 4 devices nearby</span></div>
    <div class="share-mode-tabs" role="tablist" aria-label="File sharing mode"><button class="share-mode ${shareMode === "send" ? "active" : ""}" data-share-mode="send" role="tab" aria-selected="${shareMode === "send"}"><span class="mode-icon">↑</span><span><strong>Send files</strong><small>Share with a nearby device</small></span></button><button class="share-mode ${shareMode === "receive" ? "active" : ""}" data-share-mode="receive" role="tab" aria-selected="${shareMode === "receive"}"><span class="mode-icon">↓</span><span><strong>Receive files</strong><small>Review incoming transfers</small></span>${waiting.length ? `<span class="incoming-count">${waiting.length}</span>` : ""}</button></div>
    ${shareMode === "send" ? `<div class="share-content">
      <section class="share-main-column">
        <div class="section-heading"><span><strong>Choose files to send</strong><small>Select multiple files at once</small></span><span class="file-type-legend"><span>▧ Photos</span><span>▷ Videos</span><span>▤ Documents</span></span></div>
        <div class="drop-zone" id="file-drop-zone"><input id="share-file-input" type="file" accept="image/*,video/*,.pdf,.doc,.docx,.ppt,.pptx,.xls,.xlsx,.txt,.zip" multiple hidden /><span class="drop-icon">↑</span><strong>Drop files here to share</strong><small>Photos, videos, PDFs, and documents</small><button class="secondary-button" type="button" data-action="pick-files">Browse files</button></div>
        ${selectedFiles.length ? `<div class="selected-files"><div class="selected-files-heading"><strong>Selected files <span>${selectedFiles.length}</span></strong><button class="text-button" data-action="clear-files">Remove all</button></div>${selectedFiles.map((entry, index) => `<div class="selected-file-row">${entry.previewUrl ? `<img class="selected-file-thumb" src="${entry.previewUrl}" alt="" />` : fileBadge(entry.file)}<span class="transfer-file-copy"><strong title="${escapeHtml(entry.file.name)}">${escapeHtml(entry.file.name)}</strong><small>${fileKind(entry.file)} · ${formatFileSize(entry.file.size)}</small></span><button class="remove-file" aria-label="Remove ${escapeHtml(entry.file.name)}" data-action="remove-file" data-file-index="${index}">×</button></div>`).join("")}</div>` : ""}
        <div class="share-file-counts">${fileTypes.map((type) => `<span>${counts[type]} ${type}${counts[type] === 1 ? "" : "s"}</span>`).join("")}</div>
      </section>
      <aside class="send-sidebar"><div class="section-heading"><span><strong>Send to</strong><small>Choose a nearby person</small></span></div><div class="peer-list">${peers.map((peer) => `<button class="peer-option ${selectedPeer === peer.id ? "selected" : ""}" data-peer-select="${peer.id}">${avatar(peer)}<span><strong>${peer.name}</strong><small><span class="online-dot"></span>${peer.status === "Active now" ? "Nearby · Ready" : "Nearby"}</small></span><span class="peer-check">${selectedPeer === peer.id ? "✓" : ""}</span></button>`).join("")}</div><div class="send-summary"><span>Selected</span><strong>${selectedFiles.length} file${selectedFiles.length === 1 ? "" : "s"}</strong><small>${formatFileSize(selectedFiles.reduce((sum, entry) => sum + entry.file.size, 0))} total</small></div><button class="primary-button send-files-button" data-action="send-files" ${selectedFiles.length ? "" : "disabled"}>Send ${selectedFiles.length ? `${selectedFiles.length} file${selectedFiles.length === 1 ? "" : "s"}` : "files"} <span>→</span></button><div class="private-note">🔒 &nbsp;Only the selected person can receive these files.</div></aside>
    </div>` : `<div class="receive-content">${waiting.length ? `<div class="section-heading"><span><strong>Incoming requests</strong><small>Accept only files you trust</small></span></div><div class="transfer-list">${waiting.map(renderTransferCard).join("")}</div>` : `<div class="receive-empty"><span class="receive-empty-icon">↓</span><strong>Ready to receive</strong><p>Keep this screen open. Incoming file requests from nearby classmates will appear here.</p><span class="receive-scanning"><span class="live-dot"></span> Looking for nearby transfers</span></div>`}<div class="section-heading history-heading"><span><strong>Recent transfers</strong><small>Your sent and received files</small></span><button class="text-button" data-action="clear-history">Clear history</button></div><div class="transfer-list">${completed.length ? completed.map(renderTransferCard).join("") : '<div class="empty-state">No completed transfers yet.</div>'}</div></div>`}
    <p class="share-disclaimer">File transfer is shown as a frontend demo. Bluetooth / mesh delivery will connect here when the transport layer is added.</p>
  </div>`;
}
function render() {
  const root = document.querySelector("#view-root");
  root.innerHTML = activeView === "messages" ? renderMessages() : activeView === "announcements" ? renderAnnouncements() : activeView === "notes" ? renderNotes() : renderFileSharing();
  headerName(activeView);
  document.querySelectorAll(".nav-link").forEach((link) => link.classList.toggle("active", link.dataset.view === activeView));
  if (activeView === "messages") {
    const stream = document.querySelector("#message-stream");
    stream.scrollTop = stream.scrollHeight;
  }
}
function showModal(title, body, submitLabel, onSubmit) {
  const backdrop = document.createElement("div");
  backdrop.className = "modal-backdrop";
  backdrop.innerHTML = `<form class="modal"><div class="modal-head"><h2>${title}</h2><button class="modal-close" type="button" aria-label="Close">×</button></div>${body}<div class="modal-actions"><button type="button" class="secondary-button modal-cancel">Cancel</button><button type="submit" class="primary-button">${submitLabel}</button></div></form>`;
  document.body.append(backdrop);
  const close = () => backdrop.remove();
  backdrop.querySelector(".modal-close").addEventListener("click", close);
  backdrop.querySelector(".modal-cancel").addEventListener("click", close);
  backdrop.addEventListener("click", (event) => { if (event.target === backdrop) close(); });
  backdrop.querySelector("form").addEventListener("submit", (event) => {
    event.preventDefault();
    const result = onSubmit(backdrop);
    if (result !== false) close();
  });
  backdrop.querySelector("input,textarea,select")?.focus();
}
function openAnnouncementModal() {
  showModal("Post an announcement", '<label for="announcement-title">Headline</label><input id="announcement-title" required maxlength="90" placeholder="What should everyone know?" /><label for="announcement-body">Details</label><textarea id="announcement-body" required maxlength="500" placeholder="Add the important details..."></textarea><label for="announcement-type">Category</label><select id="announcement-type"><option>Campus update</option><option>Academic</option><option>Community</option></select>', "Post update", (modal) => {
    const title = modal.querySelector("#announcement-title").value.trim();
    const text = modal.querySelector("#announcement-body").value.trim();
    if (!title || !text) return false;
    announcements.unshift({ tag: modal.querySelector("#announcement-type").value, title, text, author: "Arjun Mehta", initials: "A", color: "avatar-me", date: "Just now" });
    render();
    showToast("Announcement shared with your campus mesh");
  });
}
function openNotesModal() {
  showModal("Share your notes", '<label for="note-title">Note title</label><input id="note-title" required maxlength="80" placeholder="e.g. Lecture 06 — Operating Systems" /><label for="note-category">Subject</label><select id="note-category"><option>Computer Science</option><option>Biology</option><option>Mathematics</option></select><label for="note-description">Short description</label><textarea id="note-description" required maxlength="240" placeholder="What will classmates find inside?"></textarea><label for="note-file">Attach a file</label><input id="note-file" type="file" accept=".pdf,.doc,.docx,.ppt,.pptx,.txt" required />', "Share note", (modal) => {
    const title = modal.querySelector("#note-title").value.trim();
    const description = modal.querySelector("#note-description").value.trim();
    const file = modal.querySelector("#note-file").files[0];
    if (!title || !description || !file) return false;
    notes.unshift({ category: modal.querySelector("#note-category").value, title, text: description, author: "Arjun Mehta", initials: "A", color: "avatar-me", date: "Just now", type: "Shared note", size: file.size < 1024 * 1024 ? `${Math.max(1, Math.round(file.size / 1024))} KB` : `${(file.size / (1024 * 1024)).toFixed(1)} MB` });
    render();
    showToast("Note added to the shared library");
  });
}
function selectPerson(id) {
  activePerson = id;
  const p = people.find((item) => item.id === id);
  if (p) p.unread = false;
  render();
}
function addSharedFiles(files) {
  const allowedExtensions = ["pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "txt", "zip"];
  const accepted = [];
  Array.from(files).forEach((file) => {
    const extension = file.name.split(".").pop().toLowerCase();
    if (file.type.startsWith("image/") || file.type.startsWith("video/") || allowedExtensions.includes(extension)) accepted.push(file);
    else showToast(`${file.name} is not a supported file type`);
  });
  accepted.forEach((file) => selectedFiles.push({
    file,
    previewUrl: file.type.startsWith("image/") ? URL.createObjectURL(file) : "",
  }));
  if (accepted.length) render();
}
function clearSelectedFiles() {
  selectedFiles.forEach((entry) => {
    if (entry.previewUrl) URL.revokeObjectURL(entry.previewUrl);
  });
  selectedFiles = [];
}
function startFileTransfer() {
  if (!selectedFiles.length) {
    showToast("Choose at least one file to send");
    return;
  }
  const peer = people.find((person) => person.id === selectedPeer);
  if (!peer) {
    showToast("Choose a nearby person first");
    return;
  }
  const transfer = {
    id: `outgoing-${++transferId}`,
    direction: "outgoing",
    name: peer.name,
    initials: peer.initials,
    color: peer.color,
    files: selectedFiles.map((entry) => ({ name: entry.file.name, size: entry.file.size, type: entry.file.type })),
    status: "sending",
    progress: 10,
    time: "Just now",
  };
  fileTransfers.unshift(transfer);
  clearSelectedFiles();
  render();
  showToast(`Preparing files for ${peer.name} · demo transfer`);
  const timer = setInterval(() => {
    transfer.progress = Math.min(100, transfer.progress + 15);
    if (transfer.progress >= 100) {
      transfer.status = "sent";
      clearInterval(timer);
      transferTimers.delete(transfer.id);
      showToast(`Demo transfer complete for ${peer.name}`);
    }
    if (activeView === "files") render();
  }, 240);
  transferTimers.set(transfer.id, timer);
}
document.addEventListener("click", (event) => {
  const nav = event.target.closest("[data-view]");
  if (nav) { activeView = nav.dataset.view; render(); return; }
  const shareModeButton = event.target.closest("[data-share-mode]");
  if (shareModeButton) { shareMode = shareModeButton.dataset.shareMode; render(); return; }
  const peerButton = event.target.closest("[data-peer-select]");
  if (peerButton) { selectedPeer = peerButton.dataset.peerSelect; render(); return; }
  const transferButton = event.target.closest("[data-transfer-action]");
  if (transferButton) {
    const transfer = fileTransfers.find((item) => item.id === transferButton.dataset.transferId);
    if (transfer && transfer.status === "waiting") {
      transfer.status = transferButton.dataset.transferAction === "accept" ? "received" : "declined";
      transfer.time = "Just now";
      render();
      showToast(transfer.status === "received" ? `Files received from ${transfer.name} · demo` : `Transfer declined`);
    }
    return;
  }
  const personRow = event.target.closest("[data-person]");
  if (personRow) { selectPerson(personRow.dataset.person); return; }
  const category = event.target.closest("[data-category]");
  if (category) { document.querySelector("#view-root").innerHTML = renderNotes(category.dataset.category); return; }
  const filter = event.target.closest("[data-filter]");
  if (filter) {
    document.querySelectorAll(".filter-tab").forEach((tab) => tab.classList.toggle("active", tab === filter));
    const contacts = filter.dataset.filter === "unread" ? people.filter((p) => p.unread) : people;
    const list = document.querySelector("#contacts");
    list.innerHTML = contacts.map((p) => `<div class="contact-row ${p.id === activePerson ? "selected" : ""}" data-person="${p.id}" tabindex="0" role="button">${avatar(p)}<div class="contact-copy"><div class="contact-title"><strong>${p.name}</strong><time>${p.time}</time></div><span class="contact-preview">${p.preview}</span></div>${p.unread ? '<span class="unread-dot"></span>' : ""}</div>`).join("") || '<div class="empty-state">You’re all caught up.</div>';
    return;
  }
  const action = event.target.closest("[data-action]")?.dataset.action;
  if (!action) {
    const note = event.target.closest("[data-note]");
    if (note) showToast(`“${note.dataset.note}” is ready to read offline`);
    return;
  }
  if (action === "new-announcement") openAnnouncementModal();
  else if (action === "upload-note") openNotesModal();
  else if (action === "pick-files") document.querySelector("#share-file-input")?.click();
  else if (action === "send-files") startFileTransfer();
  else if (action === "clear-files") { clearSelectedFiles(); render(); }
  else if (action === "remove-file") {
    const index = Number(event.target.closest("[data-action]").dataset.fileIndex);
    const [removed] = selectedFiles.splice(index, 1);
    if (removed?.previewUrl) URL.revokeObjectURL(removed.previewUrl);
    render();
  }
  else if (action === "clear-history") {
    for (let index = fileTransfers.length - 1; index >= 0; index -= 1) {
      if (fileTransfers[index].status !== "waiting" && fileTransfers[index].status !== "sending") fileTransfers.splice(index, 1);
    }
    render();
    showToast("Completed transfer history cleared");
  }
  else if (action === "attach") showToast("Choose a note or file to share");
  else if (action === "emoji") { const input = document.querySelector("#message-input"); input.value += "😊"; input.focus(); }
  else if (action === "call") showToast("Voice calls are coming soon");
  else if (action === "search-chat") { const term = prompt("Search this conversation:"); if (term) showToast(`Search ready for “${term}”`); }
  else if (action === "more" || action === "close-details") showToast("Conversation details are shown on the right");
  else if (action === "announcement-share") showToast("Announcement link copied");
  else if (action === "download-all") showToast("Your shared notes are available offline");
  else if (action === "new-message") showToast("Choose a classmate from the list to start a conversation");
});
document.addEventListener("submit", (event) => {
  if (event.target.id !== "message-form") return;
  event.preventDefault();
  const input = document.querySelector("#message-input");
  const text = input.value.trim();
  if (!text) return;
  messagesByPerson[activePerson].push({ from: "me", text, time: new Date().toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }) });
  people.find((p) => p.id === activePerson).preview = text;
  render();
  showToast("Message sent across your campus mesh");
});
document.addEventListener("input", (event) => {
  if (event.target.id !== "contact-search") return;
  const value = event.target.value.toLowerCase();
  document.querySelectorAll(".contact-row").forEach((row) => {
    row.style.display = row.querySelector(".contact-title strong").textContent.toLowerCase().includes(value) ? "" : "none";
  });
  });
  document.addEventListener("change", (event) => {
    if (event.target.id !== "share-file-input") return;
    addSharedFiles(event.target.files);
    event.target.value = "";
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
  document.addEventListener("keydown", (event) => {
  if ((event.key === "Enter" || event.key === " ") && event.target.matches(".contact-row")) {
    event.preventDefault();
    selectPerson(event.target.dataset.person);
  }
  if (event.key === "Escape") document.querySelector(".modal-backdrop")?.remove();
});
render();
