package nl.nielspoldervaart.gdmc.fabric;

import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.ArgumentTypeRegistry;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStarting;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStopping;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.Join;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.synchronization.SingletonArgumentInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import nl.nielspoldervaart.gdmc.common.commands.GetHttpInterfacePort;
import nl.nielspoldervaart.gdmc.common.commands.BuildAreaCommand;
import nl.nielspoldervaart.gdmc.common.events.GdmcEvents;
import nl.nielspoldervaart.gdmc.common.utils.BuildArea;
import nl.nielspoldervaart.gdmc.common.utils.Feedback;
import nl.nielspoldervaart.gdmc.common.utils.ModVersionRecord;
import nl.nielspoldervaart.gdmc.common.utils.SavedBuildAreaNameArgument;
import nl.nielspoldervaart.gdmc.fabric.commands.SetHttpInterfacePort;
import nl.nielspoldervaart.gdmc.fabric.config.GdmcHttpConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;

public class GdmcHttpMod implements ModInitializer, ServerStarting, ServerStopping, Join {

	public static final String MODID = "gdmc_http_interface";

	public static String MOD_VERSION;

	// Directly reference a log4j logger.
	public static final Logger LOGGER = LogManager.getLogger(MODID);
	private static String configFilePath;

	@Override
	public void onInitialize() {
		FabricLoader loader = FabricLoader.getInstance();
		ModContainer modData = loader.getModContainer(MODID).get();

		MOD_VERSION = modData.getMetadata().getVersion().getFriendlyString();
		ModVersionRecord.setModVersion(MOD_VERSION);
		configFilePath = loader.getConfigDir() + "/" + MODID + ".json";

		ServerLifecycleEvents.SERVER_STARTING.register(this);
		ServerLifecycleEvents.SERVER_STOPPING.register(this);
		ServerPlayConnectionEvents.JOIN.register(this);
		registerGameEventHooks();

		ArgumentTypeRegistry.registerArgumentType(
			Identifier.fromNamespaceAndPath(MODID, "saved_build_area_name_argument"),
			SavedBuildAreaNameArgument.class,
			SingletonArgumentInfo.contextFree(SavedBuildAreaNameArgument::new)
		);
	}

	@Override
	public void onServerStarting(MinecraftServer minecraftServer) {
		// do something when the server starts
		LOGGER.info("Server starting");

		GdmcHttpConfig.loadConfig(configFilePath);
		registerCommands(minecraftServer);

		try {
			FabricGdmcHttpServer.startServer(minecraftServer);
			minecraftServer.sendSystemMessage(successMessage());
		} catch (IOException e) {
			LOGGER.error("Unable to start server!", e);
			minecraftServer.sendSystemMessage(failureMessage());
		}
	}

	@Override
	public void onServerStopping(MinecraftServer server) {
		LOGGER.info("Server stopping");
		FabricGdmcHttpServer.stopServer();
		GdmcHttpConfig.saveConfig(configFilePath);
	}

	@Override
	public void onPlayReady(ServerGamePacketListenerImpl handler, PacketSender sender, MinecraftServer server) {
		ServerPlayer player = handler.getPlayer();
		GdmcEvents.onPlayerJoin(player);
		player.sendSystemMessage(
			FabricGdmcHttpServer.hasHttpServerStarted ? successMessage() : failureMessage()
		);
		// Set build area if "default" is still present in server command storage.
		BuildArea.setCurrentBuildAreaFromStorage(server, "default");
	}

	private static Component successMessage() {
		return FabricGdmcHttpServer.serverStartedMessage();
	}

	/**
	 * Forward game events to WebSocket clients. Block placement is reported by
	 * {@link nl.nielspoldervaart.gdmc.fabric.mixin.BlockItemMixin}, since Fabric API has no event for it.
	 */
	private static void registerGameEventHooks() {
		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) ->
			GdmcEvents.onChatMessage(sender, message.signedContent())
		);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
			GdmcEvents.onPlayerLeave(handler.getPlayer())
		);
		PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) ->
			GdmcEvents.onBlockBreak(level, player, pos, state)
		);
		ServerTickEvents.END_SERVER_TICK.register(GdmcEvents::onServerTick);
	}

	private static Component failureMessage() {
		return Feedback.chatMessage("GDMC-HTTP server failed to start!");
	}

	private static void registerCommands(MinecraftServer minecraftServer) {
		CommandDispatcher<CommandSourceStack> dispatcher = minecraftServer.getCommands().getDispatcher();
		SavedBuildAreaNameArgument.server = minecraftServer;
		BuildAreaCommand.register(dispatcher);
		SetHttpInterfacePort.register(dispatcher);
		GetHttpInterfacePort.register(dispatcher);
	}
}
