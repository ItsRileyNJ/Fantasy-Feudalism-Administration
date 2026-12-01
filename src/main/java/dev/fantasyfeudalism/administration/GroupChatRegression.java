package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.RegressionTests.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.ServerChatEvent;

/** Actual command trees, request buttons, recipient packets and live settlement membership. */
@net.neoforged.neoforge.gametest.PrefixGameTestTemplate(false)
public final class GroupChatRegression {
  @net.minecraft.gametest.framework.GameTest(
      template = "arena",
      templateNamespace = "ffa",
      timeoutTicks = 160,
      batch = "ffa_groupchat")
  public static void groupChat(GameTestHelper h) throws Exception {
    verify(h, Administration.INSTANCE);
    h.succeed();
  }

  private static int cmd(Administration a, ServerPlayer p, String text) throws Exception {
    return a.server.getCommands().getDispatcher().execute(text, p.createCommandSourceStack());
  }

  private static String messages(ServerPlayer p) {
    return outgoing(p).stream()
        .map(
            packet ->
                packet instanceof ClientboundSystemChatPacket s
                    ? s.content().getString()
                    : packet instanceof ClientboundDisguisedChatPacket s
                        ? s.message().getString()
                        : "")
        .collect(java.util.stream.Collectors.joining("\n"));
  }

  private static void failure(GameTestHelper h, Throwing task, String label) throws Exception {
    boolean failed = false;
    try {
      task.run();
    } catch (IllegalArgumentException expected) {
      failed = true;
    }
    h.assertTrue(failed, label);
  }

  private interface Throwing {
    void run() throws Exception;
  }

  private static ServerChatEvent chat(ServerPlayer p, String body) {
    var e = new ServerChatEvent(p, body, Component.literal(body));
    NeoForge.EVENT_BUS.post(e);
    return e;
  }

