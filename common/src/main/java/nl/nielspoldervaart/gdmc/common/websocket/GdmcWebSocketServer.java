package nl.nielspoldervaart.gdmc.common.websocket;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import net.minecraft.server.MinecraftServer;
import nl.nielspoldervaart.gdmc.common.bridge.EndpointDispatcher;
import nl.nielspoldervaart.gdmc.common.events.GdmcEvents;
import nl.nielspoldervaart.gdmc.common.utils.OriginPolicy;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * WebSocket server, running next to the HTTP server on its own port.
 * <p>
 * Clients send JSON text frames. A {@code request} message runs an HTTP endpoint (same paths, query parameters
 * and bodies as over HTTP) and is answered with a {@code response} message carrying the same {@code id}. A
 * {@code subscribe} message makes the server push {@code event} messages for game events. See docs/WebSocket.md.
 */
public final class GdmcWebSocketServer {

	private static final Logger LOGGER = LogManager.getLogger();

	private static final int MAX_MESSAGE_BYTES = 64 * 1024 * 1024;

	private static EventLoopGroup bossGroup;
	private static EventLoopGroup workerGroup;
	private static Channel serverChannel;
	private static ExecutorService requestExecutor;
	private static MinecraftServer mcServer;
	private static InetSocketAddress boundAddress;

	/** Event types each open connection is subscribed to. */
	private static final Map<Channel, Set<String>> subscriptionsByChannel = new ConcurrentHashMap<>();

	public static volatile boolean hasStarted = false;

	private GdmcWebSocketServer() {}

	public static int getCurrentPort() {
		return boundAddress == null ? -1 : boundAddress.getPort();
	}

	public static void startServer(MinecraftServer minecraftServer, String hostAddress, int portNumber) throws InterruptedException {
		stopServer();
		mcServer = minecraftServer;

		InetSocketAddress bindAddress = hostAddress == null || hostAddress.equals("localhost") ?
			new InetSocketAddress(portNumber) :
			new InetSocketAddress(hostAddress, portNumber);

		bossGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
		workerGroup = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
		requestExecutor = Executors.newSingleThreadExecutor(runnable -> {
			Thread thread = new Thread(runnable, "GDMC-WebSocket-Requests");
			thread.setDaemon(true);
			return thread;
		});

		try {
			serverChannel = new ServerBootstrap()
				.group(bossGroup, workerGroup)
				.channel(NioServerSocketChannel.class)
				.childHandler(new ChannelInitializer<SocketChannel>() {
					@Override
					protected void initChannel(SocketChannel channel) {
						channel.pipeline()
							.addLast(new HttpServerCodec())
							.addLast(new HttpObjectAggregator(65536))
							.addLast(new OriginCheckHandler())
							.addLast(new WebSocketServerProtocolHandler(
								WebSocketServerProtocolConfig.newBuilder()
									.websocketPath("/")
									.checkStartsWith(true)
									.maxFramePayloadLength(MAX_MESSAGE_BYTES)
									.build()
							))
							.addLast(new WebSocketFrameAggregator(MAX_MESSAGE_BYTES))
							.addLast(new FrameHandler());
					}
				})
				.bind(bindAddress)
				.sync()
				.channel();
		} catch (Exception e) {
			stopServer();
			throw e;
		}
		boundAddress = (InetSocketAddress) serverChannel.localAddress();
		hasStarted = true;
	}

	public static void stopServer() {
		hasStarted = false;
		subscriptionsByChannel.clear();
		GdmcEvents.reset();
		if (serverChannel != null) {
			serverChannel.close().awaitUninterruptibly(2, TimeUnit.SECONDS);
			serverChannel = null;
		}
		if (bossGroup != null) {
			bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(3, TimeUnit.SECONDS);
			bossGroup = null;
		}
		if (workerGroup != null) {
			workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(3, TimeUnit.SECONDS);
			workerGroup = null;
		}
		if (requestExecutor != null) {
			requestExecutor.shutdownNow();
			requestExecutor = null;
		}
		boundAddress = null;
	}

