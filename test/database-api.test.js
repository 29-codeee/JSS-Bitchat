import assert from "node:assert/strict";
import { after, before, describe, it } from "node:test";
import request from "supertest";
import { PGlite } from "@electric-sql/pglite";
import { applySchemaAndSeed } from "../db/index.js";
import { createRepository } from "../db/repository.js";
import { createApp } from "../server.js";

describe("JSS BitChat Real PostgreSQL Database & REST API", () => {
  let pglite;
  let db;
  let app;
  let userShreya;
  let userSanjay;

  before(async () => {
    pglite = new PGlite();
    await applySchemaAndSeed(pglite);
    // Run a second time to verify idempotency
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

  it("starts completely clean with zero dummy users, messages, announcements, notes, or transfers", async () => {
    const health = await request(app).get("/api/health").expect(200);
    assert.deepEqual(health.body, { ok: true, database: "postgresql" });

    const boot = await request(app).get("/api/bootstrap").expect(200);
    assert.equal(boot.body.me, null);
    assert.equal(boot.body.users.length, 0);
    assert.equal(boot.body.announcements.length, 0);
    assert.equal(boot.body.notes.length, 0);
    assert.equal(boot.body.fileTransfers.length, 0);
    // Only the shared campus broadcast channel exists initially
    assert.equal(boot.body.people.length, 1);
    assert.equal(boot.body.people[0].id, "campus-broadcast");
  });

  it("registers real campus users and creates direct + group conversations", async () => {
    const r1 = await request(app)
      .post("/api/users/register")
      .send({ fullName: "Shreya R", roleLabel: "CSE · Year 3", campus: "JSSATE Bengaluru" })
      .expect(201);
    userShreya = r1.body.user;
    assert.equal(userShreya.name, "Shreya R");

    const r2 = await request(app)
      .post("/api/users/register")
      .send({ fullName: "Sanjay K", roleLabel: "CSE · Year 3", campus: "JSSATE Bengaluru" })
      .expect(201);
    userSanjay = r2.body.user;

    const dm = await request(app)
      .post("/api/conversations")
      .set("x-user-id", userShreya.id)
      .send({ isGroup: false, targetUserId: userSanjay.id })
      .expect(201);

    const msg = await request(app)
      .post(`/api/conversations/${dm.body.id}/messages`)
      .set("x-user-id", userShreya.id)
      .send({ text: "Testing real campus chat!" })
      .expect(201);
    assert.equal(msg.body.message.from, userShreya.id);
    assert.equal(msg.body.message.text, "Testing real campus chat!");

    const search = await request(app)
      .get(`/api/conversations/${dm.body.id}/messages?q=campus%20chat`)
      .expect(200);
    assert.equal(search.body.messages.length, 1);
  });

  it("uploads and downloads real files and attaches them to study notes and transfers", async () => {
    const content = Buffer.from("Real BLE Mesh Study Notes Content").toString("base64");
    const uploadRes = await request(app)
      .post("/api/files")
      .set("x-user-id", userShreya.id)
      .send({
        fileName: "ble_notes.txt",
        mimeType: "text/plain",
        sizeBytes: 33,
        dataBase64: content,
      })
      .expect(201);

    const fileId = uploadRes.body.file.id;
    const downloadRes = await request(app).get(`/api/files/${fileId}`).expect(200);
    assert.equal(downloadRes.text, "Real BLE Mesh Study Notes Content");

    const noteRes = await request(app)
      .post("/api/notes")
      .set("x-user-id", userShreya.id)
      .send({
        category: "Computer Science",
        title: "BLE Mesh Guide",
        text: "Real uploaded study note.",
        fileId,
        fileName: "ble_notes.txt",
        mimeType: "text/plain",
        sizeBytes: 33,
      })
      .expect(201);
    assert.equal(noteRes.body.note.fileUrl, `/api/files/${fileId}`);

    const txRes = await request(app)
      .post("/api/transfers")
      .set("x-user-id", userShreya.id)
      .send({
        direction: "outgoing",
        peerId: userSanjay.id,
        files: [{ fileId, name: "ble_notes.txt", size: 33, type: "text/plain" }],
        status: "waiting",
        progress: 100,
      })
      .expect(201);

    const sanjayTransfers = await request(app)
      .get("/api/transfers")
      .set("x-user-id", userSanjay.id)
      .expect(200);
    assert.equal(sanjayTransfers.body.transfers[0].direction, "incoming");
    assert.equal(sanjayTransfers.body.transfers[0].files[0].url, `/api/files/${fileId}`);

    await request(app)
      .patch(`/api/transfers/${txRes.body.transfer.id}`)
      .send({ status: "received" })
      .expect(200);
  });

  it("posts real announcements and syncs Android BLE peers", async () => {
    const ann = await request(app)
      .post("/api/announcements")
      .set("x-user-id", userShreya.id)
      .send({ tag: "Academic", title: "Project Demo at 10 AM", text: "Bring Android devices for BLE mesh test." })
      .expect(201);
    assert.equal(ann.body.announcement.author, "Shreya R");

    const synced = await request(app)
      .post("/api/peers/sync")
      .send({
        peerHexId: "abcdef0123456789abcdef0123456789",
        fullName: "BLE Phone 2",
        roleLabel: "CSE · Year 3",
        campus: "JSSATE Bengaluru",
      })
      .expect(201);
    assert.equal(synced.body.peer.peerHexId, "abcdef0123456789abcdef0123456789");
  });

  it("creates private groups with selected people, restricts visibility to members, and supports adding/leaving members", async () => {
    const r3 = await request(app)
      .post("/api/users/register")
      .send({ fullName: "Ananya M", roleLabel: "CSE · Year 3", campus: "JSSATE Bengaluru" })
      .expect(201);
    const userAnanya = r3.body.user;

    // Shreya creates a group with ONLY Sanjay (not Ananya)
    const grpRes = await request(app)
      .post("/api/conversations")
      .set("x-user-id", userShreya.id)
      .send({ isGroup: true, title: "CSE Mini Project", memberIds: [userSanjay.id] })
      .expect(201);
    const groupId = grpRes.body.id;
    assert.equal(grpRes.body.memberCount, 2);

    // Send a message in the private group
    await request(app)
      .post(`/api/conversations/${groupId}/messages`)
      .set("x-user-id", userShreya.id)
      .send({ text: "Demo slides ready!" })
      .expect(201);

    // Sanjay sees the group with both members
    const sanjayConvs = await request(app)
      .get("/api/conversations")
      .set("x-user-id", userSanjay.id)
      .expect(200);
    const sanjayGrp = sanjayConvs.body.conversations.find((c) => c.id === groupId);
    assert.ok(sanjayGrp);
    assert.equal(sanjayGrp.memberCount, 2);
    assert.equal(sanjayGrp.members.length, 2);

    // Ananya is NOT a member, so she does NOT see the private group or its messages
    const ananyaBoot = await request(app)
      .get("/api/bootstrap")
      .set("x-user-id", userAnanya.id)
      .expect(200);
    assert.equal(ananyaBoot.body.people.some((c) => c.id === groupId), false);
    assert.equal(ananyaBoot.body.messagesByPerson[groupId], undefined);

    // Shreya adds Ananya to the group
    const addRes = await request(app)
      .post(`/api/conversations/${groupId}/members`)
      .set("x-user-id", userShreya.id)
      .send({ memberIds: [userAnanya.id] })
      .expect(200);
    assert.equal(addRes.body.addedCount, 1);
    assert.equal(addRes.body.memberCount, 3);

    // Now Ananya sees the group and its messages
    const ananyaAfterAdd = await request(app)
      .get("/api/conversations")
      .set("x-user-id", userAnanya.id)
      .expect(200);
    assert.equal(ananyaAfterAdd.body.conversations.some((c) => c.id === groupId), true);

    // Ananya leaves the group
    const leaveRes = await request(app)
      .delete(`/api/conversations/${groupId}/members/${userAnanya.id}`)
      .set("x-user-id", userAnanya.id)
      .expect(200);
    assert.equal(leaveRes.body.removed, true);
    assert.equal(leaveRes.body.memberCount, 2);

    const ananyaAfterLeave = await request(app)
      .get("/api/conversations")
      .set("x-user-id", userAnanya.id)
      .expect(200);
    assert.equal(ananyaAfterLeave.body.conversations.some((c) => c.id === groupId), false);
  });

  it("deletes messages, chats, announcements, notes, and file transfers", async () => {
    const grp = await request(app)
      .post("/api/conversations")
      .set("x-user-id", userShreya.id)
      .send({ isGroup: true, title: "Temp Group", memberIds: [userSanjay.id] })
      .expect(201);
    const msg = await request(app)
      .post(`/api/conversations/${grp.body.id}/messages`)
      .set("x-user-id", userShreya.id)
      .send({ text: "Delete me" })
      .expect(201);
    await request(app).delete(`/api/messages/${msg.body.message.id}`).expect(200);
    const msgsAfter = await request(app).get(`/api/conversations/${grp.body.id}/messages`).expect(200);
    assert.equal(msgsAfter.body.messages.some((m) => m.id === msg.body.message.id), false);

    await request(app).delete(`/api/conversations/${grp.body.id}`).expect(200);
    const convsAfter = await request(app).get("/api/conversations").set("x-user-id", userShreya.id).expect(200);
    assert.equal(convsAfter.body.conversations.some((c) => c.id === grp.body.id), false);

    const ann = await request(app)
      .post("/api/announcements")
      .set("x-user-id", userShreya.id)
      .send({ tag: "Community", title: "Temp Ann", text: "To be deleted" })
      .expect(201);
    await request(app).delete(`/api/announcements/${ann.body.announcement.id}`).expect(200);
    const annsAfter = await request(app).get("/api/announcements").expect(200);
    assert.equal(annsAfter.body.announcements.some((a) => a.id === ann.body.announcement.id), false);

    const note = await request(app)
      .post("/api/notes")
      .set("x-user-id", userShreya.id)
      .send({ category: "Mathematics", title: "Temp Note", text: "To be deleted" })
      .expect(201);
    await request(app).delete(`/api/notes/${note.body.note.id}`).expect(200);
    const notesAfter = await request(app).get("/api/notes").expect(200);
    assert.equal(notesAfter.body.notes.some((n) => n.id === note.body.note.id), false);

    const tx = await request(app)
      .post("/api/transfers")
      .set("x-user-id", userShreya.id)
      .send({
        direction: "outgoing",
        peerId: userSanjay.id,
        files: [{ name: "temp.txt", size: 10, type: "text/plain" }],
        status: "waiting",
        progress: 100,
      })
      .expect(201);
    await request(app).delete(`/api/transfers/${tx.body.transfer.id}`).expect(200);
    const txAfter = await request(app).get("/api/transfers").set("x-user-id", userShreya.id).expect(200);
    assert.equal(txAfter.body.transfers.some((t) => t.id === tx.body.transfer.id), false);
  });
});
