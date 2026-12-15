package nl.nielspoldervaart.gdmc.common.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import nl.nielspoldervaart.gdmc.common.bridge.EndpointDispatcher;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.net.URLEncoder;

/**
 * MCP tools. Each tool maps its arguments onto one HTTP endpoint request and returns the endpoint's response
 * body as text. Binary endpoints ({@code /chunks}, {@code /structure}) are left out; agents that need them can use
 * the HTTP or WebSocket interface.
 */
public final class McpTools {

	/** Most blocks or biomes one read may return, to keep responses small enough for an agent's context. */
	static final int MAX_BLOCKS_PER_READ = 4096;
	/** Most columns one heightmap read may return. */
	static final int MAX_HEIGHTMAP_COLUMNS = 16384;

	static final String SERVER_INSTRUCTIONS = """
		Reads and edits the Minecraft world that is currently open, through the GDMC HTTP Interface mod.
		Coordinates are world block coordinates; in the overworld Y runs from -64 to 319. \
		Call get_build_area first: settlement generators usually stay inside the build area, and the \
		withinBuildArea flag on reads and writes enforces that. Use get_heightmap to find ground level instead \
		of reading many blocks. Reads are capped (4096 blocks per get_blocks/get_biomes call), so read large \
		areas in pieces. In place_blocks and spawn_entities, x/y/z of each item may be absolute integers or \
		relative strings like "~2" that count from the request's x/y/z.""";

	/** HTTP request a tool call turns into. */
	private record EndpointCall(String method, String path, Map<String, String> query, String body) {}

	/** Thrown for arguments that fail validation; becomes an {@code isError} tool result. */
	static final class ToolArgumentException extends RuntimeException {
		ToolArgumentException(String message) {
			super(message);
		}
	}

	@FunctionalInterface
	private interface CallBuilder {
		EndpointCall build(JsonObject arguments);
	}

	private record Tool(String name, String title, String description, JsonObject inputSchema, boolean readOnly, boolean destructive, CallBuilder callBuilder) {

		JsonObject toJson() {
			JsonObject json = new JsonObject();
			json.addProperty("name", name);
			json.addProperty("title", title);
			json.addProperty("description", description);
			json.add("inputSchema", inputSchema);
			JsonObject annotations = new JsonObject();
			annotations.addProperty("title", title);
			annotations.addProperty("readOnlyHint", readOnly);
			if (!readOnly) {
				annotations.addProperty("destructiveHint", destructive);
			}
			annotations.addProperty("openWorldHint", false);
			json.add("annotations", annotations);
			return json;
		}
	}

	private static final List<Tool> TOOLS = new ArrayList<>();