  static void verify(GameTestHelper h, Administration app) throws Exception {
    // A pre-feature save must load without requiring manual additions to state.json.
    var legacy =
        com.google.gson.JsonParser.parseString(Storage.JSON.toJson(app.storage.copy()))
            .getAsJsonObject();
    legacy.remove("parties");
    legacy
        .getAsJsonObject("players")
        .add(
            "00000000-0000-0000-0000-000000000001",
            Storage.JSON.toJsonTree(new Model.PlayerData()));
    for (var value : legacy.getAsJsonObject("players").entrySet()) {
      value.getValue().getAsJsonObject().remove("chatChannel");
      value.getValue().getAsJsonObject().remove("partyMonitor");
      value.getValue().getAsJsonObject().remove("settlementMonitor");
    }
    var oldDirectory = java.nio.file.Files.createTempDirectory("ffa-groupchat-legacy-");
    try {
      Storage.atomic(oldDirectory.resolve("state.json"), Storage.JSON.toJson(legacy));
      var migrated = new Storage(oldDirectory);
      h.assertTrue(
          migrated.state().parties.isEmpty()
              && migrated.state().players.values().stream()
                  .allMatch(
                      p ->
                          p.chatChannel.equals("public")
                              && !p.partyMonitor
                              && !p.settlementMonitor),
          "Existing saves default to public chat with no staff monitoring and no manual"
              + " conversion");
    } finally {
      java.nio.file.Files.deleteIfExists(oldDirectory.resolve("state.json"));
      java.nio.file.Files.deleteIfExists(oldDirectory);
    }
    var saved = app.storage.copy();
    var original = app.groupChats;
    var time = new AtomicLong(1000);
    NeoForge.EVENT_BUS.unregister(original);
    app.groupChats = new GroupChats(app, time::get);
    NeoForge.EVENT_BUS.register(app.groupChats);
    var a = player(h, "partyLead");
    var b = player(h, "partyJoin");
    var other = player(h, "partyOther");
    var admin = player(h, "partyAdmin");
    var players = List.of(a, b, other, admin);
    try {
      app.server
          .getPlayerList()
          .getOps()
          .add(
              new net.minecraft.server.players.ServerOpListEntry(admin.getGameProfile(), 4, false));
      app.storage.update(s -> s.rulesRoom.enabled = false);
      app.refreshPermissions();
      var tree = clientCommands(a, true);
      h.assertTrue(
          tree.getChild("p") != null && tree.getChild("s") != null && tree.getChild("t") != null,
          "All short chat aliases reach a real client");
      h.assertTrue(
          tree.getChild("ffa").getChild("party").getChild("monitor") == null
              && tree.getChild("ffa").getChild("settlementchat").getChild("monitor") == null,
          "Both staff monitoring branches hidden from ordinary clients");
      h.assertTrue(
          cmd(app, a, "p create") == 1 && cmd(app, a, "p invite partyJoin") == 1,
          "Player can create a party and invite someone");
      var packets = outgoing(b);
      var prompt =
          packets.stream()
              .filter(ClientboundSystemChatPacket.class::isInstance)
              .map(ClientboundSystemChatPacket.class::cast)
              .map(p -> p.content().getString())
              .toList();
      h.assertTrue(
          prompt.stream().anyMatch(s -> s.contains("[Accept]") && s.contains("[Decline]")),
          "Invitation contains both decision buttons");
      var request = app.groupChats.invitation(b.getUUID());
      var buttons =
          packets.stream()
              .filter(ClientboundSystemChatPacket.class::isInstance)
              .map(ClientboundSystemChatPacket.class::cast)
              .map(ClientboundSystemChatPacket::content)
              .filter(c -> c.getString().contains("[Accept]"))
              .findFirst()
              .orElseThrow();
      h.assertTrue(
          buttons
                  .getStyle()
                  .getColor()
                  .equals(
                      net.minecraft.network.chat.TextColor.fromLegacyFormat(
                          net.minecraft.ChatFormatting.GREEN))
              && buttons
                  .getStyle()
                  .getClickEvent()
                  .getValue()
                  .equals("/p accept " + request.token())
              && buttons
                  .getSiblings()
                  .getLast()
                  .getStyle()
                  .getColor()
                  .equals(
                      net.minecraft.network.chat.TextColor.fromLegacyFormat(
                          net.minecraft.ChatFormatting.RED))
              && buttons
                  .getSiblings()
                  .getLast()
                  .getStyle()
                  .getClickEvent()
                  .getValue()
                  .equals("/p decline " + request.token()),
          "Actual client invitation buttons have the correct colors and recipient-bound commands");

      failure(
          h,
          () -> app.groupChats.answer(other, true, request.token()),
          "Invitation token cannot be used by another player");
      h.assertTrue(
          cmd(app, b, "p accept " + request.token()) == 1,
          "Accept button joins its intended recipient");
      failure(
          h,
          () -> app.groupChats.answer(b, true, request.token()),
          "Invitation tokens are single use");
      players.forEach(RegressionTests::outgoing);
      h.assertTrue(cmd(app, a, "p First party secret") == 1, "Party message command succeeds");
      h.assertTrue(
          cmd(app, a, "p say leave") == 1 && app.groupChats.partyId(a.getUUID()) != null,
          "Reserved command words can be sent as literal chat without leaving");
      h.assertTrue(
          messages(a).contains("First party secret") && messages(b).contains("First party secret"),
          "Only members receive normal party messages");
      h.assertFalse(
          messages(other).contains("First party secret")
              || messages(admin).contains("First party secret"),
          "Outsiders and default-off staff monitors do not receive party messages");
      h.assertTrue(
          chat(a, "sticky party secret").isCanceled(),
          "Normal chat is intercepted after choosing party chat");
      h.assertTrue(
          messages(b).contains("sticky party secret")
              && !messages(other).contains("sticky party secret"),
          "Remembered channel stays private");
      h.assertTrue(cmd(app, admin, "p monitor on") == 1, "Administrator can opt into monitoring");
      players.forEach(RegressionTests::outgoing);
      app.groupChats.send(a, "party", "watched party secret");
      h.assertTrue(
          messages(admin).contains("watched party secret"), "Opted-in admin receives party chat");
      failure(
          h,
          () -> app.groupChats.monitor(other, "party", true),
          "Ordinary player cannot enable monitoring directly");
      h.assertTrue(
          new Storage(app.storage.directory).player(admin.getUUID()).partyMonitor,
          "Admin monitoring opt-in survives a real state-file reload");
      app.server.getPlayerList().deop(admin.getGameProfile());
      players.forEach(RegressionTests::outgoing);
      app.groupChats.send(a, "party", "deopped monitor secret");
      h.assertFalse(
          messages(admin).contains("deopped monitor secret"),
          "Saved monitoring preference grants no access after administration is revoked");
      app.server
          .getPlayerList()
          .getOps()
          .add(
              new net.minecraft.server.players.ServerOpListEntry(admin.getGameProfile(), 4, false));
      app.groupChats.monitor(admin, "party", false);
      players.forEach(RegressionTests::outgoing);
      app.groupChats.send(a, "party", "unwatched secret");
      h.assertFalse(
          messages(admin).contains("unwatched secret"),
          "Turning monitoring off takes effect immediately");
      time.addAndGet(1000);
      app.groupChats.invite(a, admin);
      var hiddenInvite = app.groupChats.invitation(admin.getUUID());
      app.vanish.toggle(admin);
      try {
        outgoing(a);
        h.assertTrue(
            cmd(app, a, "p invite partyAdmin") == 0 && messages(a).contains("Player is offline."),
            "Inviting a vanished player has the same response as an offline target");
        outgoing(other);
        h.assertTrue(
            cmd(app, other, "p invite partyAdmin") == 0
                && messages(other).contains("Player is offline."),
            "Hidden target lookup stays offline-equivalent even when the sender has no party");

        failure(
            h,
            () -> app.groupChats.answer(admin, true, hiddenInvite.token()),
            "Hidden administrator cannot announce joining a party");
        failure(
            h,
            () -> app.groupChats.send(admin, "party", "vanished secret"),
            "Vanish cannot disclose online presence through group chat");
        app.groupChats.monitor(admin, "party", true);
        h.assertTrue(
            app.storage.player(admin.getUUID()).partyMonitor,
            "Hidden administrators may still opt into passive monitoring");
      } finally {
        app.vanish.toggle(admin);
      }
      h.assertTrue(
          app.groupChats.invitation(admin.getUUID()) == null,
          "Entering vanish cancels incoming invitations just like logout");
      app.groupChats.monitor(admin, "party", false);
      app.groupChats.create(admin);
      time.addAndGet(1000);
      app.groupChats.invite(admin, other);
      app.vanish.toggle(admin);
      try {
        h.assertTrue(
            app.groupChats.invitation(other.getUUID()) == null,
            "Entering vanish also cancels outgoing invitations just like logout");
      } finally {
        app.vanish.toggle(admin);
      }
      app.groupChats.manage(admin, "disband", "");
      var reloaded = new Storage(app.storage.directory);
      h.assertTrue(
          reloaded.state().parties.size() == app.storage.state().parties.size()
              && reloaded.player(a.getUUID()).chatChannel.equals("party"),
          "Parties and selected channels survive real state-file reload");
      app.storage.update(
          s -> {
            var punishment = new Model.Punishment();
            punishment.until = System.currentTimeMillis() + 60000;
            s.players.get(a.getUUID().toString()).punishments.put("chatban", punishment);
          });
      players.forEach(RegressionTests::outgoing);
      h.assertTrue(
          cmd(app, a, "p muted secret") == 0 && chat(a, "muted sticky secret").isCanceled(),
          "Chat bans block both commands and remembered chat");
      h.assertFalse(messages(b).contains("muted"), "Muted messages never reach members");
      app.storage.update(s -> s.players.get(a.getUUID().toString()).punishments.clear());
      app.groupChats.select(b, "party");
      app.groupChats.manage(a, "kick", "partyJoin");
      players.forEach(RegressionTests::outgoing);
      h.assertTrue(
          chat(b, "kicked private secret").isCanceled()
              && !messages(other).contains("kicked private secret"),
          "Removed member cannot leak stale party chat to public");
      time.addAndGet(1000);
      app.groupChats.invite(a, b);
      app.groupChats.answer(b, true, app.groupChats.invitation(b.getUUID()).token());
      failure(
          h,
          () -> app.groupChats.manage(b, "kick", "partyLead"),
          "Only the leader can remove members");
      app.groupChats.manage(a, "leader", "partyJoin");
      h.assertTrue(
          app.storage
              .state()
              .parties
              .get(app.groupChats.partyId(a.getUUID()))
              .leader
              .equals(b.getUUID().toString()),
          "Leadership transfer is durable");
      time.addAndGet(1000);
      app.groupChats.invite(b, other);
      time.addAndGet(60001);
      failure(
          h,
          () ->
              app.groupChats.answer(
                  other, true, app.groupChats.invitation(other.getUUID()).token()),
          "Expired invitation cannot join");
      app.groupChats.invite(b, other);
      var declined = app.groupChats.invitation(other.getUUID());
      h.assertTrue(
          cmd(app, other, "p decline " + declined.token()) == 1
              && app.groupChats.partyId(other.getUUID()) == null,
          "Decline does not join a party");
      players.forEach(RegressionTests::outgoing);
      h.assertTrue(
          cmd(app, a, "t Public test") == 1 && messages(other).contains("Public test"),
          "Public alias reaches all normal viewers");
      h.assertFalse(
          chat(a, "ordinary public").isCanceled(),
          "Public channel restores ordinary native public chat");
      app.storage.update(
          s -> {
            s.rulesRoom.enabled = true;
            s.players.get(a.getUUID().toString()).rulesAccepted = false;
          });
      failure(
          h,
          () -> app.groupChats.send(a, "party", "unaccepted secret"),
          "Rules acceptance cannot be bypassed through chat commands");
      app.storage.update(s -> s.rulesRoom.enabled = false);
      if (net.neoforged.fml.ModList.get().isLoaded("villagerscontract"))
        settlements(h, app, a, b, other, admin);
      else
        h.assertTrue(
            cmd(app, a, "s unavailable town message") == 0,
            "Settlement commands refuse without Mercenaries while parties remain usable");
      app.groupChats.leave(b);
      h.assertTrue(
          app.storage
              .state()
              .parties
              .get(app.groupChats.partyId(a.getUUID()))
              .leader
              .equals(a.getUUID().toString()),
          "Leader leaving automatically hands leadership to a remaining member");
      app.groupChats.leave(a);
      h.assertTrue(
          app.groupChats.partyId(a.getUUID()) == null
              && app.groupChats.partyId(b.getUUID()) == null,
          "Leaving the final party removes it");
      app.groupChats.create(a);
      time.addAndGet(1000);
      app.groupChats.invite(a, other);
      var stale = app.groupChats.invitation(other.getUUID());
      app.groupChats.select(a, "party");
      app.groupChats.manage(a, "disband", "");
      failure(
          h,
          () -> app.groupChats.answer(other, true, stale.token()),
          "Disband cancels outstanding invitations");
      players.forEach(RegressionTests::outgoing);
      h.assertTrue(
          chat(a, "disband private secret").isCanceled()
              && !messages(other).contains("disband private secret"),
          "Disbanding never exposes stale private chat publicly");
    } finally {
      app.server.getPlayerList().deop(admin.getGameProfile());
      for (var p : players) app.server.getPlayerList().remove(p);
      NeoForge.EVENT_BUS.unregister(app.groupChats);
      app.groupChats = original;
      NeoForge.EVENT_BUS.register(original);
      app.storage.commit(saved);
      app.refreshPermissions();
    }
  }

