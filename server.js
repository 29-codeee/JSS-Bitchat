import "dotenv/config";
import path from "node:path";
import { fileURLToPath } from "node:url";
import express from "express";
import { applySchemaAndSeed, createPgClient } from "./db/index.js";
import { createRepository } from "./db/repository.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));

const VALID_ANNOUNCEMENT_TAGS = new Set(["Campus update", "Academic", "Community"]);
const VALID_NOTE_CATEGORIES = new Set(["Computer Science", "Biology", "Mathematics"]);

/**
 * Wraps an async Express route handler so rejected promises reach error middleware.
 */
function asyncHandler(fn) {
  return (req, res, next) => Promise.resolve(fn(req, res, next)).catch(next);
}

/**
 * Builds the Express application backed by the provided database repository.
 */
export function createApp(repo) {
  const app = express();
  app.use(express.json({ limit: "2mb" }));

  // Serve only the public website assets (keep server/db files private)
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

  app.get(
    "/api/bootstrap",
    asyncHandler(async (_req, res) => {
      const payload = await repo.getBootstrap();
      res.json(payload);
    })
  );

  app.get(
    "/api/peers",
    asyncHandler(async (_req, res) => {
      const mesh = await repo.getMeshStatus();
      res.json(mesh);
    })
  );

  app.post(
    "/api/peers/sync",
    asyncHandler(async (req, res) => {
      const peer = await repo.syncMeshPeer(req.body || {});
      res.status(201).json({ peer });
    })
  );

  app.get(
    "/api/conversations",
    asyncHandler(async (_req, res) => {
      const conversations = await repo.listConversations();
      res.json({ conversations });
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
      const message = await repo.createMessage(req.params.id, req.body || {});
      if (!message) return res.status(404).json({ error: "Conversation not found" });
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
      const { tag = "Campus update", title, text, authorId } = req.body || {};
      if (!VALID_ANNOUNCEMENT_TAGS.has(tag)) {
        return res.status(400).json({ error: "Invalid announcement tag" });
      }
      const announcement = await repo.createAnnouncement({ tag, title, text, authorId });
      res.status(201).json({ announcement });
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
      const { category, title, text, type, fileName, mimeType, sizeBytes, sizeLabel, authorId } = req.body || {};
      if (!VALID_NOTE_CATEGORIES.has(category)) {
        return res.status(400).json({ error: "Invalid note category" });
      }
      const note = await repo.createNote({
        category,
        title,
        text,
        type,
        fileName,
        mimeType,
        sizeBytes,
        sizeLabel,
        authorId,
      });
      res.status(201).json({ note });
    })
  );

  app.get(
    "/api/transfers",
    asyncHandler(async (_req, res) => {
      const transfers = await repo.listTransfers();
      res.json({ transfers });
    })
  );

  app.post(
    "/api/transfers",
    asyncHandler(async (req, res) => {
      const transfer = await repo.createTransfer(req.body || {});
      if (!transfer) return res.status(404).json({ error: "Target peer not found" });
      res.status(201).json({ transfer });
    })
  );

  app.patch(
    "/api/transfers/:id",
    asyncHandler(async (req, res) => {
      const transfer = await repo.updateTransferStatus(req.params.id, req.body || {});
      if (!transfer) return res.status(404).json({ error: "Transfer not found" });
      res.json({ transfer });
    })
  );

  app.delete(
    "/api/transfers/history",
    asyncHandler(async (_req, res) => {
      const result = await repo.clearCompletedTransfers();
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
    const dataDir = process.env.PGDATA_DIR || path.join(__dirname, ".pgdata");
    const pglite = new PGlite(dataDir);
    await applySchemaAndSeed(pglite);
    return {
      query: (sql, params = []) => pglite.query(sql, params),
      withTransaction: (fn) => pglite.transaction((tx) => fn({ query: (s, p = []) => tx.query(s, p) })),
      close: () => pglite.close(),
    };
  }

  const db = createPgClient();
  // Ensure schema and seed exist on startup when connecting to a fresh PostgreSQL DB
  await applySchemaAndSeed(db);
  return db;
}

const isEntrypoint = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntrypoint) {
  const port = Number(process.env.PORT || 3000);
  createConfiguredDb()
    .then((db) => {
      const repo = createRepository(db);
      const app = createApp(repo);
      const server = app.listen(port, () => {
        console.log(`Common server running at http://localhost:${port}`);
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
      console.error("Failed to start Common server:", err.message || err);
      process.exitCode = 1;
    });
}
