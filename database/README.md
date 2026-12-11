# Common Campus PostgreSQL Database

This directory contains the PostgreSQL schema, initial seed data, and container configuration for the **Common — Campus, connected** web application (and peer identity alignment with `bitchat-android`).

## Schema Overview

```mermaid
erDiagram
    users ||--o{ conversation_members : participates
    conversations ||--o{ conversation_members : has
    conversations ||--o{ conversation_relay_hops : routes_via
    conversations ||--o{ messages : contains
    users ||--o{ messages : sends
    messages ||--o{ message_attachments : includes
    users ||--o{ announcements : publishes
    users ||--o{ shared_notes : shares
    users ||--o{ file_transfers : exchanges
    file_transfers ||--o{ transfer_files : bundles
```

### Tables

| Table | Purpose |
|---|---|
| `users` | Campus profiles and mesh peers (including 128-bit `peer_hex_id`, role, nearby status, signal strength) |
| `conversations` | Direct chats and group channels with unread state and preview text |
| `conversation_members` | Many-to-many membership for 1-on-1 and group conversations |
| `conversation_relay_hops` | Multi-hop mesh route displayed in the conversation info panel |
| `messages` | Chat messages, relay notices, day dividers, and delivery status (`queued`, `relayed`, `delivered`, `read`, `failed`) |
| `message_attachments` | File attachments linked to individual chat messages |
| `announcements` | Campus bulletin posts (`Campus update`, `Academic`, `Community`) |
| `shared_notes` | Offline-ready study notes categorized by subject |
| `file_transfers` | Peer-to-peer incoming/outgoing file transfer sessions and progress |
| `transfer_files` | Individual files inside each transfer |

### Views

- `v_mesh_status` — computes `nearby_peer_count` and `avg_signal_bars` from `users`.
- `v_conversation_overview` — joins conversations with message counts.

## Quick Start

### Option 1: Docker Compose (Recommended)

```bash
docker compose -f database/docker-compose.yml up -d
```

PostgreSQL starts on `localhost:5432` and automatically runs `schema.sql` and `seed.sql` on first boot.

### Option 2: Existing Local PostgreSQL Installation

Create the database and apply the schema + seed files:

```bash
createdb common_campus
psql -d common_campus -f database/schema.sql
psql -d common_campus -f database/seed.sql
```

Or using Node.js after configuring `.env`:

```bash
npm install
npm run db:init
npm start
```