	static {
		TOOLS.add(new Tool(
			"get_server_info", "Get server info",
			"Get the Minecraft version, world data version and GDMC HTTP Interface mod version.",
			new SchemaBuilder().build(),
			true, false,
			arguments -> new EndpointCall("OPTIONS", "/", Map.of(), null)
		));

		TOOLS.add(new Tool(
			"get_build_area", "Get build area",
			"Get the current build area (the region a generator is meant to build in), or a saved build area by name. Returns an error if none is set.",
			new SchemaBuilder()
				.string("name", "Name of a saved build area. Omit to get the current build area.")
				.build(),
			true, false,
			arguments -> new EndpointCall("GET", "/buildarea", query(arguments, "name"), null)
		));

		TOOLS.add(new Tool(
			"get_players", "Get players",
			"List online players: name, UUID and, with includeData, full player NBT (position, inventory, etc.).",
			new SchemaBuilder()
				.string("selector", "Target selector for players, e.g. \"@a[distance=..50]\". Defaults to \"@a\".")
				.bool("includeData", "Include full player NBT data. Defaults to false.")
				.dimension()
				.build(),
			true, false,
			arguments -> new EndpointCall("GET", "/players", query(arguments, "selector", "includeData", "dimension"), null)
		));

		TOOLS.add(new Tool(
			"get_blocks", "Get blocks",
			"Read the blocks in a box starting at x/y/z and spanning dx/dy/dz blocks (negative spans go the other way). At most " + MAX_BLOCKS_PER_READ + " blocks per call.",
			new SchemaBuilder()
				.integer("x", "X coordinate of the box's corner.").integer("y", "Y coordinate of the box's corner.").integer("z", "Z coordinate of the box's corner.")
				.integer("dx", "Size along X. Defaults to 1.").integer("dy", "Size along Y. Defaults to 1.").integer("dz", "Size along Z. Defaults to 1.")
				.bool("includeState", "Include block states such as facing or waterlogged. Defaults to false.")
				.bool("includeData", "Include block entity NBT data, such as chest contents. Defaults to false.")
				.bool("withinBuildArea", "Skip positions outside the build area. Defaults to false.")
				.dimension()
				.required("x", "y", "z")
				.build(),
			true, false,
			arguments -> {
				requireVolumeAtMost(arguments, MAX_BLOCKS_PER_READ, "blocks");
				return new EndpointCall("GET", "/blocks",
					query(arguments, "x", "y", "z", "dx", "dy", "dz", "includeState", "includeData", "withinBuildArea", "dimension"), null);
			}
		));

		TOOLS.add(new Tool(
			"place_blocks", "Place blocks",
			"Place blocks. Each block has an id and a position; positions may be absolute integers or relative strings like \"~1\" counted from the x/y/z arguments. Returns a status per block (1 = changed, 0 = unchanged).",
			new SchemaBuilder()
				.objectArray("blocks", "Blocks to place.", new SchemaBuilder()
					.string("id", "Namespaced block ID, e.g. \"minecraft:oak_planks\".")
					.coordinate("x").coordinate("y").coordinate("z")
					.object("state", "Block state properties, e.g. {\"facing\": \"north\"}.")
					.string("data", "Block entity data as SNBT, e.g. chest contents.")
					.required("id")
					.build())
				.integer("x", "Origin X for relative (~) coordinates. Defaults to 0.").integer("y", "Origin Y for relative (~) coordinates. Defaults to 0.").integer("z", "Origin Z for relative (~) coordinates. Defaults to 0.")
				.bool("doBlockUpdates", "Let neighbouring blocks react (fences connect, water flows). Defaults to true.")
				.bool("spawnDrops", "Drop items from blocks destroyed by the placement. Defaults to false.")
				.bool("withinBuildArea", "Refuse to place blocks outside the build area. Defaults to false.")
				.dimension()
				.required("blocks")
				.build(),
			false, true,
			arguments -> new EndpointCall("PUT", "/blocks",
				query(arguments, "x", "y", "z", "doBlockUpdates", "spawnDrops", "withinBuildArea", "dimension"),
				requireArray(arguments, "blocks").toString())
		));

		TOOLS.add(new Tool(
			"run_commands", "Run commands",
			"Run Minecraft commands (without the leading slash) with full permissions, e.g. \"fill 0 64 0 10 64 10 minecraft:stone\" or \"time set day\". Returns a status and output per command.",
			new SchemaBuilder()
				.stringArray("commands", "Commands to run, in order.")
				.integer("x", "X position commands run from, for ~ coordinates. Defaults to 0.").integer("y", "Y position commands run from. Defaults to 0.").integer("z", "Z position commands run from. Defaults to 0.")
				.dimension()
				.required("commands")
				.build(),
			false, true,
			arguments -> {
				StringJoiner commands = new StringJoiner("\n");
				for (JsonElement command : requireArray(arguments, "commands")) {
					commands.add(command.getAsString());
				}
				return new EndpointCall("POST", "/commands", query(arguments, "x", "y", "z", "dimension"), commands.toString());
			}
		));

		TOOLS.add(new Tool(
			"get_heightmap", "Get heightmap",
			"Get the height of the highest block per column in an area, as a 2D array indexed [x offset][z offset]. At most " + MAX_HEIGHTMAP_COLUMNS + " columns per call.",
			new SchemaBuilder()
				.integer("x", "X coordinate of the area's corner.").integer("z", "Z coordinate of the area's corner.")
				.integer("dx", "Size along X. Defaults to 1.").integer("dz", "Size along Z. Defaults to 1.")
				.enumeration("type", "Heightmap preset. Defaults to WORLD_SURFACE. Ignored if blocks is set.",
					"WORLD_SURFACE", "OCEAN_FLOOR", "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES", "MOTION_BLOCKING_NO_PLANTS", "OCEAN_FLOOR_NO_PLANTS")
				.string("blocks", "Comma-separated block IDs or tags to see through, e.g. \"#minecraft:logs,minecraft:air\". Overrides type.")
				.string("yBounds", "Y range to measure within, e.g. \"..100\" or \"0..200\". Only used with blocks.")
				.bool("withinBuildArea", "Skip columns outside the build area. Defaults to false.")
				.dimension()
				.required("x", "z")
				.build(),
			true, false,
			arguments -> {
				long columns = Math.abs((long) optionalInt(arguments, "dx", 1)) * Math.abs((long) optionalInt(arguments, "dz", 1));
				if (columns > MAX_HEIGHTMAP_COLUMNS) {
					throw new ToolArgumentException("Area of " + columns + " columns is too large; at most " + MAX_HEIGHTMAP_COLUMNS + " per call. Split it into smaller areas.");
				}
				return new EndpointCall("GET", "/heightmap",
					query(arguments, "x", "z", "dx", "dz", "type", "blocks", "yBounds", "withinBuildArea", "dimension"), null);
			}
		));

		TOOLS.add(new Tool(
			"get_biomes", "Get biomes",
			"Read the biome at each position in a box starting at x/y/z and spanning dx/dy/dz. At most " + MAX_BLOCKS_PER_READ + " positions per call.",
			new SchemaBuilder()
				.integer("x", "X coordinate of the box's corner.").integer("y", "Y coordinate of the box's corner.").integer("z", "Z coordinate of the box's corner.")
				.integer("dx", "Size along X. Defaults to 1.").integer("dy", "Size along Y. Defaults to 1.").integer("dz", "Size along Z. Defaults to 1.")
				.bool("withinBuildArea", "Skip positions outside the build area. Defaults to false.")
				.dimension()
				.required("x", "y", "z")
				.build(),
			true, false,
			arguments -> {
				requireVolumeAtMost(arguments, MAX_BLOCKS_PER_READ, "positions");
				return new EndpointCall("GET", "/biomes", query(arguments, "x", "y", "z", "dx", "dy", "dz", "withinBuildArea", "dimension"), null);
			}
		));

		TOOLS.add(new Tool(
			"get_entities", "Get entities",
			"List entities (mobs, items, villagers, etc.) matching a target selector, e.g. \"@e[type=minecraft:villager,distance=..64]\".",
			new SchemaBuilder()
				.string("selector", "Target selector for entities. Always narrow it, e.g. with x/y/z/distance or dx/dy/dz.")
				.bool("includeData", "Include full entity NBT data. Defaults to false.")
				.dimension()
				.required("selector")
				.build(),
			true, false,
			arguments -> new EndpointCall("GET", "/entities", query(arguments, "selector", "includeData", "dimension"), null)
		));

		TOOLS.add(new Tool(
			"spawn_entities", "Spawn entities",
			"Spawn entities. Each has an id, a position (absolute or \"~\" relative to x/y/z) and optional SNBT data. Returns the new entities' UUIDs.",
			new SchemaBuilder()
				.objectArray("entities", "Entities to spawn.", new SchemaBuilder()
					.string("id", "Namespaced entity ID, e.g. \"minecraft:villager\".")
					.coordinate("x").coordinate("y").coordinate("z")
					.string("data", "Entity data as SNBT, e.g. \"{NoAI:1b}\".")
					.required("id")
					.build())
				.integer("x", "Origin X for relative (~) coordinates. Defaults to 0.").integer("y", "Origin Y for relative (~) coordinates. Defaults to 0.").integer("z", "Origin Z for relative (~) coordinates. Defaults to 0.")
				.dimension()
				.required("entities")
				.build(),
			false, false,
			arguments -> new EndpointCall("PUT", "/entities", query(arguments, "x", "y", "z", "dimension"), requireArray(arguments, "entities").toString())
		));

		TOOLS.add(new Tool(
			"edit_entities", "Edit entities",
			"Change data of existing entities by UUID (from get_entities). Data is SNBT merged into the entity.",
			new SchemaBuilder()
				.objectArray("patches", "Edits to apply.", new SchemaBuilder()
					.string("uuid", "UUID of the entity.")
					.string("data", "SNBT to merge into the entity, e.g. \"{CustomName:'\\\"Bob\\\"'}\".")
					.required("uuid", "data")
					.build())
				.dimension()
				.required("patches")
				.build(),
			false, true,
			arguments -> new EndpointCall("PATCH", "/entities", query(arguments, "dimension"), requireArray(arguments, "patches").toString())
		));

		TOOLS.add(new Tool(
			"remove_entities", "Remove entities",
			"Remove entities by UUID (from get_entities).",
			new SchemaBuilder()
				.stringArray("uuids", "UUIDs of the entities to remove.")
				.dimension()
				.required("uuids")
				.build(),
			false, true,
			arguments -> new EndpointCall("DELETE", "/entities", query(arguments, "dimension"), requireArray(arguments, "uuids").toString())
		));
	}

