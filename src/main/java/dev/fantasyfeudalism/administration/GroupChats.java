package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.Model.*;

import java.util.*;
import java.util.function.LongSupplier;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.*;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.*;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/** Durable parties and active chat preferences; invitations are recipient-bound and transient. */
public final class GroupChats {
  record Invite(UUID party, UUID leader, UUID recipient, UUID token, long expires) {}

  private final Administration app;
  private final LongSupplier clock;
  private final Map<UUID, Invite> invites = new HashMap<>();
  private final Map<UUID, Long> cooldown = new HashMap<>();

  public GroupChats(Administration app) {
    this(app, () -> System.nanoTime() / 1000000);
  }

  GroupChats(Administration app, LongSupplier clock) {
    this.app = app;
    this.clock = clock;
  }

  static void validate(State state) {
    Set<String> members = new HashSet<>();
    for (var e : state.parties.entrySet()) {
      UUID.fromString(e.getKey());
      Party p = e.getValue();
      if (p == null
          || p.members == null
          || p.members.isEmpty()
          || p.members.size() > 32
          || p.leader == null
          || !p.members.containsKey(p.leader))
        throw new IllegalArgumentException("Invalid saved party");
      for (var member : p.members.entrySet()) {
        UUID.fromString(member.getKey());
        if (!members.add(member.getKey())
            || member.getValue() == null
            || member.getValue().isBlank())
          throw new IllegalArgumentException("Invalid or duplicate saved party member");
      }
    }
    for (var p : state.players.values())
      if (p == null
          || p.chatChannel == null
          || !Set.of("public", "party", "settlement").contains(p.chatChannel))
        throw new IllegalArgumentException("Invalid saved chat channel");
  }

  String partyId(UUID player) {
    return app.storage.state().parties.entrySet().stream()
        .filter(e -> e.getValue().members.containsKey(player.toString()))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElse(null);
  }

  private Party party(ServerPlayer p) {
    String id = partyId(p.getUUID());
    if (id == null) throw new IllegalArgumentException("You are not in a party. Use /p create.");
    return app.storage.state().parties.get(id);
  }

  private String leader(ServerPlayer p) {
    var party = party(p);
    if (!party.leader.equals(p.getUUID().toString()))
      throw new IllegalArgumentException("Only the party leader can do that.");
    return partyId(p.getUUID());
  }

  private void ready(ServerPlayer p) throws Exception {
    app.storage.ensure(p.getUUID(), app.settings);
    if (app.rules != null && app.rules.pending(p))
      throw new IllegalArgumentException("Accept the rules first.");
  }

  private static void visible(ServerPlayer p) {
    if (Vanish.hidden(p.getUUID()))
      throw new IllegalArgumentException(
          "Leave vanish before announcing party actions or sending chat.");
  }

  private void speaking(ServerPlayer p) throws Exception {
    ready(p);
    if (app.moderation != null && app.moderation.banned(p, "chatban"))
      throw new IllegalArgumentException("You cannot chat right now.");
    visible(p);
  }

  private static void tell(ServerPlayer p, String text) {
    Teleports.tell(p, text);
  }

  private void notify(Party party, String text) {
    for (var id : party.members.keySet()) {
      var p = app.server.getPlayerList().getPlayer(UUID.fromString(id));
      if (p != null) tell(p, text);
    }
  }

  public void create(ServerPlayer p) throws Exception {
    ready(p);
    if (partyId(p.getUUID()) != null)
      throw new IllegalArgumentException("Leave your current party first.");
    String id = UUID.randomUUID().toString();
    app.storage.update(
        s -> {
          Party party = new Party();
          party.leader = p.getUUID().toString();
          party.members.put(party.leader, p.getGameProfile().getName());
          s.parties.put(id, party);
        });
    tell(p, "Party created. Invite someone with /p invite PLAYER.");
  }

