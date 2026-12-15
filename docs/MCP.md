# MCP server

The mod includes a [Model Context Protocol](https://modelcontextprotocol.io) (MCP) server, so AI agents and coding assistants can read and edit the open Minecraft world through tools. It runs on the HTTP server at `http://localhost:9000/mcp` whenever a world is open.

## Connecting

The server uses MCP's Streamable HTTP transport. For example:

**Claude Code**

```sh
claude mcp add --transport http gdmc http://localhost:9000/mcp
```

**Other clients** (Cursor, VS Code, Claude Desktop and others that take a JSON config)

```json
{
	"mcpServers": {
		"gdmc": {
			"type": "http",
			"url": "http://localhost:9000/mcp"
		}
	}
}
```

Open a world before the agent starts using the tools; the server only runs while a world is open.

## Tools

| tool              | endpoint            | description |
|-------------------|---------------------|-------------|
| `get_server_info` | `OPTIONS /`         | Minecraft, data and mod version |
| `get_build_area`  | `GET /buildarea`    | Current or saved build area |
| `get_players`     | `GET /players`      | Online players, optionally with full NBT |
| `get_blocks`      | `GET /blocks`       | Blocks in a box, at most 4096 per call |
| `place_blocks`    | `PUT /blocks`       | Place blocks, with absolute or `~` relative positions |
| `run_commands`    | `POST /commands`    | Run Minecraft commands |
| `get_heightmap`   | `GET /heightmap`    | Surface height per column, at most 16384 columns per call |
| `get_biomes`      | `GET /biomes`       | Biomes in a box, at most 4096 positions per call |
| `get_entities`    | `GET /entities`     | Entities matching a target selector |
| `spawn_entities`  | `PUT /entities`     | Summon entities |
| `edit_entities`   | `PATCH /entities`   | Merge SNBT into existing entities |
| `remove_entities` | `DELETE /entities`  | Remove entities by UUID |

Each tool takes the same parameters as its [HTTP endpoint](./Endpoints.md) and returns the endpoint's JSON response as text. Endpoint errors (e.g. no build area set) come back as tool results with `isError: true`, so the agent can see and correct them. The read limits keep responses small enough for an agent's context window; read larger areas in several calls.

`/chunks` and `/structure` return binary NBT files and have no tools; use the HTTP or [WebSocket](./WebSocket.md) interface for them.

## Protocol details

- Supported protocol versions: `2026-07-28`, and the `initialize` handshake of `2025-11-25`, `2025-06-18` and `2025-03-26`.
- Stateless: each POST gets a single JSON response. There are no sessions and no SSE streams; `GET /mcp` returns `405`.
- Requests from browsers are only accepted from `localhost`, `127.0.0.1` or `[::1]` origins (DNS rebinding protection). Clients that send no `Origin` header are always allowed.

## Settings

| Setting | Fabric (`config/gdmc_http_interface.json`) | NeoForge (`config/gdmc_http_interface-common.toml`) | default |
|---------|---------------------------------------------|------------------------------------------------------|---------|
| Enable MCP endpoint | `mcp_enabled` | `gdmc mcp enabled` | `true` |

The MCP endpoint uses the HTTP server's host and port.

## Security

The tools give an agent full control over the world, including running any command. The HTTP server binds to all network interfaces by default (host setting `localhost`), so anyone who can reach port 9000 on your machine can use it. Keep the port closed to other machines, or set the host setting to `127.0.0.1`.