	private McpTools() {}

	static JsonArray listToolsJson() {
		JsonArray tools = new JsonArray();
		TOOLS.forEach(tool -> tools.add(tool.toJson()));
		return tools;
	}

	static boolean hasTool(String name) {
		return TOOLS.stream().anyMatch(tool -> tool.name().equals(name));
	}

	/**
	 * Run a tool and build its {@code CallToolResult} (without protocol-version-specific fields).
	 */
	static JsonObject callTool(MinecraftServer mcServer, String name, JsonObject arguments) {
		Tool tool = TOOLS.stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElseThrow();
		EndpointCall call;
		try {
			call = tool.callBuilder().build(arguments == null ? new JsonObject() : arguments);
		} catch (ToolArgumentException e) {
			return toolResult(e.getMessage(), true);
		} catch (RuntimeException e) {
			return toolResult("Invalid arguments for " + name + ": " + e.getMessage(), true);
		}

		EndpointDispatcher.DispatchResult result = EndpointDispatcher.dispatch(
			mcServer,
			call.method(),
			call.path(),
			toRawQuery(call.query()),
			Map.of("Accept", "application/json"),
			call.body() == null ? null : call.body().getBytes(StandardCharsets.UTF_8)
		);
		boolean isError = result.statusCode() >= 400;
		String text = result.isText() ? result.bodyAsString() : "(binary response of " + result.responseBody().length + " bytes)";
		return toolResult(text, isError);
	}

