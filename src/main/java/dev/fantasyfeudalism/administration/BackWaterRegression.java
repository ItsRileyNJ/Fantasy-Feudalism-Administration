package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.Model.*;
import static dev.fantasyfeudalism.administration.RegressionTests.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Real back commands/native callbacks, delayed travel policy and retained hazard checks. */
@net.neoforged.neoforge.gametest.PrefixGameTestTemplate(false)
public final class BackWaterRegression {
  @net.minecraft.gametest.framework.GameTest(
      template = "arena",
      templateNamespace = "ffa",
      timeoutTicks = 120,
      batch = "ffa_backwater")
  public static void backWater(GameTestHelper h) throws Exception {
    verify(h, Administration.INSTANCE);
    h.succeed();
  }

  private static int cmd(Administration app, ServerPlayer p, String input) throws Exception {
    return app.server.getCommands().getDispatcher().execute(input, p.createCommandSourceStack());
  }

  private static Point point(GameTestHelper h, int x, int z) {
    var pos = h.absolutePos(new BlockPos(x, 31, z));
    return new Point(
        h.getLevel().dimension().location().toString(),
        pos.getX() + .5,
        pos.getY(),
        pos.getZ() + .5,
        0,
        0);
  }

  private static BlockPos block(Point p) {
    return BlockPos.containing(p.x, p.y, p.z);
  }

  private static boolean at(ServerPlayer p, Point dest) {
    return !BackHistory.different(Teleports.point(p), dest);
  }

  private static void back(Administration app, ServerPlayer p, Point dest) throws Exception {
    app.storage.update(s -> s.players.get(p.getUUID().toString()).back = dest);
  }

  private static void due(Administration app, ServerPlayer p) {
    var w = app.teleports.waiting.get(p.getUUID());
    app.teleports.waiting.put(
        p.getUUID(),
        new Teleports.Waiting(w.point(), w.origin(), Teleports.now() - 1, w.allowWater()));
    app.teleports.tick(new ServerTickEvent.Post(() -> true, app.server));
  }

