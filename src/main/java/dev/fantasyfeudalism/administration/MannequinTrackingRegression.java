package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.RegressionTests.*;

import io.netty.buffer.Unpooled;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.*;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Native head/body rotation packets, target privacy, geometry and durable per-display settings. */
@net.neoforged.neoforge.gametest.PrefixGameTestTemplate(false)
public final class MannequinTrackingRegression {
  @net.minecraft.gametest.framework.GameTest(
      template = "arena",
      templateNamespace = "ffa",
      timeoutTicks = 100,
      batch = "ffa_mannequin")
  public static void tracking(GameTestHelper h) throws Exception {
    verify(h, Administration.INSTANCE);
    h.succeed();
  }

  private static <T> List<T> of(List<Object> packets, Class<T> type) {
    return packets.stream().filter(type::isInstance).map(type::cast).toList();
  }

  private static int cmd(Administration app, ServerPlayer actor, String command) throws Exception {
    return app.server
        .getCommands()
        .getDispatcher()
        .execute(command, actor.createCommandSourceStack());
  }

  private static List<Object> advance(Mannequins manager, ServerPlayer viewer, int count) {
    outgoing(viewer);
    for (int i = 0; i < count; i++) manager.updateLooks();
    return outgoing(viewer);
  }

  private static float yaw(List<Object> packets) {
    return of(packets, ClientboundMoveEntityPacket.Rot.class).getLast().getyRot() * 360f / 256;
  }

  private static boolean near(float first, float second) {
    return Math.abs(Mth.wrapDegrees(first - second)) < 1.5;
  }

  private static void colorSuggestions(GameTestHelper h, Administration app, ServerPlayer admin)
      throws Exception {
    for (String root : List.of("mannequin", "hologram")) {
      for (String field : List.of("name_color", "title_color")) {
        String input = "ffa " + root + " text Looker " + field + " ";
        var suggestions = complete(app, admin.createCommandSourceStack(), input);
        h.assertTrue(
            new HashSet<>(suggestions).equals(ChatStyles.COLORS),
            "All sixteen colors complete for " + root + " " + field);
        var partial = complete(app, admin.createCommandSourceStack(), input + "dark_");
        h.assertTrue(
            new HashSet<>(partial)
                .equals(
                    ChatStyles.COLORS.stream()
                        .filter(c -> c.startsWith("dark_"))
                        .collect(java.util.stream.Collectors.toSet())),
            "Color prefix filtering works for " + root);
      }
    }
    cmd(app, admin, "ffa hologram text Looker name_color gold");
    cmd(app, admin, "ffa mannequin text Looker title_color aqua");
    var styled = app.mannequins.get("Looker");
    h.assertTrue(
        "gold".equals(styled.text.get("name_color"))
            && "aqua".equals(styled.text.get("title_color")),
        "Both aliases apply selected colors");
    outgoing(admin);
    admin.connection.handleCustomCommandSuggestions(
        new ServerboundCommandSuggestionPacket(137, "/ffa hologram text Looker title_color "));
    var reply = of(outgoing(admin), ClientboundCommandSuggestionsPacket.class).getFirst();
    h.assertTrue(
        reply.id() == 137
            && new HashSet<>(
                    reply.toSuggestions().getList().stream()
                        .map(com.mojang.brigadier.suggestion.Suggestion::getText)
                        .toList())
                .equals(ChatStyles.COLORS),
        "Real client Tab request receives the full hologram color palette");
  }

