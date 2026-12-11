import "dotenv/config";
import { applySchemaAndSeed, createPgClient } from "./index.js";

async function main() {
  const db = createPgClient();
  try {
    await applySchemaAndSeed(db);
    const counts = await db.query(`
      SELECT
        (SELECT COUNT(*) FROM users) AS users,
        (SELECT COUNT(*) FROM conversations) AS conversations,
        (SELECT COUNT(*) FROM messages) AS messages,
        (SELECT COUNT(*) FROM announcements) AS announcements,
        (SELECT COUNT(*) FROM shared_notes) AS shared_notes,
        (SELECT COUNT(*) FROM file_transfers) AS file_transfers
    `);
    console.log("PostgreSQL schema and seed applied successfully:", counts.rows[0]);
  } finally {
    await db.close();
  }
}

main().catch((error) => {
  console.error("Failed to initialize PostgreSQL database:", error.message || error);
  process.exitCode = 1;
});
