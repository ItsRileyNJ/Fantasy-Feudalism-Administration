# Parties and settlement chat

[Wiki home](Home.md) · [Chat appearance](Chat-and-Nicknames.md) · [Whispers](Whispers-and-Stats.md) · [Command reference](Command-Reference.md)

From **FFA 0.13.0**, players can form saved parties and use private party/settlement channels. FFA stays server-only; no client FFA JAR or resource pack is required. Settlement chat uses the supported Mercenaries settlement owner/member records. Parties work without Mercenaries and are separate from FTB Teams, ranks and settlement membership.

## Create and join a party

Alice creates a party and invites Bob:

```text
/p create
/p invite Bob
```

Bob receives a message and **green Accept** / **red Decline** buttons. Clicking Accept joins Alice's party; Decline leaves Bob outside it. Bob can also use `/p accept` or `/p decline` for the current invitation. The UUID commands embedded in the buttons are single-use and valid only for the invited player. Invitations expire after **60 seconds**, are canceled when either player disconnects or enters vanish, and do not survive a server restart. Leaving, leadership changes, member removal and disbanding invalidate that party's outstanding invitations. An invitation never lets someone replace their current party.

Each player can belong to **one party**, with up to **32 members**. Creating, inviting and accepting do not automatically redirect public chat: use `/p` or send a party message when ready. A leader can invite online visible players. Ignore settings also reject party invitations from an ignored sender, and invitations have a short anti-spam delay.

## Talk and switch channels

```text
/p Hello party!
/s Hello settlement!
/t Hello everyone!
```

`/p MESSAGE` sends only to online party members. `/s MESSAGE` sends only to the owner and added members of your single current settlement. `/t MESSAGE` sends to normal public chat. Independently opted-in administrators can also receive the private channels described below.

**The last-used channel is remembered.** After `/p Hello party!`, typing a normal message without a command continues in party chat. Use `/s` to switch to settlement chat or `/t` to switch back to public chat. Bare `/p`, `/s` and `/t` select a channel without sending a message. Your choice survives reconnects and server restarts.

Channel messages show a channel label, the player's existing display name/title styling and their message. No distance or dimension restriction is applied. Party and settlement chat are separate: being in a party never grants access to someone else's settlement chat.

Some words are also subcommands. To send a literal message such as `leave` without leaving the party:

```text
/p say leave
/s say list
```

Private chat never silently falls back to public if a party disappears, membership is removed or the settlement adapter becomes unavailable. Instead, the sender gets a brief error. Use `/t` to deliberately choose public chat. Chat bans and the rules-room acceptance lock still apply. Vanished players must leave vanish before sending chat or performing party actions that announce them; passive administrator monitoring remains available. Ignore settings suppress group messages from ignored senders.

## Manage your party

```text
/p list
/p invite Bob
/p kick Bob
/p leader Bob
/p leave
/p disband
```

`list` shows the leader and members. Only the leader can invite, kick, transfer leadership or disband. `kick` and `leader` accept a saved member name or UUID, including offline members. A non-leader cannot remove the leader or change leadership. Use `/p leave` to remove yourself.

If the leader leaves, leadership passes automatically to a remaining member and the party is notified. Use `/p leader PLAYER` first if you want to choose the successor yourself. When the last member leaves, the party is removed. Explicitly leaving while using party chat selects public chat and tells you so; leaving while using another channel preserves that channel. Kicking/disbanding does not silently publish subsequent private messages.

Parties and their UUID-based membership survive disconnects and restarts. Displayed account names update when members reconnect after a name change. Parties are stored in the existing `<world>/ffa/state.json` and included in `/ffa backup`; use commands instead of editing a live save. Existing saves load with no parties, public chat selected and monitoring disabled.

## Settlement chat is automatic

Joining a Mercenaries settlement automatically makes you eligible to send and receive its chat. There is no separate signup, party requirement or settlement-selection command. The owner is included alongside added members; administrators outside the settlement need the opt-in monitor below. Check your current settlement with:

```text
/s list
```

FFA reads membership on each message. Removed members immediately stop receiving and cannot send; when a player changes settlements, chat follows their single current settlement. If the data unexpectedly reports multiple settlements for one player, delivery is refused so an administrator can repair membership. Missing membership or an unavailable adapter never sends that message publicly. Mercenaries continues to own all settlement membership and town-management behavior.

A supported Mercenaries version with FFA's integration enabled is required. See [mod compatibility](Mod-Compatibility.md). Without it, `/s` reports that settlement chat is unavailable; parties and public chat still work.

## Administrator monitoring

Full administrators can independently opt into each private channel:

```text
/p monitor on
/p monitor off
/s monitor on
/s monitor off
```

Both settings default **off**, apply only to the administrator running the command, and are saved across reconnects/restarts. An opted-in administrator sees that channel across all parties or settlements, labeled with the party leader or settlement name. Being both a member and a monitor produces one copy. Demoting an administrator removes monitoring access immediately even if their saved preference is still enabled. Monitoring does not change their active sending channel, join them to a party/settlement or let ordinary players monitor others.

Monitoring branches are hidden from ordinary players' command suggestions and remain administrator-only even when other command permissions are broadly granted. Existing `/ffa whispers on|off` controls whisper monitoring separately.

## Full commands and alias conflicts

`/p`, `/s` and `/t` are shortcuts for `/ffa party`, `/ffa settlementchat` and `/ffa publicchat`. For example:

```text
/ffa party invite Bob
/ffa party Hello party!
/ffa settlementchat Hello settlement!
/ffa publicchat Hello everyone!
```

If another mod already owns a short alias, FFA logs that conflict and keeps the full `/ffa` form available rather than replacing the other mod's command. After updating the server, restart and reconnect if suggestions still show the old command tree.