  @SuppressWarnings("unchecked")
  private static void settlements(
      GameTestHelper h,
      Administration app,
      ServerPlayer a,
      ServerPlayer b,
      ServerPlayer other,
      ServerPlayer admin)
      throws Exception {
    Class<?> cls = Class.forName("dev.villagerscontract.VillageBells"),
        village = Class.forName("dev.villagerscontract.VillageBells$Village");
    Object original =
        cls.getMethod("get", net.minecraft.server.level.ServerLevel.class)
            .invoke(null, h.getLevel());
    Object data =
        cls.getMethod(
                "load",
                net.minecraft.nbt.CompoundTag.class,
                net.minecraft.core.HolderLookup.Provider.class)
            .invoke(null, new net.minecraft.nbt.CompoundTag(), h.getLevel().registryAccess());
    var placed = cls.getDeclaredMethod("placed", BlockPos.class);
    placed.setAccessible(true);
    var claim = cls.getDeclaredMethod("claim", village, BlockPos.class, UUID.class, String.class);
    claim.setAccessible(true);
    var members = village.getDeclaredField("members");
    members.setAccessible(true);
    h.getLevel()
        .getDataStorage()
        .set("ffm_village_bells", (net.minecraft.world.level.saveddata.SavedData) data);
    try {
      var pos = h.absolutePos(new BlockPos(3, 1, 3));
      Object town = placed.invoke(data, pos);
      claim.invoke(data, town, pos, a.getUUID(), "Chat Town");
      var set = (Set<UUID>) members.get(town);
      set.add(b.getUUID());
      List.of(a, b, other, admin).forEach(RegressionTests::outgoing);
      h.assertTrue(
          cmd(app, a, "s Town secret") == 1, "Single settlement is selected automatically");
      h.assertTrue(
          messages(b).contains("Town secret")
              && !messages(other).contains("Town secret")
              && !messages(admin).contains("Town secret"),
          "Settlement recipients come from real owner/member data with monitoring off by default");
      h.assertTrue(
          chat(a, "sticky town secret").isCanceled() && messages(b).contains("sticky town secret"),
          "Settlement chat is remembered");
      app.groupChats.monitor(admin, "settlement", true);
      List.of(a, b, other, admin).forEach(RegressionTests::outgoing);
      app.groupChats.send(a, "settlement", "watched town secret");
      h.assertTrue(
          messages(admin).contains("watched town secret"),
          "Separate opt-in settlement monitoring works");
      app.groupChats.select(b, "settlement");
      set.remove(b.getUUID());
      List.of(a, b, other, admin).forEach(RegressionTests::outgoing);
      app.groupChats.send(a, "settlement", "membership revoked");
      h.assertFalse(
          messages(b).contains("membership revoked"),
          "Revoked settlement members stop receiving immediately");
      failure(
          h,
          () -> app.groupChats.send(b, "settlement", "unauthorized town secret"),
          "Revoked member cannot send");
      h.assertTrue(
          chat(b, "stale private town").isCanceled(),
          "Lost settlement membership never falls back to public chat");
      var far = pos.offset(1000, 0, 0);
      Object second = placed.invoke(data, far);
      claim.invoke(data, second, far, other.getUUID(), "Other Town");
      ((Set<UUID>) members.get(second)).add(b.getUUID());
      List.of(a, b, other, admin).forEach(RegressionTests::outgoing);
      app.groupChats.send(b, "settlement", "new town only");
      h.assertTrue(
          messages(other).contains("new town only") && !messages(a).contains("new town only"),
          "Chat automatically follows the player's single current settlement without selection"
              + " commands");
    } finally {
      h.getLevel()
          .getDataStorage()
          .set("ffm_village_bells", (net.minecraft.world.level.saveddata.SavedData) original);
    }
  }
}