	public static boolean hasSubscribers(String eventType) {
		if (!hasStarted) {
			return false;
		}
		for (Set<String> subscribedEventTypes : subscriptionsByChannel.values()) {
			if (subscribedEventTypes.contains(eventType)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Send an event to every connection subscribed to {@code eventType}. Safe to call from any thread;
	 * writes happen asynchronously on the Netty event loop.
	 */
	public static void broadcastEvent(String eventType, JsonObject data) {
		JsonObject message = new JsonObject();
		message.addProperty("type", "event");
		message.addProperty("event", eventType);
		if (mcServer != null) {
			message.addProperty("tick", mcServer.getTickCount());
		}
		message.add("data", data);
		String messageText = message.toString();
		subscriptionsByChannel.forEach((channel, subscribedEventTypes) -> {
			if (subscribedEventTypes.contains(eventType) && channel.isActive()) {
				channel.writeAndFlush(new TextWebSocketFrame(messageText));
			}
		});
	}

	/**
	 * Rejects WebSocket handshakes from web pages not served by this machine, so a website open in the
	 * player's browser cannot drive the world (cross-site WebSocket hijacking).
	 */
	private static final class OriginCheckHandler extends ChannelInboundHandlerAdapter {
		@Override
		public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
			if (message instanceof FullHttpRequest request) {
				String origin = request.headers().get(HttpHeaderNames.ORIGIN);
				if (!OriginPolicy.isAllowed(origin)) {
					request.release();
					context.writeAndFlush(new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.FORBIDDEN))
						.addListener(ChannelFutureListener.CLOSE);
					return;
				}
			}
			super.channelRead(context, message);
		}
	}

	private static final class FrameHandler extends SimpleChannelInboundHandler<WebSocketFrame> {

		@Override
		public void userEventTriggered(ChannelHandlerContext context, Object event) throws Exception {
			if (event instanceof WebSocketServerProtocolHandler.HandshakeComplete) {
				subscriptionsByChannel.put(context.channel(), ConcurrentHashMap.newKeySet());
			}
			super.userEventTriggered(context, event);
		}

		@Override
		public void channelInactive(ChannelHandlerContext context) throws Exception {
			subscriptionsByChannel.remove(context.channel());
			super.channelInactive(context);
		}

		@Override
		public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
			LOGGER.warn("WebSocket connection error: {}", cause.getMessage());
			context.close();
		}

		@Override
		protected void channelRead0(ChannelHandlerContext context, WebSocketFrame frame) {
			Channel channel = context.channel();
			if (!(frame instanceof TextWebSocketFrame textFrame)) {
				send(channel, errorMessage(null, "Only text frames containing JSON are supported."));
				return;
			}

			JsonObject message;
			try {
				JsonElement parsed = JsonParser.parseString(textFrame.text());
				if (!parsed.isJsonObject()) {
					send(channel, errorMessage(null, "Message must be a JSON object."));
					return;
				}
				message = parsed.getAsJsonObject();
			} catch (JsonParseException e) {
				send(channel, errorMessage(null, "Malformed JSON: " + e.getMessage()));
				return;
			}

			JsonElement id = message.get("id");
			String messageType = message.has("type") ? message.get("type").getAsString() : "request";
			switch (messageType) {
				case "request" -> handleRequest(channel, id, message);
				case "subscribe" -> handleSubscribe(channel, id, message);
				case "unsubscribe" -> handleUnsubscribe(channel, id, message);
				case "ping" -> {
					JsonObject pong = new JsonObject();
					pong.addProperty("type", "pong");
					pong.add("id", id);
					send(channel, pong);
				}
				default -> send(channel, errorMessage(id,
					"Unknown message type \"" + messageType + "\". Use \"request\", \"subscribe\", \"unsubscribe\" or \"ping\"."));
			}
		}
	}

	private static void handleRequest(Channel channel, JsonElement id, JsonObject message) {
		if (!message.has("path")) {
			send(channel, errorMessage(id, "Request is missing \"path\", e.g. \"/blocks\"."));
			return;
		}
		String method = message.has("method") ? message.get("method").getAsString() : "GET";
		String path = message.get("path").getAsString();
		String rawQuery = toRawQueryString(message.get("query"));
		Map<String, String> headers = toHeaderMap(message.get("headers"));
		byte[] body;
		try {
			body = toBodyBytes(message.get("body"), message.has("bodyEncoding") ? message.get("bodyEncoding").getAsString() : null);
		} catch (IllegalArgumentException e) {
			send(channel, errorMessage(id, "Body is not valid base64: " + e.getMessage()));
			return;
		}

		ExecutorService executor = requestExecutor;
		if (executor == null) {
			return;
		}
		executor.execute(() -> {
			EndpointDispatcher.DispatchResult result = EndpointDispatcher.dispatch(mcServer, method, path, rawQuery, headers, body);
			JsonObject response = new JsonObject();
			response.addProperty("type", "response");
			response.add("id", id);
			response.addProperty("status", result.statusCode());
			response.addProperty("contentType", result.contentType());
			if (result.isJson()) {
				try {
					response.add("body", JsonParser.parseString(result.bodyAsString()));
				} catch (JsonParseException e) {
					response.addProperty("body", result.bodyAsString());
				}
			} else if (result.isText()) {
				response.addProperty("body", result.bodyAsString());
			} else {
				response.addProperty("bodyEncoding", "base64");
				response.addProperty("body", Base64.getEncoder().encodeToString(result.responseBody()));
			}
			send(channel, response);
		});
	}

