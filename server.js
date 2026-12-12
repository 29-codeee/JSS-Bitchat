import "dotenv/config";
import path from "node:path";
import { fileURLToPath } from "node:url";
import express from "express";
import { applySchemaAndSeed, createPgClient } from "./db/index.js";
import { createRepository } from "./db/repository.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));

const VALID_ANNOUNCEMENT_TAGS = new Set(["Campus update", "Academic", "Community"]);
const VALID_NOTE_CATEGORIES = new Set(["Computer Science", "Biology", "Mathematics"]);

function asyncHandler(fn) {
  return (req, res, next) => Promise.resolve(fn(req, res, next)).catch(next);
}

function resolveUserId(req) {
  const headerId = req.get("x-user-id");
  const queryId = typeof req.query.userId === "string" ? req.query.userId : "";
  const id = (headerId || queryId || "").trim();
  return id || null;
}

export function createApp(repo) {
  const app = express();
  app.use(express.json({ limit: "15mb" }));

  // Live SSE clients for real-time cross-device updates
  const sseClients = new Set();
  function broadcastEvent(type, detail = {}) {
    const payload = `event: ${type}\ndata: ${JSON.stringify({ type, ...detail, ts: Date.now() })}\n\n`;
    for (const res of sseClients) {
      try {
        res.write(payload);
      } catch {
        sseClients.delete(res);
      }
    }
  }

  // Serve only public web assets
  for (const [route, filename] of [
    ["/", "index.html"],
    ["/index.html", "index.html"],
    ["/app.js", "app.js"],
    ["/styles.css", "styles.css"],
  ]) {
    app.get(route, (_req, res) => {
      res.sendFile(path.join(__dirname, filename));
    });
  }

  app.get("/api/health", (_req, res) => {
    res.json({ ok: true, database: "postgresql" });
  });

  app.get("/api/events", (req, res) => {
    res.setHeader("Content-Type", "text/event-stream");
    res.setHeader("Cache-Control", "no-cache");
    res.setHeader("Connection", "keep-alive");
    res.flushHeaders?.();
    res.write(`event: connected\ndata: ${JSON.stringify({ ok: true })}\n\n`);
    sseClients.add(res);
    req.on("close", () => {
      sseClients.delete(res);
    });
  });

  app.get(
    "/api/bootstrap",
    asyncHandler(async (req, res) => {
      const payload = await repo.getBootstrap(resolveUserId(req));
      res.json(payload);
    })
  );

  app.get(
    "/api/users",
    asyncHandler(async (_req, res) => {
      const users = await repo.listUsers();
      res.json({ users });
    })
  );

  app.post(
    "/api/users/register",
    asyncHandler(async (req, res) => {
      const user = await repo.registerOrUpdateUser(req.body || {});
      broadcastEvent("user_updated", { userId: user.id });
      res.status(201).json({ user });
    })
  );

  app.get(
    "/api/peers",
    asyncHandler(async (req, res) => {
      const mesh = await repo.getMeshStatus(resolveUserId(req));
      res.json(mesh);
    })
  );

  app.post(
    "/api/peers/sync",
    asyncHandler(async (req, res) => {
      const peer = await repo.syncMeshPeer(req.body || {});
      broadcastEvent("peer_synced", { peerId: peer.id });
      res.status(201).json({ peer });
    })
  );

  // Real file upload & download backed by PostgreSQL
  app.post(
    "/api/files",
    asyncHandler(async (req, res) => {
      const uploaded = await repo.saveUploadedFile({
        ...(req.body || {}),
        uploadedBy: resolveUserId(req) || req.body?.uploadedBy || null,
      });
      res.status(201).json({ file: uploaded });
    })
  );

  app.get(
    "/api/files/:id",
    asyncHandler(async (req, res) => {
      const file = await repo.getUploadedFile(req.params.id);
      if (!file) return res.status(404).json({ error: "File not found" });
      const buffer = Buffer.from(file.data_base64, "base64");
      res.setHeader("Content-Type", file.mime_type || "application/octet-stream");
      res.setHeader("Content-Disposition", `attachment; filename="${file.file_name.replace(/"/g, "")}"`);
      res.send(buffer);
    })
  );

  app.get(
    "/api/conversations",
    asyncHandler(async (req, res) => {
      const conversations = await repo.listConversations(resolveUserId(req));
      res.json({ conversations });
    })
  );

  app.post(
    "/api/conversations",
    asyncHandler(async (req, res) => {
      const currentUserId = resolveUserId(req) || req.body?.currentUserId;
      const result = await repo.createConversation({
        ...(req.body || {}),
        currentUserId,
      });
      broadcastEvent("conversation_created", { conversationId: result.id });
      res.status(result.created ? 201 : 200).json(result);
    })
  );

  app.post(
    "/api/conversations/:id/members",
    asyncHandler(async (req, res) => {
      const actorUserId = resolveUserId(req) || req.body?.actorUserId || null;
      const result = await repo.addGroupMembers(req.params.id, {
        memberIds: req.body?.memberIds || [],
        actorUserId,
      });
      if (!result) return res.status(404).json({ error: "Group not found" });
      broadcastEvent("conversation_updated", { conversationId: req.params.id });
      res.status(200).json(result);
    })
  );

  app.delete(
    "/api/conversations/:id/members/:userId",
    asyncHandler(async (req, res) => {
      const actorUserId = resolveUserId(req) || null;
      const result = await repo.removeGroupMember(req.params.id, req.params.userId, { actorUserId });
      if (!result) return res.status(404).json({ error: "Group not found" });
      broadcastEvent("conversation_updated", { conversationId: req.params.id });
      res.status(200).json(result);
    })
  );

  app.delete(
    "/api/conversations/:id",
    asyncHandler(async (req, res) => {
      const result = await repo.deleteConversation(req.params.id);
      if (!result) return res.status(404).json({ error: "Conversation not found" });
      broadcastEvent("conversation_updated", { conversationId: req.params.id });
      res.json(result);
    })
  );

  app.delete(
    "/api/messages/:id",
    asyncHandler(async (req, res) => {
      const result = await repo.deleteMessage(req.params.id);
      if (!result) return res.status(404).json({ error: "Message not found" });
      broadcastEvent("message_created", { conversationId: result.conversationId });
      res.json(result);
    })
  );

  app.patch(
    "/api/conversations/:id/read",
    asyncHandler(async (req, res) => {
      const updated = await repo.markConversationRead(req.params.id);
      if (!updated) return res.status(404).json({ error: "Conversation not found" });
      res.json(updated);
    })
  );

  app.get(
    "/api/conversations/:id/messages",
    asyncHandler(async (req, res) => {
      const search = typeof req.query.q === "string" ? req.query.q : "";
      const messages = await repo.listMessages(req.params.id, search);
      if (messages === null) return res.status(404).json({ error: "Conversation not found" });
      res.json({ messages });
    })
  );

  app.post(
    "/api/conversations/:id/messages",
    asyncHandler(async (req, res) => {
      const senderId = resolveUserId(req) || req.body?.senderId || null;
      const message = await repo.createMessage(req.params.id, {
        ...(req.body || {}),
        senderId,
      });
      if (!message) return res.status(404).json({ error: "Conversation not found" });
      broadcastEvent("message_created", { conversationId: req.params.id });
      res.status(201).json({ message });
    })
  );

  app.get(
    "/api/announcements",
    asyncHandler(async (_req, res) => {
      const announcements = await repo.listAnnouncements();
      res.json({ announcements });
    })
  );

  app.post(
    "/api/announcements",
    asyncHandler(async (req, res) => {
      const { tag = "Campus update", title, text } = req.body || {};
      const authorId = resolveUserId(req) || req.body?.authorId;
      if (!VALID_ANNOUNCEMENT_TAGS.has(tag)) {
        return res.status(400).json({ error: "Invalid announcement tag" });
      }
      const announcement = await repo.createAnnouncement({ tag, title, text, authorId });
      broadcastEvent("announcement_created", { id: announcement.id });
      res.status(201).json({ announcement });
    })
  );

  app.delete(
    "/api/announcements/:id",
    asyncHandler(async (req, res) => {
      const result = await repo.deleteAnnouncement(req.params.id);
      if (!result) return res.status(404).json({ error: "Announcement not found" });
      broadcastEvent("announcement_created", { id: req.params.id });
      res.json(result);
    })
  );

  app.get(
    "/api/notes",
    asyncHandler(async (req, res) => {
      const category = typeof req.query.category === "string" ? req.query.category : "All notes";
      const notes = await repo.listNotes(category);
      res.json({ notes });
    })
  );

  app.post(
    "/api/notes",
    asyncHandler(async (req, res) => {
      const { category, title, text, type, fileId, fileName, mimeType, sizeBytes, sizeLabel } = req.body || {};
      const authorId = resolveUserId(req) || req.body?.authorId;
      if (!VALID_NOTE_CATEGORIES.has(category)) {
        return res.status(400).json({ error: "Invalid note category" });
      }
      const note = await repo.createNote({
        category,
        title,
        text,
        type,
        fileId,
        fileName,
        mimeType,
        sizeBytes,
        sizeLabel,
        authorId,
      });
      broadcastEvent("note_created", { id: note.id });
      res.status(201).json({ note });
    })
  );

  app.delete(
    "/api/notes/:id",
    asyncHandler(async (req, res) => {
      const result = await repo.deleteNote(req.params.id);
      if (!result) return res.status(404).json({ error: "Note not found" });
      broadcastEvent("note_created", { id: req.params.id });
      res.json(result);
    })
  );

  app.get(
    "/api/transfers",
    asyncHandler(async (req, res) => {
      const transfers = await repo.listTransfers(resolveUserId(req));
      res.json({ transfers });
    })
  );

  app.post(
    "/api/transfers",
    asyncHandler(async (req, res) => {
      const senderId = resolveUserId(req) || req.body?.senderId || null;
      const transfer = await repo.createTransfer({
        ...(req.body || {}),
        senderId,
      });
      if (!transfer) return res.status(404).json({ error: "Target peer not found" });
      broadcastEvent("transfer_created", { transferId: transfer.id });
      res.status(201).json({ transfer });
    })
  );

  app.patch(
    "/api/transfers/:id",
    asyncHandler(async (req, res) => {
      const transfer = await repo.updateTransferStatus(req.params.id, req.body || {});
      if (!transfer) return res.status(404).json({ error: "Transfer not found" });
      broadcastEvent("transfer_updated", { transferId: transfer.id });
      res.json({ transfer });
    })
  );

  app.delete(
    "/api/transfers/history",
    asyncHandler(async (req, res) => {
      const result = await repo.clearCompletedTransfers(resolveUserId(req));
      broadcastEvent("transfer_updated");
      res.json(result);
    })
  );

  app.delete(
    "/api/transfers/:id",
    asyncHandler(async (req, res) => {
      const result = await repo.deleteTransfer(req.params.id);
      if (!result) return res.status(404).json({ error: "Transfer not found" });
      broadcastEvent("transfer_updated", { transferId: req.params.id });
      res.json(result);
    })
  );

  app.use((err, _req, res, _next) => {
    const status = err.statusCode || 500;
    if (status >= 500) {
      console.error("Server error:", err);
    }
    res.status(status).json({ error: err.message || "Internal server error" });
  });

  return app;
}

