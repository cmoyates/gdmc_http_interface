package nl.nielspoldervaart.gdmc.common.bridge;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.Headers;
import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Runs endpoint handlers outside the HTTP server, for the WebSocket and MCP transports.
 * <p>
 * All handler executions (HTTP, WebSocket and MCP) share {@link #HANDLER_LOCK}. Before these transports
 * existed, the JDK HTTP server's default executor ran every request one at a time, and the handlers were
 * written with that guarantee in mind. The lock keeps it.
 */
public final class EndpointDispatcher {

	private static final Logger LOGGER = LogManager.getLogger();

	public static final ReentrantLock HANDLER_LOCK = new ReentrantLock(true);

	public record DispatchResult(int statusCode, Headers responseHeaders, byte[] responseBody) {

		public String contentType() {
			String contentType = responseHeaders.getFirst("Content-Type");
			return contentType == null ? "" : contentType;
		}

		public boolean isJson() {
			return contentType().startsWith("application/json");
		}

		public boolean isText() {
			return isJson() || contentType().startsWith("text/");
		}

		public String bodyAsString() {
			return new String(responseBody, StandardCharsets.UTF_8);
		}
	}

	@FunctionalInterface
	public interface HandlerTask {
		void run() throws Exception;
	}

	private EndpointDispatcher() {}

	/**
	 * Run {@code task} while holding {@link #HANDLER_LOCK}.
	 */
	public static void runExclusively(HandlerTask task) throws Exception {
		HANDLER_LOCK.lock();
		try {
			task.run();
		} finally {
			HANDLER_LOCK.unlock();
		}
	}

	/**
	 * Execute one request against the endpoint handlers, exactly as if it came in over HTTP.
	 *
	 * @param mcServer        Minecraft server the handlers act on
	 * @param method          HTTP method, e.g. {@code GET}
	 * @param path            endpoint path, e.g. {@code /blocks}
	 * @param rawQueryString  URL-encoded query string without the leading {@code ?}, or {@code null}
	 * @param requestHeaders  request headers (e.g. {@code Accept: text/plain}), or {@code null}
	 * @param requestBody     request body bytes, or {@code null}
	 */
	public static DispatchResult dispatch(
		MinecraftServer mcServer,
		String method,
		String path,
		String rawQueryString,
		Map<String, String> requestHeaders,
		byte[] requestBody
	) {
		if (path == null || !path.startsWith("/")) {
			return errorResult(400, "Path must start with \"/\", e.g. \"/blocks\".");
		}
		EndpointRegistry.Endpoint endpoint = EndpointRegistry.findEndpoint(path);

		URI requestUri;
		try {
			requestUri = new URI(path + (rawQueryString == null || rawQueryString.isEmpty() ? "" : "?" + rawQueryString));
		} catch (URISyntaxException e) {
			return errorResult(400, "Invalid path or query: " + e.getMessage());
		}

		Headers headers = new Headers();
		if (requestHeaders != null) {
			requestHeaders.forEach(headers::set);
		}

		InProcessHttpExchange exchange = new InProcessHttpExchange(method, requestUri, headers, requestBody);
		try {
			runExclusively(() -> endpoint.handlerFactory().apply(mcServer).handle(exchange));
		} catch (Exception e) {
			// HandlerBase.handle() has already written a 500 response with the stack trace before rethrowing.
			LOGGER.debug("Endpoint handler for {} threw", path, e);
		}

		int statusCode = exchange.getResponseCode();
		if (statusCode == -1) {
			return errorResult(500, "Endpoint handler did not produce a response.");
		}
		return new DispatchResult(statusCode, exchange.getResponseHeaders(), exchange.getCapturedResponseBody());
	}

	private static DispatchResult errorResult(int statusCode, String message) {
		Headers headers = new Headers();
		headers.set("Content-Type", "application/json; charset=UTF-8");
		JsonObject json = new JsonObject();
		json.addProperty("status", statusCode);
		json.addProperty("message", message);
		return new DispatchResult(statusCode, headers, json.toString().getBytes(StandardCharsets.UTF_8));
	}
}
