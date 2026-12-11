import assert from "node:assert/strict";
import { after, before, describe, it } from "node:test";
import request from "supertest";
import { PGlite } from "@electric-sql/pglite";
import { applySchemaAndSeed } from "../db/index.js";
import { createRepository } from "../db/repository.js";
import { createApp } from "../server.js";

describe("Common PostgreSQL Database & REST API", () => {
  let pglite;
  let db;
  let app;

  before(async () => {
    pglite = new PGlite();
    await applySchemaAndSeed(pglite);
    // Run a second time to verify schema.sql and seed.sql are idempotent
    await applySchemaAndSeed(pglite);

    db = {
      query: (sql, params = []) => pglite.query(sql, params),
      withTransaction: (fn) => pglite.transaction((tx) => fn({ query: (s, p = []) => tx.query(s, p) })),
    };

    const repo = createRepository(db);
    app = createApp(repo);
  });

  after(async () => {
    await pglite.close();
  });

  it("serves health check and hides server source files", async () => {
    const health = await request(app).get("/api/health").expect(200);
    assert.deepEqual(health.body, { ok: true, database: "postgresql" });

    await request(app).get("/server.js").expect(404);
    await request(app).get("/.env").expect(404);
    await request(app).get("/").expect(200);
  });

  it("loads seeded bootstrap payload matching the website", async () => {
    const res = await request(app).get("/api/bootstrap").expect(200);
    assert.equal(res.body.me.name, "Arjun Mehta");
    assert.equal(res.body.mesh.nearbyCount, 4);
    assert.equal(res.body.people.length, 5);
    assert.equal(res.body.announcements.length, 3);
    assert.equal(res.body.notes.length, 6);
    assert.equal(res.body.fileTransfers.length, 3);
    assert.ok(res.body.messagesByPerson.maya.length >= 6);
  });

  it("marks a conversation read, sends a message, and searches conversation messages", async () => {
    const readRes = await request(app).patch("/api/conversations/maya/read").expect(200);
    assert.equal(readRes.body.unread, false);

    const postRes = await request(app)
      .post("/api/conversations/maya/messages")
      .send({ text: "See you at the east entrance!" })
      .expect(201);
    assert.equal(postRes.body.message.from, "me");
    assert.equal(postRes.body.message.text, "See you at the east entrance!");

    const searchRes = await request(app)
      .get("/api/conversations/maya/messages?q=east%20entrance")
      .expect(200);
    assert.equal(searchRes.body.messages.length, 2);

    const convs = await request(app).get("/api/conversations").expect(200);
    const maya = convs.body.conversations.find((c) => c.id === "maya");
    assert.equal(maya.preview, "See you at the east entrance!");

    await request(app).get("/api/conversations/nonexistent/messages").expect(404);
  });

  it("creates and validates announcements", async () => {
    await request(app)
      .post("/api/announcements")
      .send({ tag: "InvalidTag", title: "Bad", text: "Bad" })
      .expect(400);

    const created = await request(app)
      .post("/api/announcements")
      .send({ tag: "Academic", title: "Extra DBMS office hours", text: "Room 302 at 4 pm today." })
      .expect(201);
    assert.equal(created.body.announcement.title, "Extra DBMS office hours");
    assert.equal(created.body.announcement.author, "Arjun Mehta");

    const list = await request(app).get("/api/announcements").expect(200);
    assert.equal(list.body.announcements.length, 4);
  });

  it("creates and filters shared notes by subject", async () => {
    await request(app)
      .post("/api/notes")
      .send({ category: "Physics", title: "Bad", text: "Invalid category" })
      .expect(400);

    const created = await request(app)
      .post("/api/notes")
      .send({
        category: "Computer Science",
        title: "PostgreSQL Indexing Guide",
        text: "B-tree vs GIN indexes and query planning.",
        fileName: "pg_indexes.pdf",
        mimeType: "application/pdf",
        sizeBytes: 512000,
      })
      .expect(201);
    assert.equal(created.body.note.size, "500 KB");

    const csNotes = await request(app).get("/api/notes?category=Computer%20Science").expect(200);
    assert.equal(csNotes.body.notes.length, 4);
    assert.equal(csNotes.body.notes[0].title, "PostgreSQL Indexing Guide");
  });

  it("creates, updates, and clears file transfers", async () => {
    const created = await request(app)
      .post("/api/transfers")
      .send({
        direction: "outgoing",
        peerId: "rohan",
        files: [{ name: "schema.sql", size: 8192, type: "application/sql" }],
        status: "sending",
        progress: 10,
      })
      .expect(201);

    const transferId = created.body.transfer.id;
    assert.equal(created.body.transfer.status, "sending");

    const updated = await request(app)
      .patch(`/api/transfers/${transferId}`)
      .send({ status: "sent", progress: 100 })
      .expect(200);
    assert.equal(updated.body.transfer.status, "sent");
    assert.equal(updated.body.transfer.progress, 100);

    const accepted = await request(app)
      .patch("/api/transfers/incoming-maya")
      .send({ status: "received" })
      .expect(200);
    assert.equal(accepted.body.transfer.status, "received");

    const cleared = await request(app).delete("/api/transfers/history").expect(200);
    assert.ok(cleared.body.deletedCount >= 4);

    const remaining = await request(app).get("/api/transfers").expect(200);
    assert.equal(remaining.body.transfers.length, 0);
  });

  it("syncs discovered Android BLE peers via /api/peers/sync and exposes /api/peers", async () => {
    await request(app)
      .post("/api/peers/sync")
      .send({ peerHexId: "invalid-hex", fullName: "Bad Peer" })
      .expect(400);

    const synced = await request(app)
      .post("/api/peers/sync")
      .send({
        peerHexId: "abcdef0123456789abcdef0123456789",
        fullName: "Sanjay Kumar",
        roleLabel: "Computer Science · Year 3",
        campus: "JSS Campus",
        signalBars: 5,
      })
      .expect(201);
    assert.equal(synced.body.peer.name, "Sanjay Kumar");
    assert.equal(synced.body.peer.peerHexId, "abcdef0123456789abcdef0123456789");

    const peersRes = await request(app).get("/api/peers").expect(200);
    assert.ok(peersRes.body.peers.some((p) => p.name === "Sanjay Kumar"));
  });
});
