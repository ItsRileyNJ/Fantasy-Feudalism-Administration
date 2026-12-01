package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.Model.*;
import static dev.fantasyfeudalism.administration.RegressionTests.*;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.fml.ModList;

/** Run the real settlement/region and villager-restocking adapter checks in isolation. */
@net.neoforged.neoforge.gametest.PrefixGameTestTemplate(false)
public final class MercenariesRegression {
  @net.minecraft.gametest.framework.GameTest(
      template = "arena",
      templateNamespace = "ffa",
      timeoutTicks = 100,
      batch = "ffa_mercenaries")
  public static void settlement(GameTestHelper h) throws Exception {
    h.assertTrue(
        ModList.get().isLoaded("villagerscontract"), "Mercenaries fixture needs its runtime JAR");
    var app = Administration.INSTANCE;
    var savedRegions = app.regions.copy();
    var savedState = app.storage.copy();
    var player = player(h, "townTester");
    var bell = h.absolutePos(new BlockPos(3, 1, 3));
    var oldBell = h.getLevel().getBlockState(bell);
    try {
      var low = h.absolutePos(new BlockPos(1, 1, 1));
      var region = new Region();
      region.id = region.name = "TownFixture";
      region.kind = Kind.SPAWN;
      region.dimension = h.getLevel().dimension().location().toString();
      region.minX = low.getX();
      region.maxX = low.getX() + 7;
      region.minZ = low.getZ();
      region.maxZ = low.getZ() + 7;
      region.settlementOverride = true;
      app.regions.edit(List.of(region), app.server, app.settings, app.compat);
      mercenaries(h, player, app);
      h.succeed();
    } finally {
      h.getLevel().setBlockAndUpdate(bell, oldBell);
      app.server.getPlayerList().remove(player);
      app.regions.edit(savedRegions, app.server, app.settings, app.compat);
      app.storage.commit(savedState);
    }
  }
}
