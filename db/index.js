import fs from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import pg from "pg";

const { Pool } = pg;
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT_DIR = path.resolve(__dirname, "..");

/**
 * Wraps a node-postgres Pool with query, transaction, and lifecycle helpers.
 * @param {import("pg").PoolConfig} [config]
 */
export function createPgClient(config = {}) {
  const connectionString = config.connectionString ?? process.env.DATABASE_URL;
  const pool = new Pool(
    connectionString
      ? { connectionString, ...config }
      : {
          host: process.env.PGHOST || "localhost",
          port: Number(process.env.PGPORT || 5432),
          database: process.env.PGDATABASE || "common_campus",
          user: process.env.PGUSER || "postgres",
          password: process.env.PGPASSWORD || "postgres",
          ...config,
        }
  );

  return {
    pool,
    /** @param {string} text @param {unknown[]} [params] */
    query(text, params = []) {
      return pool.query(text, params);
    },
    /** @param {(client: { query: (t: string, p?: unknown[]) => Promise<any> }) => Promise<T>} fn @template T */
    async withTransaction(fn) {
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        const result = await fn(client);
        await client.query("COMMIT");
        return result;
      } catch (error) {
        await client.query("ROLLBACK");
        throw error;
      } finally {
        client.release();
      }
    },
    async close() {
      await pool.end();
    },
  };
}

/**
 * Executes database/schema.sql and database/seed.sql against the given db wrapper.
 * Supports both pg (via pool.query) and PGlite (via exec).
 */
export async function applySchemaAndSeed(db) {
  const schemaSql = await fs.readFile(path.join(ROOT_DIR, "database", "schema.sql"), "utf8");
  const seedSql = await fs.readFile(path.join(ROOT_DIR, "database", "seed.sql"), "utf8");

  if (typeof db.exec === "function") {
    await db.exec(schemaSql);
    await db.exec(seedSql);
    return;
  }

  await db.query(schemaSql);
  await db.query(seedSql);
}
