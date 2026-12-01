package dev.fantasyfeudalism.administration;

import static net.minecraft.commands.Commands.*;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.*;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.CommandNode;
import java.util.*;
import net.minecraft.commands.*;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class GroupChatCommands {
  private interface Action {
    void run(ServerPlayer player) throws Exception;
  }

  private static Administration app() {
    return Administration.INSTANCE;
  }

  private static GroupChats chats() {
    return app().groupChats;
  }

  private static int run(CommandContext<CommandSourceStack> c, Action action) {
    try {
      var p = c.getSource().getPlayerOrException();
      if (chats() == null) throw new IllegalArgumentException("Chat is still starting.");
      action.run(p);
      return 1;
    } catch (Exception ex) {
      c.getSource()
          .sendFailure(
              Component.literal(
                  ex.getMessage() == null ? "Chat command failed." : ex.getMessage()));
      return 0;
    }
  }

  private static String text(CommandContext<CommandSourceStack> c, String key) {
    return StringArgumentType.getString(c, key);
  }

  private static LiteralArgumentBuilder<CommandSourceStack> channel(String root, String channel) {
    return literal(root)
        .requires(s -> s.getPlayer() != null)
        .executes(
            c ->
                run(
                    c,
                    p -> {
                      chats().select(p, channel);
                      Teleports.tell(
                          p,
                          Character.toUpperCase(channel.charAt(0))
                              + channel.substring(1)
                              + " chat selected.");
                    }))
        .then(
            argument("message", StringArgumentType.greedyString())
                .executes(c -> run(c, p -> chats().send(p, channel, text(c, "message")))))
        .then(
            literal("say")
                .then(
                    argument("message", StringArgumentType.greedyString())
                        .executes(c -> run(c, p -> chats().send(p, channel, text(c, "message"))))));
  }

  private static LiteralArgumentBuilder<CommandSourceStack> monitor(String channel) {
    return literal("monitor")
        .requires(StaffCommands::admin)
        .then(literal("on").executes(c -> run(c, p -> chats().monitor(p, channel, true))))
        .then(literal("off").executes(c -> run(c, p -> chats().monitor(p, channel, false))));
  }

  static void addTo(LiteralArgumentBuilder<CommandSourceStack> root) {
    var party = channel("party", "party");
    party.then(literal("create").executes(c -> run(c, p -> chats().create(p))));
    party.then(literal("list").executes(c -> run(c, p -> chats().list(p))));
    party.then(literal("leave").executes(c -> run(c, p -> chats().leave(p))));
    party.then(
        literal("invite")
            .then(
                argument("player", StringArgumentType.word())
                    .suggests(
                        (c, b) ->
                            SharedSuggestionProvider.suggest(
                                c.getSource().getServer().getPlayerList().getPlayers().stream()
                                    .filter(
                                        p ->
                                            c.getSource().getPlayer() != null
                                                && Vanish.canSee(c.getSource().getPlayer(), p))
                                    .map(p -> p.getGameProfile().getName()),
                                b))
                    .executes(
                        c ->
                            run(
                                c,
                                p -> {
                                  var to =
                                      app()
                                          .server
                                          .getPlayerList()
                                          .getPlayerByName(text(c, "player"));
                                  if (to == null || !Vanish.canSee(p, to))
                                    throw new IllegalArgumentException("Player is offline.");
                                  chats().invite(p, to);
                                }))));
    for (boolean accept : List.of(true, false)) {
      var answer =
          literal(accept ? "accept" : "decline")
              .executes(
                  c ->
                      run(
                          c,
                          p -> {
                            var request = chats().invitation(p.getUUID());
                            if (request == null)
                              throw new IllegalArgumentException(
                                  "You have no pending party invitation.");
                            chats().answer(p, accept, request.token());
                          }));
      answer.then(
          argument("invitation", UuidArgument.uuid())
              .executes(
                  c ->
                      run(
                          c,
                          p -> chats().answer(p, accept, UuidArgument.getUuid(c, "invitation")))));
      party.then(answer);
    }
    for (String action : List.of("kick", "leader"))
      party.then(
          literal(action)
              .then(
                  argument("member", StringArgumentType.word())
                      .suggests(
                          (c, b) -> {
                            var p = c.getSource().getPlayer();
                            String id =
                                p == null || chats() == null ? null : chats().partyId(p.getUUID());
                            return SharedSuggestionProvider.suggest(
                                id == null
                                    ? List.<String>of()
                                    : app().storage.state().parties.get(id).members.values(),
                                b);
                          })
                      .executes(c -> run(c, p -> chats().manage(p, action, text(c, "member"))))));
    party.then(literal("disband").executes(c -> run(c, p -> chats().manage(p, "disband", ""))));
    party.then(monitor("party"));
    root.then(party);
    var settlement = channel("settlementchat", "settlement");
    settlement.then(literal("list").executes(c -> run(c, p -> chats().settlements(p))));
    settlement.then(monitor("settlement"));
    root.then(settlement);
    root.then(channel("publicchat", "public"));
  }

  static List<CommandNode<CommandSourceStack>> aliases(
      CommandDispatcher<CommandSourceStack> dispatcher, CommandNode<CommandSourceStack> root) {
    List<CommandNode<CommandSourceStack>> result = new ArrayList<>();
    for (var pair : Map.of("p", "party", "s", "settlementchat", "t", "publicchat").entrySet()) {
      if (dispatcher.getRoot().getChild(pair.getKey()) != null) {
        Administration.LOG.warn(
            "Chat alias /{} is already registered; use /ffa {}", pair.getKey(), pair.getValue());
        continue;
      }
      var target = root.getChild(pair.getValue());
      result.add(
          dispatcher.register(
              literal(pair.getKey())
                  .requires(target.getRequirement())
                  .executes(target.getCommand())
                  .redirect(target)));
    }
    return result;
  }
}