  static void verify(GameTestHelper h, Administration app) throws Exception {
    var saved = app.storage.copy();
    var regions = app.regions.copy();
    var original = app.teleports;
    int warmup = app.settings.warmup, cooldown = app.settings.cooldown;
    NeoForge.EVENT_BUS.unregister(original);
    app.teleports = new Teleports(app);
    NeoForge.EVENT_BUS.register(app.teleports);
    var p = player(h, "waterBack");
    p.setGameMode(GameType.SURVIVAL);
    var blocks = new LinkedHashMap<BlockPos, BlockState>();
    var dry = point(h, 2, 2);
    var water = point(h, 6, 6);
    var flowing = point(h, 10, 6);
    var hot = point(h, 6, 10);
    var magma = point(h, 10, 10);
    var solid = point(h, 14, 6);
    var air = point(h, 14, 10);
    var level = h.getLevel();
    try {
      h.assertFalse(app.compat.admin(p), "Water back is checked for a non-flying ordinary player");
      app.regions.edit(List.of(), app.server, app.settings, app.compat);
      app.settings.warmup = 0;
      app.settings.cooldown = 0;
      for (var dest : List.of(dry, water, flowing, hot, magma, solid, air)) {
        var base = block(dest);
        for (int x = -1; x <= 1; x++)
          for (int z = -1; z <= 1; z++)
            for (int y = -3; y <= 3; y++) {
              var pos = base.offset(x, y, z);
              blocks.putIfAbsent(pos, level.getBlockState(pos));
              level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
      }
      level.setBlockAndUpdate(block(dry).below(), Blocks.STONE.defaultBlockState());
      for (var dest : List.of(water, flowing, magma, solid))
        for (int y = -1; y <= 1; y++)
          level.setBlockAndUpdate(block(dest).above(y), Blocks.WATER.defaultBlockState());
      level.setBlockAndUpdate(
          block(flowing), Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3));
      level.setBlockAndUpdate(block(hot), Blocks.LAVA.defaultBlockState());
      level.setBlockAndUpdate(block(magma).below(), Blocks.MAGMA_BLOCK.defaultBlockState());
      level.setBlockAndUpdate(
          block(solid),
          Blocks.OAK_FENCE.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true));
      p.setPos(water.x, water.y, water.z);
      p.teleportTo(level, dry.x, dry.y, dry.z, 0, 0);
      h.assertTrue(
          at(p, dry) && !BackHistory.different(app.storage.player(p.getUUID()).back, water),
          "A real vanilla teleport out of water records its wet origin");
      h.assertTrue(
          cmd(app, p, "ffa back") == 1 && at(p, water),
          "Back reaches a real unsupported swimming location through native teleport callbacks");
      h.assertTrue(
          !BackHistory.different(app.storage.player(p.getUUID()).back, dry),
          "Successful water back preserves the normal return-history swap");
      p.setPos(dry.x, dry.y, dry.z);
      h.assertTrue(
          app.teleports.validate(p, water) != null,
          "The water exception is removed after back completes");
      p.teleportTo(level, water.x, water.y, water.z, 0, 0);
      h.assertTrue(at(p, dry), "An unrelated direct teleport into water still fails");
      back(app, p, flowing);
      h.assertTrue(
          cmd(app, p, "ffa back") == 1 && at(p, flowing), "Back also accepts flowing water");
      p.setPos(dry.x, dry.y, dry.z);
      var surface = new Point(water.dimension, water.x, water.y + 2, water.z, 0, 0);
      back(app, p, surface);
      h.assertTrue(
          cmd(app, p, "ffa back") == 1 && at(p, surface),
          "Back accepts a water surface without a solid floor");
      p.setPos(dry.x, dry.y, dry.z);
      app.storage.update(
          s -> {
            var data = s.players.get(p.getUUID().toString());
            data.homes.put("wet", water);
            var warp = new Warp();
            warp.point = water;
            s.warps.put("wet", warp);
          });
      outgoing(p);
      int homeResult = cmd(app, p, "ffa home Wet"), warpResult = cmd(app, p, "ffa warp wet");
      long hazards =
          outgoing(p).stream()
              .filter(
                  packet ->
                      packet
                              instanceof
                              net.minecraft.network.protocol.game.ClientboundSystemChatPacket chat
                          && chat.content().getString().toLowerCase(Locale.ROOT).contains("hazard"))
              .count();
      h.assertTrue(
          homeResult == 0 && warpResult == 0 && at(p, dry) && hazards >= 2,
          "Homes and warps still reject water specifically as a hazard");
      for (var dest : List.of(hot, magma, solid, air)) {
        back(app, p, dest);
        h.assertTrue(
            cmd(app, p, "ffa back") == 0 && at(p, dry),
            "Back retains lava, magma, waterlogged-solid and dry-void rejection at "
                + dest.describe());
        h.assertFalse(
            BackHistory.different(app.storage.player(p.getUUID()).back, dest),
            "Failed back does not overwrite return history");
      }
      back(app, p, water);
      app.settings.warmup = 10;
      h.assertTrue(
          cmd(app, p, "ffa back") == 1 && app.teleports.waiting.get(p.getUUID()).allowWater(),
          "A real back warmup retains its water policy");
      h.assertTrue(
          app.teleports.validate(p, water) != null,
          "Pending back does not relax unrelated teleport validation");
      due(app, p);
      h.assertTrue(at(p, water), "Warmup completion revalidates and reaches water");
      p.setPos(dry.x, dry.y, dry.z);
      back(app, p, water);
      cmd(app, p, "ffa back");
      level.setBlockAndUpdate(block(water), Blocks.LAVA.defaultBlockState());
      due(app, p);
      h.assertTrue(at(p, dry), "A water destination changed to lava during warmup is rejected");
      level.setBlockAndUpdate(block(water), Blocks.WATER.defaultBlockState());
      var savedChunk = new CompoundTag();
      savedChunk.putString("Status", "minecraft:full");
      var future = CompletableFuture.completedFuture(Optional.of(savedChunk));
      app.teleports.loading.put(
          p.getUUID(),
          new Teleports.Loading(
              water, Teleports.point(p), false, Teleports.now() + 15000, future, null, true));
      app.teleports.tick(new ServerTickEvent.Post(() -> true, app.server));
      h.assertTrue(
          app.teleports.waiting.get(p.getUUID()).allowWater(),
          "Completed saved-chunk queue resumes back with its water policy");
      due(app, p);
      h.assertTrue(at(p, water), "Loading plus warmup reaches water");
      p.setPos(dry.x, dry.y, dry.z);
      app.settings.warmup = 0;
      app.teleports.loading.put(
          p.getUUID(),
          new Teleports.Loading(water, Teleports.point(p), false, Teleports.now() + 15000, future));
      app.teleports.tick(new ServerTickEvent.Post(() -> true, app.server));
      h.assertTrue(
          at(p, dry) && app.teleports.waiting.isEmpty(),
          "Ordinary queued travel does not inherit the back exception");
      Region locked = new Region();
      locked.id = locked.name = "WaterGate";
      locked.kind = Kind.SPAWN;
      locked.dimension = water.dimension;
      locked.minX = block(water).getX() - 1;
      locked.maxX = locked.minX + 2;
      locked.minZ = block(water).getZ() - 1;
      locked.maxZ = locked.minZ + 2;
      locked.settlementOverride = true;
      locked.flags.put(Flag.TELEPORT_IN, false);
      app.regions.edit(List.of(locked), app.server, app.settings, app.compat);
      back(app, p, water);
      h.assertTrue(
          cmd(app, p, "ffa back") == 0 && at(p, dry),
          "Water back still respects protected-region teleport permissions");
    } finally {
      app.teleports.cancel(p, false);
      app.server.getPlayerList().remove(p);
      NeoForge.EVENT_BUS.unregister(app.teleports);
      app.teleports = original;
      NeoForge.EVENT_BUS.register(original);
      app.settings.warmup = warmup;
      app.settings.cooldown = cooldown;
      blocks.forEach(level::setBlockAndUpdate);
      app.regions.edit(regions, app.server, app.settings, app.compat);
      app.storage.commit(saved);
    }
  }
}
