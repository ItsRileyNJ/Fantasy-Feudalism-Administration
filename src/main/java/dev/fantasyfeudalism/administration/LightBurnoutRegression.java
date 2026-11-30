package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.Model.*;
import static dev.fantasyfeudalism.administration.RegressionTests.*;

import java.lang.reflect.Method;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.ModConfigSpec;

/** Focused native lighting checks; no unrelated regression fixtures are run. */
@net.neoforged.neoforge.gametest.PrefixGameTestTemplate(false)
public final class LightBurnoutRegression {
  @net.minecraft.gametest.framework.GameTest(
      template = "arena",
      templateNamespace = "ffa",
      timeoutTicks = 100,
      batch = "ffa_lighting")
  public static void lighting(GameTestHelper h) throws Exception {
    var app = Administration.INSTANCE;
    LanternRegression.verify(h, app);
    RainLanternRegression.verify(h, app);
    items(h, app);
    h.succeed();
  }

  private static void advance(Class<?> owner, ItemStack stack, Entity holder) throws Exception {
    var level = (ServerLevel) holder.level();
    var data = (ServerLevelData) level.getLevelData();
    data.setGameTime(Math.floorDiv(data.getGameTime(), 20) * 20 + 20);
    owner.getMethod("advance", ItemStack.class, Entity.class).invoke(null, stack, holder);
  }

