package dev.fantasyfeudalism.administration;

import com.mojang.logging.LogUtils;
import java.nio.file.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.*;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import net.neoforged.neoforge.event.server.*;
import org.slf4j.Logger;

@Mod("ffa")
public final class Administration {
  public static final Logger LOG = LogUtils.getLogger();
  public static Administration INSTANCE;
  public volatile Settings settings;
  public Storage storage;
  public Regions regions;
  public WorldBorders worldBorders;
  public RegionVisuals regionVisuals;
  public Compat compat;
  public Ranks ranks;
  public CommandPermissions commandPermissions;
  public ChatStyles chatStyles;
  public Vanish vanish;
  public GroupChats groupChats;
  public Whispers whispers;
  public Teleports teleports;
  public BackHistory backHistory;
  public Moderation moderation;
  public SignShops signShops;
  public AdminPowers adminPowers;
  public SpawnProtection spawnProtection;
  public Combat combat;
  public Rules rules;
  public Protection protection;
  public RegionActions regionActions;
  public Economy economy;
  public NpcTrades npcTrades;
  public FtbQuests quests;
  public Payments payments;
  public PortalPack portalPack;
  public PortalEffects portalEffects;
  public SoundPack soundPack;
  public SoundRegions soundRegions;
  public Mannequins mannequins;
  public MinecraftServer server;
  public final Path settingsFile = FMLPaths.CONFIGDIR.get().resolve("ffa/server.toml");

  public Administration(IEventBus bus) {
    INSTANCE = this;
    try {
      settings = Settings.load(settingsFile);
    } catch (Exception e) {
      throw new IllegalStateException("FFA configuration invalid: " + e.getMessage(), e);
    }
    bus.addListener(this::packs);
    bus.addListener(
        (net.neoforged.neoforge.event.RegisterGameTestsEvent e) -> {
          if (!Boolean.getBoolean("ffa.tests")) return;
          switch (System.getProperty("ffa.tests.focus", "all")) {
            case "all" -> e.register(RegressionTests.class);
            case "mannequin" -> e.register(MannequinTrackingRegression.class);
            case "lighting" -> e.register(LightBurnoutRegression.class);
            case "mercenaries" -> e.register(MercenariesRegression.class);
            case "groupchat" -> e.register(GroupChatRegression.class);
            case "backwater" -> e.register(BackWaterRegression.class);
            default -> throw new IllegalArgumentException("Unknown FFA test focus");
          }
        });
    NeoForge.EVENT_BUS.addListener(this::start);
    NeoForge.EVENT_BUS.addListener(this::stop);
    NeoForge.EVENT_BUS.addListener(Commands::register);
    NeoForge.EVENT_BUS.addListener(this::datapackSync);
  }

  private void packs(AddPackFindersEvent e) {
    if (settings.dimension)
      e.addPackFinders(
          ResourceLocation.fromNamespaceAndPath("ffa", "spawn_pack"),
          PackType.SERVER_DATA,
          Component.literal("FFA void spawn"),
          PackSource.BUILT_IN,
          true,
          Pack.Position.TOP);
  }

  private void start(ServerStartedEvent e) {
    server = e.getServer();
    try {
      storage = new Storage(server.getWorldPath(LevelResource.ROOT).resolve("ffa"));
      worldBorders = new WorldBorders(this);
      worldBorders.refresh();
      NeoForge.EVENT_BUS.register(worldBorders);
      ranks = new Ranks(storage.directory.resolve("ranks.json"));
      compat = new Compat(settings, ranks);
      regions = new Regions(storage.directory.resolve("regions.toml"));
      regions.reload(server, settings, compat);
      teleports = new Teleports(this);
      portalPack = new PortalPack(this);
      soundRegions = new SoundRegions(this);
      soundPack = new SoundPack(this);
      NeoForge.EVENT_BUS.register(soundRegions);
      NeoForge.EVENT_BUS.register(portalPack);
      portalEffects = new PortalEffects(this);
      NeoForge.EVENT_BUS.register(portalEffects);
      economy = new Economy(this);
      npcTrades = new NpcTrades(this);
      payments = new Payments(this);
      NeoForge.EVENT_BUS.register(payments);
      regionVisuals = new RegionVisuals(this);
      NeoForge.EVENT_BUS.register(regionVisuals);
      backHistory = new BackHistory(this);
      rules = new Rules(this);
      Rules.validate(storage.state(), regions.all());
      NeoForge.EVENT_BUS.register(rules);
      moderation = new Moderation(this);
      signShops = new SignShops(this);
      adminPowers = new AdminPowers(this);
      spawnProtection = new SpawnProtection(this);
      NeoForge.EVENT_BUS.register(spawnProtection);
      combat = new Combat(this);
      NeoForge.EVENT_BUS.register(combat);
      protection = new Protection(this);
      regionActions = new RegionActions(this);
      NeoForge.EVENT_BUS.register(regionActions);
      groupChats = new GroupChats(this);
      NeoForge.EVENT_BUS.register(groupChats);
      whispers = new Whispers(this);
      vanish = new Vanish(this);
      NeoForge.EVENT_BUS.register(whispers);
      NeoForge.EVENT_BUS.register(vanish);
      chatStyles = new ChatStyles(this);
      NeoForge.EVENT_BUS.register(chatStyles);
      mannequins = new Mannequins(this);
      NeoForge.EVENT_BUS.register(mannequins);
      quests = new FtbQuests(this);
      commandPermissions = new CommandPermissions(this);
      Portals.reindex(this);
      NeoForge.EVENT_BUS.register(teleports);
      NeoForge.EVENT_BUS.register(protection);
      NeoForge.EVENT_BUS.register(backHistory);
      NeoForge.EVENT_BUS.register(moderation);
      NeoForge.EVENT_BUS.register(adminPowers);
      for (var portal : storage.state().portals.values()) Portals.visualize(this, portal);
      LOG.info(
          "FFA enabled; server-only protection. FTB Essentials detected: {}",
          compat.ftbEssentials());
    } catch (Exception ex) {
      throw new IllegalStateException("FFA startup refused: " + ex.getMessage(), ex);
    }
  }

