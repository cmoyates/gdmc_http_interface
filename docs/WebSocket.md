# WebSocket interface

Next to the HTTP interface, the mod runs a WebSocket server, by default at `ws://localhost:9001/`. Over one open connection a client can:

- **Send requests** to any [HTTP endpoint](./Endpoints.md), with the same paths, query parameters, headers and bodies. This skips the cost of an HTTP request per call, and lets a client send many requests without waiting for each answer.
- **Subscribe to game events** (chat, players joining, leaving and moving, blocks broken and placed) that the server pushes as they happen.

Every message, in both directions, is a JSON object in a WebSocket text frame.

## Requests

```json
{
	"id": 1,
	"method": "PUT",
	"path": "/blocks",
	"query": {"x": 10, "y": 64, "z": -20, "doBlockUpdates": false},
	"headers": {"Accept": "application/json"},
	"body": [{"id": "minecraft:stone", "x": "~", "y": "~", "z": "~"}]
}
```

| key            | required | defaults to | description |
|----------------|----------|-------------|-------------|
| `type`         | no       | `"request"` | Message type. |
| `id`           | no       |             | Any JSON value. Copied into the response, so replies can be matched to requests. |
| `method`       | no       | `"GET"`     | HTTP method of the endpoint. |
| `path`         | yes      |             | Endpoint path, e.g. `/blocks`. |
| `query`        | no       |             | Query parameters, as an object (values are converted to strings) or as a URL-encoded string such as `"x=10&y=64"`. |
| `headers`      | no       |             | Request headers as an object, e.g. `{"Accept": "text/plain"}` to get SNBT from `/chunks` or `/structure`. |
| `body`         | no       |             | Request body. A string is sent as is (e.g. commands for `/commands`, one per line); any other JSON value is sent as JSON. |
| `bodyEncoding` | no       |             | `"base64"` if `body` is base64-encoded binary data, e.g. an NBT file for `POST /structure`. |

### Response

```json
{
	"type": "response",
	"id": 1,
	"status": 200,
	"contentType": "application/json; charset=UTF-8",
	"body": [{"status": 1}]
}
```

`status` and `body` are what the HTTP endpoint would have returned, errors included (e.g. `400` with `{"status": 400, "message": "..."}`). JSON bodies arrive parsed, text bodies as strings, and binary bodies (NBT) as base64 strings with `"bodyEncoding": "base64"`.

Requests from all connections, and from HTTP, run one at a time in the order they arrive. Responses therefore come back in request order, but match them by `id` rather than relying on that.

## Events

Subscribe to one or more event types, or to `"*"` for all of them:

```json
{"id": 2, "type": "subscribe", "events": ["chat", "block_place"]}
```

The server answers with the full list of event types the connection is now subscribed to:

```json
{"type": "subscribed", "id": 2, "events": ["chat", "block_place"]}
```

`{"type": "unsubscribe", "events": [...]}` removes event types; without `events` it removes all of them. A connection receives no events until it subscribes.

Events look like this. `tick` is the server's tick count when the event was sent.

```json
{
	"type": "event",
	"event": "block_place",
	"tick": 18233,
	"data": {
		"dimension": "minecraft:overworld",
		"x": 12, "y": 64, "z": -3,
		"id": "minecraft:oak_stairs",
		"state": {"facing": "north", "half": "bottom", "shape": "straight", "waterlogged": "false"},
		"player": {"name": "Steve", "uuid": "..."}
	}
}
```

| event          | when                                                          | `data` |
|----------------|---------------------------------------------------------------|--------|
| `chat`         | A player sends a chat message                                 | `name`, `uuid`, `message` |
| `player_join`  | A player joins the world                                      | `name`, `uuid`, `dimension`, `x`, `y`, `z`, `yaw`, `pitch` |
| `player_leave` | A player leaves the world                                     | `name`, `uuid` |
| `player_move`  | A player moved or turned. Checked 4 times per second; only sent on change | `name`, `uuid`, `dimension`, `x`, `y`, `z`, `yaw`, `pitch` |
| `block_break`  | A player breaks a block                                       | `dimension`, `x`, `y`, `z`, `id` and `state` of the broken block, `player` |
| `block_place`  | A player (or other entity using a block item) places a block  | `dimension`, `x`, `y`, `z`, `id` and `state` of the placed block, `player` if placed by a player |

Block changes made through the interface itself (`PUT /blocks`, `/commands`, structures) and by game mechanics (water flowing, explosions, mobs) do not produce events.

## Other messages

- `{"type": "ping", "id": 3}` is answered with `{"type": "pong", "id": 3}`.
- Malformed messages are answered with `{"type": "error", "id": ..., "message": "..."}`.

## Security

Web pages can open WebSocket connections to any address. To stop a website open in your browser from controlling your world, the server refuses handshakes whose `Origin` header is not `localhost`, `127.0.0.1` or `[::1]`. Programs that send no `Origin` header (scripts, game tools) are always allowed.

## Settings

| Setting | Fabric (`config/gdmc_http_interface.json`) | NeoForge (`config/gdmc_http_interface-common.toml`) | default |
|---------|---------------------------------------------|------------------------------------------------------|---------|
| Enable WebSocket server | `websocket_enabled` | `gdmc websocket enabled` | `true` |
| Port | `websocket_port` | `gdmc websocket port` | `9001` |

The WebSocket server listens on the same host address as the HTTP server. If its port is taken, the HTTP server still starts; the error is logged.

## Example (JavaScript)

```js
const socket = new WebSocket("ws://localhost:9001/");
let nextId = 1;
const pending = new Map();

function request(method, path, query, body) {
	const id = nextId++;
	socket.send(JSON.stringify({id, method, path, query, body}));
	return new Promise((resolve) => pending.set(id, resolve));
}

socket.onmessage = ({data}) => {
	const message = JSON.parse(data);
	if (message.type === "event") {
		console.log(message.event, message.data);
	} else if (pending.has(message.id)) {
		pending.get(message.id)(message);
		pending.delete(message.id);
	}
};

socket.onopen = async () => {
	socket.send(JSON.stringify({type: "subscribe", events: ["chat"]}));
	const blocks = await request("GET", "/blocks", {x: 0, y: 64, z: 0, dx: 4, dy: 1, dz: 4});
	console.log(blocks.body);
};
```
