package nl.nielspoldervaart.gdmc.common.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import net.minecraft.server.MinecraftServer;
import nl.nielspoldervaart.gdmc.common.utils.ModVersionRecord;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Model Context Protocol server over the Streamable HTTP transport, at {@code /mcp} on the HTTP server.
 * <p>
 * Stateless: every response is a single JSON object, with no SSE streams and no sessions. Supports protocol
 * version 2026-07-28 (per-request {@code _meta} version, {@code server/discover}) and, for older clients,
 * 2025-03-26 to 2025-11-25 (the {@code initialize} handshake).
 */
public class McpHttpHandler implements HttpHandler {

	private static final Logger LOGGER = LogManager.getLogger();

	static final String MODERN_PROTOCOL_VERSION = "2026-07-28";
	static final List<String> LEGACY_PROTOCOL_VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26");
	private static final String PROTOCOL_VERSION_META_KEY = "io.modelcontextprotocol/protocolVersion";
	private static final Set<String> LOCAL_ORIGIN_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

	// JSON-RPC and MCP error codes
	private static final int PARSE_ERROR = -32700;
	private static final int INVALID_REQUEST = -32600;
	private static final int METHOD_NOT_FOUND = -32601;
	private static final int INVALID_PARAMS = -32602;
	private static final int HEADER_MISMATCH = -32020;
	private static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;

	private final MinecraftServer mcServer;

	/** HTTP status and JSON body of a reply. A {@code null} body means 202 Accepted with no body. */
	private record Reply(int httpStatus, JsonElement body) {
		static final Reply ACCEPTED = new Reply(202, null);
	}

	public McpHttpHandler(MinecraftServer mcServer) {
		this.mcServer = mcServer;
	}

	@Override
	public void handle(HttpExchange exchange) throws IOException {
		try {
			Headers requestHeaders = exchange.getRequestHeaders();
			String origin = requestHeaders.getFirst("Origin");
			if (origin != null && !isLocalOrigin(origin)) {
				send(exchange, new Reply(403, errorResponse(null, INVALID_REQUEST, "Origin not allowed: " + origin)));
				return;
			}

			String method = exchange.getRequestMethod().toUpperCase();
			if (method.equals("OPTIONS")) {
				sendPreflight(exchange, origin);
				return;
			}
			if (!method.equals("POST")) {
				exchange.getResponseHeaders().set("Allow", "POST, OPTIONS");
				send(exchange, new Reply(405, errorResponse(null, INVALID_REQUEST, "Use POST to send JSON-RPC messages to this MCP endpoint.")));
				return;
			}

			JsonElement body;
			try {
				body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			} catch (JsonParseException e) {
				send(exchange, new Reply(400, errorResponse(null, PARSE_ERROR, "Parse error: " + e.getMessage())));
				return;
			}

			if (body.isJsonArray()) {
				// JSON-RPC batches were allowed in protocol version 2025-03-26.
				JsonArray responses = new JsonArray();
				for (JsonElement message : body.getAsJsonArray()) {
					Reply reply = message.isJsonObject() ?
						handleMessage(message.getAsJsonObject(), requestHeaders) :
						new Reply(400, errorResponse(null, INVALID_REQUEST, "Batch entries must be JSON objects."));
					if (reply.body() != null) {
						responses.add(reply.body());
					}
				}
				send(exchange, responses.isEmpty() ? Reply.ACCEPTED : new Reply(200, responses));
			} else if (body.isJsonObject()) {
				send(exchange, handleMessage(body.getAsJsonObject(), requestHeaders));
			} else {
				send(exchange, new Reply(400, errorResponse(null, INVALID_REQUEST, "Body must be a JSON-RPC message object.")));
			}
		} catch (Exception e) {
			LOGGER.error("MCP request failed", e);
			send(exchange, new Reply(500, errorResponse(null, -32603, "Internal error: " + e.getMessage())));
		} finally {
			exchange.close();
		}
	}

