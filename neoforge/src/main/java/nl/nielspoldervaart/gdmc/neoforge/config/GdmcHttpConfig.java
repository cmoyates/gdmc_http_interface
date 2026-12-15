package nl.nielspoldervaart.gdmc.neoforge.config;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class GdmcHttpConfig {

	private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();
	public static final ModConfigSpec SPEC;

	public static final ModConfigSpec.ConfigValue<Integer> HTTP_INTERFACE_PORT;
	public static final ModConfigSpec.ConfigValue<String> HTTP_INTERFACE_HOST;
	public static final ModConfigSpec.ConfigValue<Boolean> WEBSOCKET_ENABLED;
	public static final ModConfigSpec.ConfigValue<Integer> WEBSOCKET_PORT;
	public static final ModConfigSpec.ConfigValue<Boolean> MCP_ENABLED;

	static {
		BUILDER.push("Config for GDMC HTTP Interface");

		HTTP_INTERFACE_PORT = BUILDER.comment("Port number for HTTP interface").defineInRange("gdmc http port", 9000, 0, 65535);
		HTTP_INTERFACE_HOST = BUILDER.comment("Host address for HTTP interface").define("gdmc http host", "localhost");
		WEBSOCKET_ENABLED = BUILDER.comment("Enable the WebSocket interface").define("gdmc websocket enabled", true);
		WEBSOCKET_PORT = BUILDER.comment("Port number for WebSocket interface").defineInRange("gdmc websocket port", 9001, 0, 65535);
		MCP_ENABLED = BUILDER.comment("Enable the MCP (Model Context Protocol) endpoint at /mcp on the HTTP interface").define("gdmc mcp enabled", true);

		BUILDER.pop();

		SPEC = BUILDER.build();
	}
}