  static void verify(GameTestHelper h, Administration app) throws Exception {
    var saved = app.storage.copy();
    var original = app.mannequins;
    var manager = new Mannequins(app);
    app.mannequins = manager;
    ServerPlayer admin = player(h, "lookAdmin"),
        target = player(h, "lookTarget"),
        other = player(h, "lookOther"),
        viewer = player(h, "lookViewer"),
        observer = player(h, "lookObserver");
    var level = h.getLevel();
    var anchor = h.absoluteVec(new Vec3(6.5, 32, 6.5));
    var wall = BlockPos.containing(anchor.add(2, 1.62, 0));
    var oldWall = level.getBlockState(wall);
    try {
      app.storage.update(s -> s.mannequins.clear());
      app.server
          .getPlayerList()
          .getOps()
          .add(
              new net.minecraft.server.players.ServerOpListEntry(admin.getGameProfile(), 4, false));
      admin.setGameMode(GameType.CREATIVE);
      admin.setPos(anchor.add(0, 0, 40));
      viewer.setPos(anchor.add(0, 0, 20));
      observer.setPos(anchor.add(0, 0, 24));
      target.setPos(anchor.add(4, 0, 0));
      other.setPos(anchor.add(-7, 0, 0));
      level.setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
      var point =
          new Model.Point(
              level.dimension().location().toString(), anchor.x, anchor.y, anchor.z, 0, 0);
      manager.create("Looker", point, admin.getGameProfile());
      colorSuggestions(h, app, admin);

      for (var p : List.of(viewer, observer)) {
        p.setChunkTrackingView(ChunkTrackingView.of(new ChunkPos(BlockPos.containing(anchor)), 4));
        outgoing(p);
        manager.refresh(p);
      }
      var first =
          of(outgoing(viewer), ClientboundAddEntityPacket.class).stream()
              .filter(p -> p.getType() == EntityType.PLAYER)
              .findFirst()
              .orElseThrow();
      outgoing(observer);
      String stateFile =
          java.nio.file.Files.readString(app.storage.directory.resolve("state.json"));
      manager.updateLooks();
      var frame = outgoing(viewer);
      var shared = outgoing(observer);
      h.assertTrue(
          of(frame, ClientboundMoveEntityPacket.Rot.class).size() == 1
              && of(frame, ClientboundRotateHeadPacket.class).size() == 1,
          "Tracking sends body and head rotation packets together");
      var rotation = of(frame, ClientboundMoveEntityPacket.Rot.class).getFirst();
      h.assertTrue(
          near(yaw(frame), -18) && !rotation.hasPosition(),
          "Turning is rate-limited and has no position component");
      h.assertTrue(
          near(yaw(frame), yaw(shared))
              && of(frame, ClientboundRotateHeadPacket.class).getFirst().getYHeadRot()
                  == of(shared, ClientboundRotateHeadPacket.class).getFirst().getYHeadRot(),
          "Observers share one consistent pose and nearest target");
      var buffer = new FriendlyByteBuf(Unpooled.buffer());
      try {
        ClientboundMoveEntityPacket.Rot.STREAM_CODEC.encode(buffer, rotation);
        h.assertTrue(
            buffer.readVarInt() == first.getId(),
            "Native rotation packet identifies the visual player");
        buffer.readerIndex(0);
        var decoded = ClientboundMoveEntityPacket.Rot.STREAM_CODEC.decode(buffer);
        h.assertTrue(
            decoded.hasRotation()
                && !decoded.hasPosition()
                && decoded.getyRot() == rotation.getyRot(),
            "Vanilla rotation codec preserves angle without movement");
      } finally {
        buffer.release();
      }
      var settled = advance(manager, viewer, 10);
      h.assertTrue(
          near(yaw(settled), -90), "The nearest eastern player wins over a farther western player");
      h.assertTrue(
          of(settled, ClientboundAddEntityPacket.class).isEmpty()
              && of(settled, ClientboundPlayerInfoUpdatePacket.class).isEmpty()
              && of(settled, ClientboundSetEntityDataPacket.class).isEmpty()
              && of(settled, ClientboundTeleportEntityPacket.class).isEmpty(),
          "Animation reuses the skin, label, equipment and anchored body");
      h.assertTrue(
          java.nio.file.Files.readString(app.storage.directory.resolve("state.json"))
                  .equals(stateFile)
              && manager.get("Looker").point.yaw == 0
              && manager.get("Looker").point.pitch == 0,
          "Animation never rewrites storage or the saved idle direction");
      var idle = advance(manager, viewer, 6);
      h.assertTrue(
          of(idle, ClientboundMoveEntityPacket.Rot.class).isEmpty()
              && of(idle, ClientboundRotateHeadPacket.class).isEmpty(),
          "Unchanged poses send no repeated rotation packets");
      target.setPos(anchor.add(4, 3, 0));
      var raised = advance(manager, viewer, 8);
      var raisedRot = of(raised, ClientboundMoveEntityPacket.Rot.class).getLast();
      h.assertTrue(
          near(raisedRot.getxRot() * 360f / 256, -36.87f),
          "Head pitch follows the target's eye height");
      target.setPos(anchor.add(4, 0, 0));
      target.setInvisible(true);
      h.assertTrue(
          near(yaw(advance(manager, viewer, 12)), 90),
          "Invisible closer players do not attract a public mannequin");
      target.setInvisible(false);
      target.setGameMode(GameType.SPECTATOR);
      h.assertTrue(
          of(advance(manager, viewer, 8), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "Spectators are excluded from tracking");
      target.setGameMode(GameType.SURVIVAL);
      target.setHealth(0);
      h.assertTrue(
          of(advance(manager, viewer, 8), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "Dead players are excluded from tracking");
      target.setHealth(20);
      target.setServerLevel(app.server.getLevel(Level.NETHER));
      h.assertTrue(
          of(advance(manager, viewer, 8), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "Players in another dimension are excluded");
      target.setServerLevel(level);
      app.server
          .getPlayerList()
          .getOps()
          .add(
              new net.minecraft.server.players.ServerOpListEntry(
                  target.getGameProfile(), 4, false));
      app.vanish.toggle(target);
      h.assertTrue(
          Vanish.hidden(target.getUUID()) && target.isSpectator(),
          "The nearby administrator is genuinely vanished");
      h.assertTrue(
          of(advance(manager, viewer, 8), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "A vanished administrator cannot reveal their location through the mannequin");
      app.vanish.toggle(target);
      level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
      h.assertTrue(
          of(advance(manager, viewer, 8), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "A wall blocks tracking the nearer player");
      level.setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
      h.assertTrue(
          near(yaw(advance(manager, viewer, 12)), -90),
          "Removing the wall restores visible-player tracking");
      target.setPos(anchor.add(20, 0, 0));
      other.setPos(anchor.add(-20, 0, 0));
      h.assertTrue(
          near(yaw(advance(manager, viewer, 12)), 0),
          "No nearby target restores the saved idle direction");
      target.setPos(anchor.add(8, 0, 0));
      h.assertTrue(
          near(yaw(advance(manager, viewer, 12)), -90),
          "Tracking includes the exact eight-block default boundary");
      target.setPos(anchor.add(8.1, 0, 0));
      h.assertTrue(
          near(yaw(advance(manager, viewer, 12)), 0),
          "Beyond the configured radius the display returns to idle");
      h.assertTrue(
          cmd(app, admin, "ffa mannequin radius Looker 4") == 1
              && cmd(app, admin, "ffa hologram follow Looker false") == 1,
          "Administrator radius and alias tracking commands execute");
      var persisted = new Storage(app.storage.directory).state().mannequins.get("Looker");
      h.assertTrue(
          !persisted.follow && persisted.followRadius == 4,
          "Per-mannequin tracking preferences persist on disk");
      var suggestions =
          complete(app, admin.createCommandSourceStack(), "ffa mannequin radius Looker ");
      h.assertTrue(
          suggestions.contains("8")
              && !suggestions.contains("true")
              && !suggestions.contains("false"),
          "Numeric radius suggestions contain no Boolean choices");
      h.assertTrue(
          clientCommands(viewer, true).getChild("ffa").getChild("mannequin") == null,
          "New tracking controls stay hidden from ordinary clients");
      target.setPos(anchor.add(3, 0, 0));
      manager.refresh(viewer);
      outgoing(viewer);
      h.assertTrue(
          of(advance(manager, viewer, 12), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "Disabled tracking preserves the assigned pose despite a nearby player");
      cmd(app, admin, "ffa mannequin follow Looker true");
      manager.edit("Looker", m -> m.point.yaw = 179);
      target.setPos(anchor.add(.07, 0, -3));
      manager.refresh(viewer);
      outgoing(viewer);
      h.assertTrue(
          Math.abs(Mth.wrapDegrees(yaw(advance(manager, viewer, 1)) - 179)) < 5,
          "Crossing the signed yaw boundary takes the short arc");
      manager.reset(observer);
      outgoing(observer);
      target.setPos(anchor.add(3, 0, 0));
      advance(manager, viewer, 12);
      h.assertTrue(
          of(outgoing(observer), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "Unsubscribed observers receive no tracking updates");
      manager.reset(viewer);
      outgoing(viewer);
      target.setPos(anchor.add(-3, 0, 0));
      for (int i = 0; i < 12; i++) manager.updateLooks();
      manager.refresh(viewer);
      var afterRejoin =
          of(outgoing(viewer), ClientboundAddEntityPacket.class).stream()
              .filter(p -> p.getType() == EntityType.PLAYER)
              .findFirst()
              .orElseThrow();
      h.assertTrue(
          near(afterRejoin.getYRot(), -90), "Unwatched displays do not animate in the background");
      manager.delete("Looker");
      outgoing(viewer);
      manager.updateLooks();
      h.assertTrue(
          of(outgoing(viewer), ClientboundMoveEntityPacket.Rot.class).isEmpty(),
          "An invalidated/deleted display stops rotating before viewer reconciliation");
    } finally {
      target.setServerLevel(level);
      if (Vanish.hidden(target.getUUID())) app.vanish.toggle(target);
      manager.close();
      app.mannequins = original;
      for (var p : List.of(admin, target, other, viewer, observer)) {
        app.server.getPlayerList().deop(p.getGameProfile());
        app.server.getPlayerList().remove(p);
      }
      level.setBlockAndUpdate(wall, oldWall);
      app.storage.commit(saved);
    }
  }
}