  static void items(GameTestHelper h, Administration app) throws Exception {
    boolean additions = ModList.get().isLoaded("fantasy_feudalism_additions");
    String id = additions ? "fantasy_feudalism_additions" : "fantasy_feudalism_items";
    if (!ModList.get().isLoaded(id)) return;
    String version =
        ModList.get().getModContainerById(id).orElseThrow().getModInfo().getVersion().toString();
    if (!(additions ? Set.of("0.1.25", "0.1.26") : Set.of("0.1.7")).contains(version)) return;
    String prefix =
        additions
            ? "com.fantasyfeudalism.additions.lighting."
            : "com.fantasyfeudalism.items.lighting.";
    Class<?> fuel = Class.forName(prefix + "LightFuel"),
        item = Class.forName(prefix + "LightItemFuel"),
        weather = Class.forName(prefix + "WeatherLighting");
    var days = (ModConfigSpec.DoubleValue) fuel.getField("TORCH_DAYS").get(null);
    var rainChance = (ModConfigSpec.DoubleValue) weather.getField("TORCH_RAIN").get(null);
    var enabled =
        version.equals("0.1.26")
            ? (ModConfigSpec.BooleanValue) fuel.getField("BURNOUT_ENABLED").get(null)
            : null;
    double oldDays = days.get(), oldChance = rainChance.get();
    boolean oldEnabled = enabled != null && enabled.get();
    Method set = item.getMethod("setStage", ItemStack.class, int.class, boolean.class),
        lit = item.getMethod("lit", ItemStack.class);
    var regions = app.regions.copy();
    var storage = app.storage.copy();
    var level = h.getLevel();
    var world = (ServerLevelData) level.getLevelData();
    long oldTime = world.getGameTime();
    int clear = world.getClearWeatherTime(),
        rain = world.getRainTime(),
        thunder = world.getThunderTime();
    boolean raining = world.isRaining(), thundering = world.isThundering();
    float rainLevel = level.getRainLevel(1), thunderLevel = level.getThunderLevel(1);
    var player = player(h, "lightCarrier");
    var drop = new ItemEntity(level, 0, 0, 0, new ItemStack(Items.TORCH));
    try {
      var low = h.absolutePos(new BlockPos(1, 30, 1));
      var inside = low.offset(1, 0, 1);
      var outside = low.offset(12, 0, 1);
      var parent = new Region();
      parent.id = parent.name = "AllLights";
      parent.kind = Kind.SPAWN;
      parent.dimension = level.dimension().location().toString();
      parent.minX = low.getX();
      parent.maxX = low.getX() + 7;
      parent.minZ = low.getZ();
      parent.maxZ = low.getZ() + 7;
      parent.settlementOverride = true;
      app.regions.edit(List.of(parent), app.server, app.settings, app.compat);
      h.assertTrue(
          LanternProtection.paused(level, inside),
          "Light protection does not require a lantern or LIT property at the position");
      days.set(0.005d); // 120 ticks capacity; one stage has 40 ticks.
      if (enabled != null) enabled.set(true);
      level.setWeatherParameters(600, 0, false, false);
      level.setRainLevel(0);
      level.setThunderLevel(0);
      var stack = new ItemStack(Items.TORCH);
      player.setItemInHand(InteractionHand.MAIN_HAND, stack);
      set.invoke(null, stack, 1, true);
      player.setPos(Vec3.atCenterOf(outside));
      advance(item, stack, player);
      h.assertTrue(
          (boolean) lit.invoke(null, stack),
          "Outside travel first consumes only half of the final torch stage");
      var progress = player.getPersistentData().copy();
      var snapshot = stack.copy();
      player.setPos(Vec3.atCenterOf(inside));
      for (int n = 0; n < 5; n++) advance(item, stack, player);
      h.assertTrue(
          ItemStack.matches(stack, snapshot) && player.getPersistentData().equals(progress),
          "Protected carried lights preserve their partial fuel progress without refilling or"
              + " repeated data writes");
      player.setPos(Vec3.atCenterOf(outside));
      advance(item, stack, player);
      h.assertFalse(
          (boolean) lit.invoke(null, stack),
          "Leaving protection resumes the remaining fuel without catching up protected time");

      drop.setPos(Vec3.atCenterOf(inside));
      set.invoke(null, drop.getItem(), 1, true);
      for (int n = 0; n < 3; n++) advance(item, drop.getItem(), drop);
      h.assertTrue(
          (boolean) lit.invoke(null, drop.getItem()),
          "Dropped lights also pause in protected regions");
      drop.setPos(Vec3.atCenterOf(outside));
      advance(item, drop.getItem(), drop);
      advance(item, drop.getItem(), drop);
      h.assertFalse(
          (boolean) lit.invoke(null, drop.getItem()),
          "Dropped lights burn out normally outside protection");

      // Exercise weather even with fuel disabled, so preservation cannot hide behind a fuel branch.
      if (enabled != null) enabled.set(false);
      rainChance.set(1d);
      level.setWeatherParameters(0, 1000, true, false);
      level.setRainLevel(1);
      set.invoke(null, stack, 3, true);
      player.setPos(Vec3.atCenterOf(inside));
      h.assertTrue(level.isRainingAt(inside), "Carried-light fixture is exposed to rain");
      int interval = (int) weather.getMethod("interval").invoke(null);
      world.setGameTime(
          Math.floorDiv(world.getGameTime(), interval * 20L) * interval * 20L
              + interval * 20L
              - 20);
      advance(item, stack, player);
      h.assertTrue(
          (boolean) lit.invoke(null, stack),
          "Protected carried torch resists weather, including with the 0.1.26 countdown disabled");
      player.setPos(Vec3.atCenterOf(outside));
      world.setGameTime(
          Math.floorDiv(world.getGameTime(), interval * 20L) * interval * 20L
              + interval * 20L
              - 20);
      advance(item, stack, player);
      h.assertFalse(
          (boolean) lit.invoke(null, stack),
          "Exposed outside carried torch still extinguishes through its actual weather handler");
    } finally {
      days.set(oldDays);
      rainChance.set(oldChance);
      if (enabled != null) enabled.set(oldEnabled);
      world.setGameTime(oldTime);
      world.setClearWeatherTime(clear);
      world.setRainTime(rain);
      world.setThunderTime(thunder);
      world.setRaining(raining);
      world.setThundering(thundering);
      level.setRainLevel(rainLevel);
      level.setThunderLevel(thunderLevel);
      drop.discard();
      app.server.getPlayerList().remove(player);
      app.regions.edit(regions, app.server, app.settings, app.compat);
      app.storage.commit(storage);
    }
  }
}
