package nl.nielspoldervaart.gdmc.fabric.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import nl.nielspoldervaart.gdmc.common.events.GdmcEvents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reports blocks placed by players (and other entities using block items) as {@code block_place} events.
 * Fabric API has no block placement event; NeoForge uses its own {@code BlockEvent.EntityPlaceEvent} instead.
 */
@Mixin(BlockItem.class)
public abstract class BlockItemMixin {

	@Inject(method = "place(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;", at = @At("RETURN"))
	private void gdmc$reportBlockPlaced(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> callbackInfo) {
		Level level = context.getLevel();
		if (level.isClientSide() || !callbackInfo.getReturnValue().consumesAction()) {
			return;
		}
		BlockPos placedPos = context.getClickedPos();
		GdmcEvents.onBlockPlace(level, context.getPlayer(), placedPos, level.getBlockState(placedPos));
	}
}