async function createConfiguredDb() {
  if (process.env.USE_EMBEDDED_PG === "true") {
    const { PGlite } = await import("@electric-sql/pglite");
    const dataDir = process.env.PGDATA_DIR || path.join(__dirname, ".pgdata-live");
    const pglite = new PGlite(dataDir);
    await applySchemaAndSeed(pglite);
    return {
      query: (sql, params = []) => pglite.query(sql, params),
      withTransaction: (fn) => pglite.transaction((tx) => fn({ query: (s, p = []) => tx.query(s, p) })),
      close: () => pglite.close(),
    };
  }

  const db = createPgClient();
  await applySchemaAndSeed(db);
  return db;
}

const isEntrypoint = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntrypoint) {
  const port = Number(process.env.PORT || 3000);
  const host = process.env.HOST || "0.0.0.0";
  createConfiguredDb()
    .then((db) => {
      const repo = createRepository(db);
      const app = createApp(repo);
      const server = app.listen(port, host, () => {
        console.log(`JSS BitChat server running at http://localhost:${port}`);
      });

      const shutdown = async () => {
        server.close();
        await db.close();
        process.exit(0);
      };
      process.on("SIGINT", shutdown);
      process.on("SIGTERM", shutdown);
    })
    .catch((err) => {
      console.error("Failed to start JSS BitChat server:", err.message || err);
      process.exitCode = 1;
    });
}