	private static void handleSubscribe(Channel channel, JsonElement id, JsonObject message) {
		Set<String> subscribedEventTypes = subscriptionsByChannel.get(channel);
		if (subscribedEventTypes == null) {
			return;
		}
		Set<String> requestedEventTypes = readEventTypes(message.get("events"));
		if (requestedEventTypes == null) {
			send(channel, errorMessage(id,
				"\"events\" must be an array of event types. Valid event types: " + GdmcEvents.ALL_EVENT_TYPES + " or \"*\" for all."));
			return;
		}
		subscribedEventTypes.addAll(requestedEventTypes);
		send(channel, subscriptionMessage("subscribed", id, subscribedEventTypes));
	}

	private static void handleUnsubscribe(Channel channel, JsonElement id, JsonObject message) {
		Set<String> subscribedEventTypes = subscriptionsByChannel.get(channel);
		if (subscribedEventTypes == null) {
			return;
		}
		if (!message.has("events")) {
			subscribedEventTypes.clear();
		} else {
			Set<String> requestedEventTypes = readEventTypes(message.get("events"));
			if (requestedEventTypes == null) {
				send(channel, errorMessage(id,
					"\"events\" must be an array of event types. Valid event types: " + GdmcEvents.ALL_EVENT_TYPES + " or \"*\" for all."));
				return;
			}
			subscribedEventTypes.removeAll(requestedEventTypes);
		}
		send(channel, subscriptionMessage("unsubscribed", id, subscribedEventTypes));
	}

	/**
	 * @return the event types listed in {@code eventsElement}, or {@code null} if it is not an array of
	 * known event types. {@code "*"} expands to every event type.
	 */
	private static Set<String> readEventTypes(JsonElement eventsElement) {
		if (eventsElement == null || !eventsElement.isJsonArray()) {
			return null;
		}
		Set<String> eventTypes = new LinkedHashSet<>();
		for (JsonElement element : eventsElement.getAsJsonArray()) {
			if (!element.isJsonPrimitive()) {
				return null;
			}
			String eventType = element.getAsString();
			if (eventType.equals("*")) {
				eventTypes.addAll(GdmcEvents.ALL_EVENT_TYPES);
			} else if (GdmcEvents.ALL_EVENT_TYPES.contains(eventType)) {
				eventTypes.add(eventType);
			} else {
				return null;
			}
		}
		return eventTypes;
	}

	private static JsonObject subscriptionMessage(String messageType, JsonElement id, Set<String> subscribedEventTypes) {
		JsonObject reply = new JsonObject();
		reply.addProperty("type", messageType);
		reply.add("id", id);
		JsonArray events = new JsonArray();
		GdmcEvents.ALL_EVENT_TYPES.stream().filter(subscribedEventTypes::contains).forEach(events::add);
		reply.add("events", events);
		return reply;
	}

	private static String toRawQueryString(JsonElement queryElement) {
		if (queryElement == null || queryElement.isJsonNull()) {
			return null;
		}
		if (queryElement.isJsonPrimitive()) {
			String query = queryElement.getAsString();
			return query.startsWith("?") ? query.substring(1) : query;
		}
		if (!queryElement.isJsonObject()) {
			return null;
		}
		StringJoiner joiner = new StringJoiner("&");
		for (Map.Entry<String, JsonElement> entry : queryElement.getAsJsonObject().entrySet()) {
			if (entry.getValue().isJsonNull()) {
				continue;
			}
			String value = entry.getValue().isJsonPrimitive() ? entry.getValue().getAsString() : entry.getValue().toString();
			joiner.add(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8));
		}
		return joiner.toString();
	}

	private static Map<String, String> toHeaderMap(JsonElement headersElement) {
		Map<String, String> headers = new HashMap<>();
		if (headersElement != null && headersElement.isJsonObject()) {
			for (Map.Entry<String, JsonElement> entry : headersElement.getAsJsonObject().entrySet()) {
				if (entry.getValue().isJsonPrimitive()) {
					headers.put(entry.getKey(), entry.getValue().getAsString());
				}
			}
		}
		return headers;
	}

	/**
	 * @param bodyEncoding {@code "base64"} for binary bodies such as NBT files, otherwise {@code null}
	 */
	private static byte[] toBodyBytes(JsonElement bodyElement, String bodyEncoding) {
		if (bodyElement == null || bodyElement.isJsonNull()) {
			return null;
		}
		if ("base64".equals(bodyEncoding)) {
			return Base64.getDecoder().decode(bodyElement.getAsString());
		}
		String bodyText = bodyElement.isJsonPrimitive() && bodyElement.getAsJsonPrimitive().isString() ?
			bodyElement.getAsString() :
			bodyElement.toString();
		return bodyText.getBytes(StandardCharsets.UTF_8);
	}

	private static JsonObject errorMessage(JsonElement id, String errorText) {
		JsonObject error = new JsonObject();
		error.addProperty("type", "error");
		error.add("id", id);
		error.addProperty("message", errorText);
		return error;
	}

	private static void send(Channel channel, JsonObject message) {
		if (channel.isActive()) {
			channel.writeAndFlush(new TextWebSocketFrame(message.toString()));
		}
	}
}