	private Reply handleMessage(JsonObject message, Headers requestHeaders) {
		if (!message.has("method")) {
			// A client's response to a server request. This server never sends requests, so just accept it.
			return message.has("result") || message.has("error") ?
				Reply.ACCEPTED :
				new Reply(400, errorResponse(message.get("id"), INVALID_REQUEST, "Not a JSON-RPC request or notification."));
		}
		String method = message.get("method").getAsString();
		JsonElement id = message.get("id");
		JsonObject params = message.has("params") && message.get("params").isJsonObject() ?
			message.getAsJsonObject("params") : new JsonObject();

		if (id == null || id.isJsonNull()) {
			// Notifications (initialized, cancelled, ...) need no action.
			return Reply.ACCEPTED;
		}

		if (method.equals("initialize")) {
			return new Reply(200, resultResponse(id, initializeResult(params)));
		}

		// Work out which protocol version this request uses.
		String headerVersion = requestHeaders.getFirst("MCP-Protocol-Version");
		String metaVersion = metaProtocolVersion(params);
		String protocolVersion;
		if (metaVersion != null) {
			if (headerVersion != null && !headerVersion.equals(metaVersion)) {
				return new Reply(400, errorResponse(id, HEADER_MISMATCH,
					"Header mismatch: MCP-Protocol-Version header value '" + headerVersion + "' does not match body value '" + metaVersion + "'"));
			}
			protocolVersion = metaVersion;
		} else if (headerVersion != null) {
			if (headerVersion.equals(MODERN_PROTOCOL_VERSION)) {
				return new Reply(400, errorResponse(id, HEADER_MISMATCH,
					"Header mismatch: request _meta is missing " + PROTOCOL_VERSION_META_KEY));
			}
			protocolVersion = headerVersion;
		} else {
			// Clients older than 2025-06-18 did not send the header.
			protocolVersion = "2025-03-26";
		}
		if (!protocolVersion.equals(MODERN_PROTOCOL_VERSION) && !LEGACY_PROTOCOL_VERSIONS.contains(protocolVersion)) {
			JsonObject errorData = new JsonObject();
			errorData.add("supported", supportedVersionsJson());
			errorData.addProperty("requested", protocolVersion);
			JsonObject response = errorResponse(id, UNSUPPORTED_PROTOCOL_VERSION, "Unsupported protocol version");
			response.getAsJsonObject("error").add("data", errorData);
			return new Reply(400, response);
		}
		boolean isModern = protocolVersion.equals(MODERN_PROTOCOL_VERSION);

		String methodHeader = requestHeaders.getFirst("Mcp-Method");
		if (isModern && methodHeader != null && !methodHeader.equals(method)) {
			return new Reply(400, errorResponse(id, HEADER_MISMATCH,
				"Header mismatch: Mcp-Method header value '" + methodHeader + "' does not match body value '" + method + "'"));
		}

		JsonObject result;
		switch (method) {
			case "server/discover" -> result = discoverResult();
			case "ping" -> result = new JsonObject();
			case "tools/list" -> {
				result = new JsonObject();
				result.add("tools", McpTools.listToolsJson());
				if (isModern) {
					result.addProperty("ttlMs", 3600000);
					result.addProperty("cacheScope", "public");
				}
			}
			case "tools/call" -> {
				String toolName = params.has("name") ? params.get("name").getAsString() : null;
				if (toolName == null || !McpTools.hasTool(toolName)) {
					return new Reply(isModern ? 404 : 200, errorResponse(id, INVALID_PARAMS, "Unknown tool: " + toolName));
				}
				String nameHeader = requestHeaders.getFirst("Mcp-Name");
				if (isModern && nameHeader != null && !nameHeader.equals(toolName)) {
					return new Reply(400, errorResponse(id, HEADER_MISMATCH,
						"Header mismatch: Mcp-Name header value '" + nameHeader + "' does not match body value '" + toolName + "'"));
				}
				JsonObject arguments = params.has("arguments") && params.get("arguments").isJsonObject() ?
					params.getAsJsonObject("arguments") : new JsonObject();
				result = McpTools.callTool(mcServer, toolName, arguments);
			}
			default -> {
				return new Reply(isModern ? 404 : 200, errorResponse(id, METHOD_NOT_FOUND, "Method not found: " + method));
			}
		}
		if (isModern) {
			result.addProperty("resultType", "complete");
		}
		return new Reply(200, resultResponse(id, result));
	}

	private static String metaProtocolVersion(JsonObject params) {
		if (params.has("_meta") && params.get("_meta").isJsonObject()) {
			JsonObject meta = params.getAsJsonObject("_meta");
			if (meta.has(PROTOCOL_VERSION_META_KEY)) {
				return meta.get(PROTOCOL_VERSION_META_KEY).getAsString();
			}
		}
		return null;
	}

