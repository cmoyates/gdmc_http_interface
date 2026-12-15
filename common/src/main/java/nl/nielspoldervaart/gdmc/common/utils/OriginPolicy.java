package nl.nielspoldervaart.gdmc.common.utils;

import java.net.URI;
import java.util.Set;

/**
 * Origin checks for the WebSocket and MCP transports. Browsers send an Origin header on WebSocket handshakes and
 * cross-site requests; only pages served from this machine are allowed. This blocks cross-site WebSocket
 * hijacking and DNS rebinding. Clients that send no Origin header (scripts, agents) are always allowed.
 */
public final class OriginPolicy {

	private static final Set<String> LOCAL_ORIGIN_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

	private OriginPolicy() {}

	/**
	 * @param origin value of the Origin header, or {@code null} if absent
	 */
	public static boolean isAllowed(String origin) {
		return origin == null || isLocalOrigin(origin);
	}

	public static boolean isLocalOrigin(String origin) {
		try {
			String host = URI.create(origin).getHost();
			return host != null && LOCAL_ORIGIN_HOSTS.contains(host.toLowerCase());
		} catch (IllegalArgumentException e) {
			return false;
		}
	}
}
