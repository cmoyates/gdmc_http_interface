package nl.nielspoldervaart.gdmc.common.events;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import nl.nielspoldervaart.gdmc.common.websocket.GdmcWebSocketServer;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Game events pushed to subscribed WebSocket clients.
 * <p>
 * The mod loader modules (Fabric, NeoForge) call the {@code on*} methods from their own event hooks.
 * Those hooks run on the server thread; this class only builds a small JSON object and hands it to the
 * WebSocket server, which writes it asynchronously. Nothing is built when no client is subscribed.
 */
public final class GdmcEvents {

	public static final String CHAT = "chat";
	public static final String PLAYER_JOIN = "player_join";
	public static final String PLAYER_LEAVE = "player_leave";
	public static final String PLAYER_MOVE = "player_move";
	public static final String BLOCK_BREAK = "block_break";
	public static final String BLOCK_PLACE = "block_place";

	public static final List<String> ALL_EVENT_TYPES = List.of(
		CHAT, PLAYER_JOIN, PLAYER_LEAVE, PLAYER_MOVE, BLOCK_BREAK, BLOCK_PLACE
	);

	/** Player positions are compared every this many ticks (4 times per second). */
	private static final int PLAYER_MOVE_POLL_INTERVAL_TICKS = 5;

	/** Last reported position per player. Only touched on the server thread. */
	private static final Map<UUID, PlayerPose> lastPlayerPoses = new HashMap<>();

	private record PlayerPose(String dimension, double x, double y, double z, float yaw, float pitch) {
		boolean differsFrom(PlayerPose other) {
			return other == null ||
				!dimension.equals(other.dimension) ||
				Math.abs(x - other.x) > 0.01 ||
				Math.abs(y - other.y) > 0.01 ||
				Math.abs(z - other.z) > 0.01 ||
				Math.abs(yaw - other.yaw) > 0.5 ||
				Math.abs(pitch - other.pitch) > 0.5;
		}
	}

	private GdmcEvents() {}

	public static void onChatMessage(ServerPlayer player, String message) {
		if (!GdmcWebSocketServer.hasSubscribers(CHAT)) {
			return;
		}
		JsonObject data = playerJson(player);
		data.addProperty("message", message);
		GdmcWebSocketServer.broadcastEvent(CHAT, data);
	}

	public static void onPlayerJoin(ServerPlayer player) {
		if (!GdmcWebSocketServer.hasSubscribers(PLAYER_JOIN)) {
			return;
		}
		JsonObject data = playerJson(player);
		addPose(data, poseOf(player));
		GdmcWebSocketServer.broadcastEvent(PLAYER_JOIN, data);
	}

	public static void onPlayerLeave(ServerPlayer player) {
		lastPlayerPoses.remove(player.getUUID());
		if (!GdmcWebSocketServer.hasSubscribers(PLAYER_LEAVE)) {
			return;
		}
		GdmcWebSocketServer.broadcastEvent(PLAYER_LEAVE, playerJson(player));
	}

	/**
	 * @param player player who broke the block, or {@code null} if unknown
	 */
	public static void onBlockBreak(Level level, @Nullable Entity player, BlockPos pos, BlockState brokenState) {
		if (level.isClientSide() || !GdmcWebSocketServer.hasSubscribers(BLOCK_BREAK)) {
			return;
		}
		GdmcWebSocketServer.broadcastEvent(BLOCK_BREAK, blockChangeJson(level, player, pos, brokenState));
	}

	/**
	 * @param placer entity that placed the block, or {@code null} if unknown
	 */
	public static void onBlockPlace(Level level, @Nullable Entity placer, BlockPos pos, BlockState placedState) {
		if (level.isClientSide() || !GdmcWebSocketServer.hasSubscribers(BLOCK_PLACE)) {
			return;
		}
		GdmcWebSocketServer.broadcastEvent(BLOCK_PLACE, blockChangeJson(level, placer, pos, placedState));
	}

	/**
	 * Call at the end of every server tick. Emits {@link #PLAYER_MOVE} for players whose position or
	 * view direction changed since the last check.
	 */
	public static void onServerTick(MinecraftServer server) {
		if (server.getTickCount() % PLAYER_MOVE_POLL_INTERVAL_TICKS != 0) {
			return;
		}
		if (!GdmcWebSocketServer.hasSubscribers(PLAYER_MOVE)) {
			// Forget stale poses so the first poll after someone subscribes reports every player.
			lastPlayerPoses.clear();
			return;
		}
		Set<UUID> onlinePlayers = new HashSet<>();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			onlinePlayers.add(player.getUUID());
			PlayerPose currentPose = poseOf(player);
			if (currentPose.differsFrom(lastPlayerPoses.get(player.getUUID()))) {
				lastPlayerPoses.put(player.getUUID(), currentPose);
				JsonObject data = playerJson(player);
				addPose(data, currentPose);
				GdmcWebSocketServer.broadcastEvent(PLAYER_MOVE, data);
			}
		}
		lastPlayerPoses.keySet().retainAll(onlinePlayers);
	}

	public static void reset() {
		lastPlayerPoses.clear();
	}

	private static PlayerPose poseOf(ServerPlayer player) {
		return new PlayerPose(
			player.level().dimension().identifier().toString(),
			player.getX(), player.getY(), player.getZ(),
			player.getYRot(), player.getXRot()
		);
	}

	private static JsonObject playerJson(ServerPlayer player) {
		JsonObject json = new JsonObject();
		json.addProperty("name", player.getName().getString());
		json.addProperty("uuid", player.getUUID().toString());
		return json;
	}

	private static void addPose(JsonObject json, PlayerPose pose) {
		json.addProperty("dimension", pose.dimension());
		json.addProperty("x", pose.x());
		json.addProperty("y", pose.y());
		json.addProperty("z", pose.z());
		json.addProperty("yaw", pose.yaw());
		json.addProperty("pitch", pose.pitch());
	}

	private static JsonObject blockChangeJson(Level level, @Nullable Entity actor, BlockPos pos, BlockState blockState) {
		JsonObject json = new JsonObject();
		json.addProperty("dimension", level.dimension().identifier().toString());
		json.addProperty("x", pos.getX());
		json.addProperty("y", pos.getY());
		json.addProperty("z", pos.getZ());
		json.addProperty("id", BuiltInRegistries.BLOCK.getKey(blockState.getBlock()).toString());
		JsonObject stateJson = new JsonObject();
		for (Property<?> property : blockState.getProperties()) {
			stateJson.addProperty(property.getName(), propertyValueName(blockState, property));
		}
		json.add("state", stateJson);
		if (actor instanceof ServerPlayer player) {
			json.add("player", playerJson(player));
		}
		return json;
	}

	private static <T extends Comparable<T>> String propertyValueName(BlockState blockState, Property<T> property) {
		return property.getName(blockState.getValue(property));
	}
}