	private static JsonObject initializeResult(JsonObject params) {
		String requestedVersion = params.has("protocolVersion") ? params.get("protocolVersion").getAsString() : null;
		JsonObject result = new JsonObject();
		result.addProperty("protocolVersion",
			LEGACY_PROTOCOL_VERSIONS.contains(requestedVersion) ? requestedVersion : LEGACY_PROTOCOL_VERSIONS.getFirst());
		result.add("capabilities", capabilitiesJson());
		result.add("serverInfo", serverInfoJson());
		result.addProperty("instructions", McpTools.SERVER_INSTRUCTIONS);
		return result;
	}

	private static JsonObject discoverResult() {
		JsonObject result = new JsonObject();
		result.add("supportedVersions", supportedVersionsJson());
		result.add("capabilities", capabilitiesJson());
		result.addProperty("instructions", McpTools.SERVER_INSTRUCTIONS);
		result.addProperty("ttlMs", 3600000);
		result.addProperty("cacheScope", "public");
		JsonObject meta = new JsonObject();
		meta.add("io.modelcontextprotocol/serverInfo", serverInfoJson());
		result.add("_meta", meta);
		return result;
	}

	private static JsonArray supportedVersionsJson() {
		JsonArray versions = new JsonArray();
		versions.add(MODERN_PROTOCOL_VERSION);
		LEGACY_PROTOCOL_VERSIONS.forEach(versions::add);
		return versions;
	}

	private static JsonObject capabilitiesJson() {
		JsonObject tools = new JsonObject();
		tools.addProperty("listChanged", false);
		JsonObject capabilities = new JsonObject();
		capabilities.add("tools", tools);
		return capabilities;
	}

	private static JsonObject serverInfoJson() {
		JsonObject serverInfo = new JsonObject();
		serverInfo.addProperty("name", "gdmc-http-interface");
		serverInfo.addProperty("title", "GDMC HTTP Interface");
		String modVersion = ModVersionRecord.getModVersion();
		serverInfo.addProperty("version", modVersion == null ? "unknown" : modVersion);
		return serverInfo;
	}

	private static JsonObject resultResponse(JsonElement id, JsonObject result) {
		JsonObject response = new JsonObject();
		response.addProperty("jsonrpc", "2.0");
		response.add("id", id);
		response.add("result", result);
		return response;
	}

	private static JsonObject errorResponse(JsonElement id, int code, String message) {
		JsonObject error = new JsonObject();
		error.addProperty("code", code);
		error.addProperty("message", message);
		JsonObject response = new JsonObject();
		response.addProperty("jsonrpc", "2.0");
		if (id != null) {
			response.add("id", id);
		}
		response.add("error", error);
		return response;
	}

	/**
	 * Only pages served from this machine may call the MCP endpoint from a browser, which guards against DNS
	 * rebinding attacks. Requests without an Origin header (non-browser clients) are always allowed.
	 */
	private static boolean isLocalOrigin(String origin) {
		try {
			String host = URI.create(origin).getHost();
			return host != null && LOCAL_ORIGIN_HOSTS.contains(host.toLowerCase());
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	private static void sendPreflight(HttpExchange exchange, String origin) throws IOException {
		Headers responseHeaders = exchange.getResponseHeaders();
		if (origin != null) {
			responseHeaders.set("Access-Control-Allow-Origin", origin);
			responseHeaders.set("Vary", "Origin");
		}
		responseHeaders.set("Access-Control-Allow-Methods", "POST, OPTIONS");
		responseHeaders.set("Access-Control-Allow-Headers", "Content-Type, Accept, MCP-Protocol-Version, Mcp-Method, Mcp-Name, Authorization");
		exchange.sendResponseHeaders(204, -1);
	}

	private static void send(HttpExchange exchange, Reply reply) throws IOException {
		Headers responseHeaders = exchange.getResponseHeaders();
		String origin = exchange.getRequestHeaders().getFirst("Origin");
		if (origin != null && isLocalOrigin(origin)) {
			responseHeaders.set("Access-Control-Allow-Origin", origin);
			responseHeaders.set("Vary", "Origin");
		}
		if (reply.body() == null) {
			exchange.sendResponseHeaders(reply.httpStatus(), -1);
			return;
		}
		byte[] responseBytes = reply.body().toString().getBytes(StandardCharsets.UTF_8);
		responseHeaders.set("Content-Type", "application/json; charset=UTF-8");
		exchange.sendResponseHeaders(reply.httpStatus(), responseBytes.length);
		try (OutputStream outputStream = exchange.getResponseBody()) {
			outputStream.write(responseBytes);
		}
	}
}
