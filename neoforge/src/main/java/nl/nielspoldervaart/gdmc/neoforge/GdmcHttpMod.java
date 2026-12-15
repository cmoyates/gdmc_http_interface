package  nl.nielspoldervaart.gdmc.neoforge;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import net.minecraft.commands.synchronization.SingletonArgumentInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.registries.RegisterEvent;
import nl.nielspoldervaart.gdmc.common.commands.GetHttpInterfacePort;
import nl.nielspoldervaart.gdmc.common.commands.BuildAreaCommand;
import nl.nielspoldervaart.gdmc.common.events.GdmcEvents;
import nl.nielspoldervaart.gdmc.common.utils.BuildArea;
import nl.nielspoldervaart.gdmc.common.utils.Feedback;
import nl.nielspoldervaart.gdmc.common.utils.SavedBuildAreaNameArgument;
import nl.nielspoldervaart.gdmc.neoforge.commands.SetHttpInterfacePort;
import nl.nielspoldervaart.gdmc.neoforge.config.GdmcHttpConfig;
import org.slf4j.Logger;

import java.io.IOException;

@Mod(GdmcHttpMod.MODID)
public class GdmcHttpMod {

	public static final String MODID = "gdmc_http_interface";

	public static final Logger LOGGER = LogUtils.getLogger();

	public GdmcHttpMod(ModContainer modContainer, IEventBus eventBus) {
		modContainer.registerConfig(ModConfig.Type.COMMON, GdmcHttpConfig.SPEC);

		NeoForge.EVENT_BUS.register(this);

		eventBus.addListener(this::registerCustomArgumentType);
	}

	@SuppressWarnings("MethodMayBeStatic")
	private void registerCustomArgumentType(RegisterEvent event) {
		event.register(
			BuiltInRegistries.COMMAND_ARGUMENT_TYPE.key(),
			Identifier.fromNamespaceAndPath(MODID, "saved_build_area_name_argument"),
			() -> ArgumentTypeInfos.registerByClass(
				SavedBuildAreaNameArgument.class,
				SingletonArgumentInfo.contextFree(SavedBuildAreaNameArgument::new)
			)
		);
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent
	public void onServerStarting(ServerStartingEvent event) {
		LOGGER.info("Server starting");

		registerCommands(event.getServer());
		MinecraftServer minecraftServer = event.getServer();

		try {
			NeoForgeGdmcHttpServer.startServer(minecraftServer);
			minecraftServer.sendSystemMessage(successMessage());
		} catch (IOException e) {
			LOGGER.error("Unable to start server!", e);
			minecraftServer.sendSystemMessage(failureMessage());
		}
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent
	public void onServerStopping(ServerStoppingEvent event) {
		LOGGER.info("Server stopping");
		NeoForgeGdmcHttpServer.stopServer();
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent
	public void onPlayerLogIn(PlayerEvent.PlayerLoggedInEvent event) {
		if (event.getEntity() instanceof ServerPlayer serverPlayer) {
			GdmcEvents.onPlayerJoin(serverPlayer);
		}
		event.getEntity().displayClientMessage(
			NeoForgeGdmcHttpServer.hasHttpServerStarted ? successMessage() : failureMessage(),
			false
		);
		// Set build area if "default" is still present in server command storage.
		BuildArea.setCurrentBuildAreaFromStorage(event.getEntity().level().getServer(), "default");
	}

	private static Component successMessage() {
		return NeoForgeGdmcHttpServer.serverStartedMessage();
	}

	// Game events forwarded to WebSocket clients. LOWEST priority, and cancelled events are skipped,
	// so only things that actually happen get reported.

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent
	public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
		if (event.getEntity() instanceof ServerPlayer serverPlayer) {
			GdmcEvents.onPlayerLeave(serverPlayer);
		}
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent(priority = EventPriority.LOWEST)
	public void onChat(ServerChatEvent event) {
		GdmcEvents.onChatMessage(event.getPlayer(), event.getRawText());
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent(priority = EventPriority.LOWEST)
	public void onBlockBreak(BlockEvent.BreakEvent event) {
		if (event.getLevel() instanceof Level level) {
			GdmcEvents.onBlockBreak(level, event.getPlayer(), event.getPos(), event.getState());
		}
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent(priority = EventPriority.LOWEST)
	public void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
		if (event.getLevel() instanceof Level level) {
			GdmcEvents.onBlockPlace(level, event.getEntity(), event.getPos(), event.getPlacedBlock());
		}
	}

	@SuppressWarnings("MethodMayBeStatic")
	@SubscribeEvent
	public void onServerTick(ServerTickEvent.Post event) {
		GdmcEvents.onServerTick(event.getServer());
	}

	private static Component failureMessage() {
		return Feedback.chatMessage("GDMC-HTTP server failed to start!");
	}

	private static void registerCommands(MinecraftServer server) {
		CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
		SavedBuildAreaNameArgument.server = server;
		BuildAreaCommand.register(dispatcher);
		SetHttpInterfacePort.register(dispatcher);
		GetHttpInterfacePort.register(dispatcher);
	}

}