	private static JsonObject toolResult(String text, boolean isError) {
		JsonObject textContent = new JsonObject();
		textContent.addProperty("type", "text");
		textContent.addProperty("text", text);
		JsonArray content = new JsonArray();
		content.add(textContent);
		JsonObject result = new JsonObject();
		result.add("content", content);
		result.addProperty("isError", isError);
		return result;
	}

	private static Map<String, String> query(JsonObject arguments, String... keys) {
		Map<String, String> query = new LinkedHashMap<>();
		for (String key : keys) {
			JsonElement value = arguments.get(key);
			if (value != null && !value.isJsonNull()) {
				query.put(key, value.isJsonPrimitive() ? value.getAsString() : value.toString());
			}
		}
		return query;
	}

	private static String toRawQuery(Map<String, String> query) {
		StringJoiner joiner = new StringJoiner("&");
		query.forEach((key, value) -> joiner.add(
			URLEncoder.encode(key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)
		));
		return joiner.toString();
	}

	private static JsonArray requireArray(JsonObject arguments, String key) {
		JsonElement value = arguments.get(key);
		if (value == null || !value.isJsonArray()) {
			throw new ToolArgumentException("\"" + key + "\" is required and must be an array.");
		}
		return value.getAsJsonArray();
	}

	private static int optionalInt(JsonObject arguments, String key, int defaultValue) {
		JsonElement value = arguments.get(key);
		if (value == null || value.isJsonNull()) {
			return defaultValue;
		}
		try {
			return value.getAsInt();
		} catch (RuntimeException e) {
			throw new ToolArgumentException("\"" + key + "\" must be an integer.");
		}
	}