  private void datapackSync(net.neoforged.neoforge.event.OnDatapackSyncEvent e) {
    if (server == null || ranks == null || e.getPlayer() != null) return;
    if (commandPermissions == null || !commandPermissions.current()) {
      if (commandPermissions != null) commandPermissions.close();
      try {
        commandPermissions = new CommandPermissions(this);
      } catch (ReflectiveOperationException ex) {
        throw new IllegalStateException(
            "Cannot apply FFA command rank permissions after datapack reload", ex);
      }
      refreshPermissions();
    }
  }

  private void stop(ServerStoppedEvent e) {
    if (worldBorders != null) {
      NeoForge.EVENT_BUS.unregister(worldBorders);
      worldBorders.close();
    }
    if (mannequins != null) {
      NeoForge.EVENT_BUS.unregister(mannequins);
      mannequins.close();
    }
    if (regionVisuals != null) NeoForge.EVENT_BUS.unregister(regionVisuals);
    if (backHistory != null) NeoForge.EVENT_BUS.unregister(backHistory);
    if (moderation != null) NeoForge.EVENT_BUS.unregister(moderation);
    if (adminPowers != null) NeoForge.EVENT_BUS.unregister(adminPowers);
    if (combat != null) NeoForge.EVENT_BUS.unregister(combat);
    if (rules != null) NeoForge.EVENT_BUS.unregister(rules);
    if (spawnProtection != null) NeoForge.EVENT_BUS.unregister(spawnProtection);
    if (teleports != null) NeoForge.EVENT_BUS.unregister(teleports);
    if (payments != null) NeoForge.EVENT_BUS.unregister(payments);
    if (portalEffects != null) NeoForge.EVENT_BUS.unregister(portalEffects);
    if (soundRegions != null) NeoForge.EVENT_BUS.unregister(soundRegions);
    if (soundPack != null) soundPack.close();
    if (portalPack != null) {
      NeoForge.EVENT_BUS.unregister(portalPack);
      portalPack.close();
    }
    if (protection != null) NeoForge.EVENT_BUS.unregister(protection);
    if (regionActions != null) NeoForge.EVENT_BUS.unregister(regionActions);
    if (commandPermissions != null) commandPermissions.close();
    if (chatStyles != null) NeoForge.EVENT_BUS.unregister(chatStyles);
    if (vanish != null) NeoForge.EVENT_BUS.unregister(vanish);
    if (groupChats != null) NeoForge.EVENT_BUS.unregister(groupChats);
    if (whispers != null) NeoForge.EVENT_BUS.unregister(whispers);
    server = null;
  }

  public void reload() throws Exception {
    Settings candidate = Settings.load(settingsFile);
    if (candidate.dimension != settings.dimension)
      throw new IllegalArgumentException("dimension.enabled requires a full server restart");
    if (!storage.state().trades.isEmpty() || teleports.busy())
      throw new IllegalArgumentException(
          "Wait until pending teleports/trades finish before reload");
    if (candidate.homes != settings.homes
        || candidate.tpa != settings.tpa
        || candidate.rtp != settings.rtp
        || candidate.pay != settings.pay
        || candidate.leaderboard != settings.leaderboard
        || candidate.privacy != settings.privacy)
      throw new IllegalArgumentException("Command module enable/disable requires restart");
    Compat next = new Compat(candidate, ranks);
    regions.reload(server, candidate, next);
    boolean packChanged =
        settings.portalPack != candidate.portalPack
            || settings.portals != candidate.portals
            || !settings.portalPackUrl.equals(candidate.portalPackUrl);
    boolean audioChanged =
        settings.audioEnabled != candidate.audioEnabled
            || !settings.audioPackUrl.equals(candidate.audioPackUrl);
    settings = candidate;
    compat = next;
    if (audioChanged) {
      for (var player : server.getPlayerList().getPlayers()) {
        soundRegions.stop(player);
        soundPack.remove(player);
        if (settings.audioEnabled) soundPack.offer(player);
      }
    }
    portalEffects.refreshAll();
    if (packChanged) {
      for (var player : server.getPlayerList().getPlayers()) {
        if (settings.portalPack && settings.portals) portalPack.offer(player);
        else portalPack.remove(player);
      }
      portalEffects.refreshAll();
    }
    refreshPermissions();
  }

  public void refreshPermissions() {
    if (vanish != null) vanish.enforce();
    for (var p : server.getPlayerList().getPlayers()) {
      protection.update(p);
      p.refreshDisplayName();
      server.getCommands().sendCommands(p);
    }
  }
}
