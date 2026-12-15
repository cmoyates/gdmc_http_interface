package nl.nielspoldervaart.gdmc.fabric.config;

import java.io.BufferedWriter;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

import com.google.gson.JsonElement;
import com.google.gson.JsonIOException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import nl.nielspoldervaart.gdmc.fabric.GdmcHttpMod;

public class GdmcHttpConfig {

	public static final int DEFAULT_HTTP_INTERFACE_PORT = 9000;
	public static final int DEFAULT_WEBSOCKET_PORT = 9001;

	public static int HTTP_INTERFACE_PORT = DEFAULT_HTTP_INTERFACE_PORT;
	public static String HTTP_INTERFACE_HOST = "localhost";
	public static boolean WEBSOCKET_ENABLED = true;
	public static int WEBSOCKET_PORT = DEFAULT_WEBSOCKET_PORT;
	public static boolean MCP_ENABLED = true;

	public static void loadConfig(String filePath) {
		try {
			JsonElement json = JsonParser.parseReader(new FileReader(filePath));
			if (json.isJsonObject()) {
				JsonObject object = (JsonObject) json;
				HTTP_INTERFACE_PORT = object.has("http_port") ?
					object.get("http_port").getAsInt() : DEFAULT_HTTP_INTERFACE_PORT;
				HTTP_INTERFACE_HOST = object.has("http_host") ?
					object.get("http_host").getAsString() : "localhost";
				WEBSOCKET_ENABLED = !object.has("websocket_enabled") || object.get("websocket_enabled").getAsBoolean();
				WEBSOCKET_PORT = object.has("websocket_port") ?
					object.get("websocket_port").getAsInt() : DEFAULT_WEBSOCKET_PORT;
				MCP_ENABLED = !object.has("mcp_enabled") || object.get("mcp_enabled").getAsBoolean();
			}
		} catch (JsonIOException | JsonSyntaxException | FileNotFoundException | IllegalStateException | UnsupportedOperationException ignored) {}
	}

	public static void saveConfig(String filePath) {
		JsonObject json = new JsonObject();
		json.addProperty("http_port", HTTP_INTERFACE_PORT);
		json.addProperty("http_host", HTTP_INTERFACE_HOST);
		json.addProperty("websocket_enabled", WEBSOCKET_ENABLED);
		json.addProperty("websocket_port", WEBSOCKET_PORT);
		json.addProperty("mcp_enabled", MCP_ENABLED);
		try {
			BufferedWriter bufferedWriter = new BufferedWriter(new FileWriter(filePath));
			bufferedWriter.write(json.toString());
			bufferedWriter.close();
		} catch (IOException e) {
			GdmcHttpMod.LOGGER.error("Failed to save config file: {}", e.getMessage());
		}
	}

}