	private static void requireVolumeAtMost(JsonObject arguments, int maximum, String unitName) {
		long volume = Math.abs((long) optionalInt(arguments, "dx", 1)) *
			Math.abs((long) optionalInt(arguments, "dy", 1)) *
			Math.abs((long) optionalInt(arguments, "dz", 1));
		if (volume > maximum) {
			throw new ToolArgumentException("Box of " + volume + " " + unitName + " is too large; at most " + maximum + " per call. Split it into smaller boxes, or use get_heightmap to find the surface.");
		}
	}

	/** Small builder for the JSON Schemas of tool inputs. */
	private static final class SchemaBuilder {
		private final JsonObject properties = new JsonObject();
		private final JsonArray required = new JsonArray();

		private SchemaBuilder property(String name, String type, String description) {
			JsonObject property = new JsonObject();
			property.addProperty("type", type);
			property.addProperty("description", description);
			properties.add(name, property);
			return this;
		}

		SchemaBuilder integer(String name, String description) {
			return property(name, "integer", description);
		}

		SchemaBuilder bool(String name, String description) {
			return property(name, "boolean", description);
		}

		SchemaBuilder string(String name, String description) {
			return property(name, "string", description);
		}

		SchemaBuilder object(String name, String description) {
			return property(name, "object", description);
		}

		SchemaBuilder coordinate(String axis) {
			JsonObject property = new JsonObject();
			JsonArray types = new JsonArray();
			types.add("integer");
			types.add("string");
			property.add("type", types);
			property.addProperty("description", axis.toUpperCase() + " position: an absolute integer, or a relative string like \"~3\". Defaults to the request's " + axis + ".");
			properties.add(axis, property);
			return this;
		}

		SchemaBuilder enumeration(String name, String description, String... values) {
			property(name, "string", description);
			JsonArray enumValues = new JsonArray();
			for (String value : values) {
				enumValues.add(value);
			}
			properties.getAsJsonObject(name).add("enum", enumValues);
			return this;
		}

		SchemaBuilder dimension() {
			return enumeration("dimension", "Dimension. Defaults to overworld.", "overworld", "the_nether", "the_end");
		}

		SchemaBuilder stringArray(String name, String description) {
			JsonObject items = new JsonObject();
			items.addProperty("type", "string");
			return array(name, description, items);
		}

		SchemaBuilder objectArray(String name, String description, JsonObject itemSchema) {
			return array(name, description, itemSchema);
		}

		private SchemaBuilder array(String name, String description, JsonObject items) {
			JsonObject property = new JsonObject();
			property.addProperty("type", "array");
			property.addProperty("description", description);
			property.add("items", items);
			properties.add(name, property);
			return this;
		}

		SchemaBuilder required(String... names) {
			for (String name : names) {
				required.add(name);
			}
			return this;
		}

		JsonObject build() {
			JsonObject schema = new JsonObject();
			schema.addProperty("type", "object");
			schema.add("properties", properties);
			if (!required.isEmpty()) {
				schema.add("required", required);
			}
			return schema;
		}
	}
}
