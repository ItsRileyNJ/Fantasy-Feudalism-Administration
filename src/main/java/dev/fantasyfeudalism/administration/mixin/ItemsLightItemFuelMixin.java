package dev.fantasyfeudalism.administration.mixin;

import dev.fantasyfeudalism.administration.LanternProtection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Freeze partial fuel progress and weather extinguishing at the light holder's position. */
@Pseudo
@Mixin(
    targets = {
      "com.fantasyfeudalism.items.lighting.LightItemFuel",
      "com.fantasyfeudalism.additions.lighting.LightItemFuel"
    },
    remap = false)
public abstract class ItemsLightItemFuelMixin {
  @Inject(
      method = "advance(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/Entity;)V",
      at = @At("HEAD"),
      cancellable = true)
  private static void ffa$pause(ItemStack stack, Entity holder, CallbackInfo callback) {
    if (holder.level() instanceof ServerLevel level
        && level.getGameTime() % 20 == 0
        && LanternProtection.paused(level, holder.blockPosition())) callback.cancel();
  }
}
