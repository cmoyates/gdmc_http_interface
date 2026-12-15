package nl.nielspoldervaart.gdmc.common.bridge;

import net.minecraft.server.MinecraftServer;
import nl.nielspoldervaart.gdmc.common.handlers.*;

import java.util.List;
import java.util.function.Function;

/**
 * Single list of the HTTP endpoints, shared by the HTTP server, the WebSocket server and the MCP server.
 * <p>
 * Endpoint handlers keep per-request state in instance fields, so every request gets a fresh handler
 * instance from its factory.
 */
public final class EndpointRegistry {

	public record Endpoint(String pathPrefix, Function<MinecraftServer, HandlerBase> handlerFactory) {}

	/**
	 * Ordered from most to least specific. Paths are matched by prefix like {@code com.sun.net.httpserver}
	 * contexts are ({@code /commands} matches {@code /command}), with {@code /} as the catch-all.
	 */
	public static final List<Endpoint> ENDPOINTS = List.of(
		new Endpoint("/command", CommandHandler::new),
		new Endpoint("/chunks", ChunksHandler::new),
		new Endpoint("/blocks", BlocksHandler::new),
		new Endpoint("/buildarea", BuildAreaHandler::new),
		new Endpoint("/version", MinecraftVersionHandler::new),
		new Endpoint("/biomes", BiomesHandler::new),
		new Endpoint("/structure", StructureHandler::new),
		new Endpoint("/entities", EntitiesHandler::new),
		new Endpoint("/players", PlayersHandler::new),
		new Endpoint("/heightmap", HeightmapHandler::new),
		new Endpoint("/", InterfaceInfoHandler::new)
	);

	private EndpointRegistry() {}

	/**
	 * @return the endpoint whose path prefix is the longest match for {@code path}.
	 */
	public static Endpoint findEndpoint(String path) {
		Endpoint bestMatch = null;
		for (Endpoint endpoint : ENDPOINTS) {
			if (path.startsWith(endpoint.pathPrefix()) &&
				(bestMatch == null || endpoint.pathPrefix().length() > bestMatch.pathPrefix().length())) {
				bestMatch = endpoint;
			}
		}
		return bestMatch;
	}
}