  public void invite(ServerPlayer from, ServerPlayer to) throws Exception {
    speaking(from);
    String id = leader(from);
    if (!Vanish.canSee(from, to)) throw new IllegalArgumentException("Player is offline.");
    if (from == to) throw new IllegalArgumentException("Choose another player.");
    if (partyId(to.getUUID()) != null)
      throw new IllegalArgumentException("That player is already in a party.");
    if (party(from).members.size() >= 32)
      throw new IllegalArgumentException("The party is full (32 players).");
    ready(to);
    if (app.storage.player(to.getUUID()).ignored.contains(from.getUUID().toString()))
      throw new IllegalArgumentException("That player is not accepting your invitations.");
    long now = clock.getAsLong();
    if (cooldown.getOrDefault(from.getUUID(), 0L) > now)
      throw new IllegalArgumentException("Wait a moment before inviting again.");
    var old = invites.get(to.getUUID());
    if (old != null && old.expires > now)
      throw new IllegalArgumentException("That player already has a pending party invitation.");
    var request =
        new Invite(
            UUID.fromString(id), from.getUUID(), to.getUUID(), UUID.randomUUID(), now + 60000);
    invites.put(to.getUUID(), request);
    cooldown.put(from.getUUID(), now + 1000);
    try (var ignored = Rules.from(from)) {
      to.sendSystemMessage(
          Component.literal(from.getGameProfile().getName() + " invited you to their party."));
      to.sendSystemMessage(
          Component.literal("[Accept]")
              .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD)
              .withStyle(
                  s ->
                      s.withClickEvent(
                          new ClickEvent(
                              ClickEvent.Action.RUN_COMMAND, "/p accept " + request.token)))
              .append("   ")
              .append(
                  Component.literal("[Decline]")
                      .withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
                      .withStyle(
                          s ->
                              s.withClickEvent(
                                  new ClickEvent(
                                      ClickEvent.Action.RUN_COMMAND,
                                      "/p decline " + request.token)))));
    }
    tell(from, "Party invitation sent.");
  }

  Invite invitation(UUID player) {
    return invites.get(player);
  }

  public void answer(ServerPlayer p, boolean accept, UUID token) throws Exception {
    ready(p);
    Invite r = invites.get(p.getUUID());
    if (r == null || !r.token.equals(token) || r.expires <= clock.getAsLong())
      throw new IllegalArgumentException("That invitation has expired or is no longer available.");
    if (accept) visible(p);
    invites.remove(p.getUUID());
    if (!accept) {
      tell(p, "Party invitation declined.");
      return;
    }
    Party party = app.storage.state().parties.get(r.party.toString());
    if (party == null
        || !party.leader.equals(r.leader.toString())
        || party.members.size() >= 32
        || partyId(p.getUUID()) != null
        || app.server.getPlayerList().getPlayer(r.leader) == null)
      throw new IllegalArgumentException("That invitation is no longer available.");
    if (app.storage.player(p.getUUID()).ignored.contains(r.leader.toString()))
      throw new IllegalArgumentException("That invitation is no longer available.");
    app.storage.update(
        s ->
            s.parties
                .get(r.party.toString())
                .members
                .put(p.getUUID().toString(), p.getGameProfile().getName()));
    notify(
        app.storage.state().parties.get(r.party.toString()),
        p.getGameProfile().getName() + " joined the party.");
  }

  public void leave(ServerPlayer p) throws Exception {
    ready(p);
    visible(p);
    String id = partyId(p.getUUID());
    Party before = party(p);
    boolean wasPartyChat = app.storage.player(p.getUUID()).chatChannel.equals("party");
    app.storage.update(
        s -> {
          Party party = s.parties.get(id);
          party.members.remove(p.getUUID().toString());
          if (party.members.isEmpty()) s.parties.remove(id);
          else if (party.leader.equals(p.getUUID().toString()))
            party.leader = party.members.keySet().iterator().next();
          if (s.players.get(p.getUUID().toString()).chatChannel.equals("party"))
            s.players.get(p.getUUID().toString()).chatChannel = "public";
        });
    invalidate(id);
    tell(p, wasPartyChat ? "You left the party. Public chat selected." : "You left the party.");
    Party after = app.storage.state().parties.get(id);
    if (after != null) {
      notify(after, p.getGameProfile().getName() + " left the party.");
      if (!after.leader.equals(before.leader))
        notify(after, after.members.get(after.leader) + " is now the party leader.");
    }
  }

  public void manage(ServerPlayer p, String action, String member) throws Exception {
    ready(p);
    visible(p);
    String id = leader(p);
    Party before = party(p);
    if (action.equals("disband")) {
      app.storage.update(s -> s.parties.remove(id));
      invalidate(id);
      notify(before, "Party disbanded. Use /t for public chat.");
      return;
    }
    String target =
        before.members.entrySet().stream()
            .filter(
                e -> e.getKey().equalsIgnoreCase(member) || e.getValue().equalsIgnoreCase(member))
            .map(Map.Entry::getKey)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("That player is not in your party."));
    if (target.equals(p.getUUID().toString()))
      throw new IllegalArgumentException("Use /p leave to leave your party.");
    app.storage.update(
        s -> {
          if (action.equals("leader")) s.parties.get(id).leader = target;
          else s.parties.get(id).members.remove(target);
        });
    invalidate(id);
    if (action.equals("leader"))
      notify(before, before.members.get(target) + " is now the party leader.");
    else {
      notify(
          before,
          before.members.get(target)
              + " was removed from the party. Use /t if you need public chat.");
    }
  }

  private void invalidate(String party) {
    invites.values().removeIf(i -> i.party.toString().equals(party));
  }

  public void list(ServerPlayer p) {
    Party party = party(p);
    tell(
        p,
        "Party leader: "
            + party.members.get(party.leader)
            + ". Members: "
            + String.join(", ", party.members.values())
            + ".");
  }

  public void select(ServerPlayer p, String channel) throws Exception {
    ready(p);
    if (!Set.of("party", "settlement", "public").contains(channel))
      throw new IllegalArgumentException("Unknown chat channel.");
    if (channel.equals("party")) party(p);
    if (channel.equals("settlement")) settlement(p);
    if (!app.storage.player(p.getUUID()).chatChannel.equals(channel))
      app.storage.update(s -> s.players.get(p.getUUID().toString()).chatChannel = channel);
  }

  private Compat.SettlementChat settlement(ServerPlayer p) {
    var choices = app.compat.chatSettlements(p);
    if (choices.isEmpty()) throw new IllegalArgumentException("You do not belong to a settlement.");
    if (choices.size() != 1)
      throw new IllegalArgumentException(
          "Settlement membership is ambiguous. Ask an administrator to check it.");
    return choices.getFirst();
  }

  public void settlements(ServerPlayer p) throws Exception {
    ready(p);
    tell(p, "Settlement chat: " + settlement(p).name() + ".");
  }

  public void monitor(ServerPlayer p, String channel, boolean enabled) throws Exception {
    ready(p);
    if (!app.compat.admin(p)) throw new IllegalArgumentException("Administrator only.");
    app.storage.update(
        s -> {
          var data = s.players.get(p.getUUID().toString());
          if (channel.equals("party")) data.partyMonitor = enabled;
          else data.settlementMonitor = enabled;
        });
    tell(
        p,
        (channel.equals("party") ? "Party" : "Settlement")
            + " chat monitoring "
            + (enabled ? "on." : "off."));
  }

  public void send(ServerPlayer from, String channel, String body) throws Exception {
    speaking(from);
    Whispers.validate(body);
    if (channel.equals("public")) {
      select(from, channel);
      var event = new ServerChatEvent(from, body, Component.literal(body));
      NeoForge.EVENT_BUS.post(event);
      if (!event.isCanceled())
        app.server
            .getPlayerList()
            .broadcastChatMessage(
                PlayerChatMessage.system(body).withUnsignedContent(event.getMessage()),
                from,
                ChatType.bind(ChatType.CHAT, from));
      return;
    }
    select(from, channel);
    Set<String> recipients;
    String label;
    if (channel.equals("party")) {
      Party party = party(from);
      recipients = Set.copyOf(party.members.keySet());
      label = "Party: " + party.members.get(party.leader);
    } else {
      var town = settlement(from);
      recipients =
          town.members().stream().map(UUID::toString).collect(java.util.stream.Collectors.toSet());
      label = "Settlement: " + town.name();
    }
    Component line =
        Component.literal("[" + label + "] ")
            .withStyle(channel.equals("party") ? ChatFormatting.AQUA : ChatFormatting.GREEN)
            .append(from.getDisplayName().copy())
            .append(": ")
            .append(Component.literal(body).withStyle(ChatFormatting.WHITE));
    try (var ignored = Rules.from(from)) {
      for (ServerPlayer to : app.server.getPlayerList().getPlayers()) {
        var data = app.storage.player(to.getUUID());
        boolean observer =
            data != null
                && app.compat.admin(to)
                && (channel.equals("party") ? data.partyMonitor : data.settlementMonitor);
        if ((recipients.contains(to.getUUID().toString()) || observer)
            && Rules.chatAllowed(to, from.getUUID())
            && (to == from || data == null || !data.ignored.contains(from.getUUID().toString())))
          to.sendSystemMessage(line);
      }
    }
  }

  @SubscribeEvent(priority = EventPriority.LOWEST)
  public void chat(ServerChatEvent event) {
    var data = app.storage.player(event.getPlayer().getUUID());
    if (data == null || data.chatChannel.equals("public")) return;
    event.setCanceled(true); // Never fall back to public when membership or the adapter is lost.
    try {
      send(event.getPlayer(), data.chatChannel, event.getMessage().getString());
    } catch (Exception ex) {
      tell(
          event.getPlayer(),
          ex.getMessage() == null ? "Chat could not be delivered." : ex.getMessage());
    }
  }

  public void cancelFor(UUID id) {
    invites.values().removeIf(i -> i.recipient.equals(id) || i.leader.equals(id));
    cooldown.remove(id);
  }

  @SubscribeEvent
  public void logout(PlayerEvent.PlayerLoggedOutEvent event) {
    cancelFor(event.getEntity().getUUID());
  }

  @SubscribeEvent
  public void login(PlayerEvent.PlayerLoggedInEvent event) {
    if (!(event.getEntity() instanceof ServerPlayer p)) return;
    String id = partyId(p.getUUID());
    if (id != null
        && !app.storage
            .state()
            .parties
            .get(id)
            .members
            .get(p.getUUID().toString())
            .equals(p.getGameProfile().getName()))
      try {
        app.storage.update(
            s ->
                s.parties
                    .get(id)
                    .members
                    .put(p.getUUID().toString(), p.getGameProfile().getName()));
      } catch (Exception ex) {
        Administration.LOG.error("Cannot update party member name", ex);
      }
  }
}
