package dev.fantasyfeudalism.administration;

import static dev.fantasyfeudalism.administration.Model.*;

import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.*;
import net.minecraft.resources.*;
import net.minecraft.server.level.*;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.*;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.*;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class Teleports {
  final Administration app;

  record Request(UUID from, UUID to, boolean here, long expiry, UUID token) {
    Request(UUID from, UUID to, boolean here, long expiry) {
      this(from, to, here, expiry, UUID.randomUUID());
    }
  }

  record Waiting(Point point, Point origin, long due, boolean allowWater) {
    Waiting(Point point, Point origin, long due) {
      this(point, origin, due, false);
    }
  }

  record PortalTransit(String id, String warp, Point origin, Point point) {}

  record Loading(
      Point point,
      Point origin,
      boolean instant,
      long expiry,
      java.util.concurrent.CompletableFuture<Optional<net.minecraft.nbt.CompoundTag>> future,
      PortalTransit portal,
      boolean allowWater) {
    Loading(
        Point point,
        Point origin,
        boolean instant,
        long expiry,
        java.util.concurrent.CompletableFuture<Optional<net.minecraft.nbt.CompoundTag>> future,
        PortalTransit portal) {
      this(point, origin, instant, expiry, future, portal, false);
    }

    Loading(
        Point point,
        Point origin,
        boolean instant,
        long expiry,
        java.util.concurrent.CompletableFuture<Optional<net.minecraft.nbt.CompoundTag>> future) {
      this(point, origin, instant, expiry, future, null, false);
    }
  }

  private final Map<UUID, Point> waterReturns = new HashMap<>();
  private final Map<UUID, Point> staffMoves = new HashMap<>();
  final Map<UUID, Loading> loading = new HashMap<>();
  final Map<UUID, Request> requests = new HashMap<>();
  final Map<UUID, Waiting> waiting = new HashMap<>();
  final Map<UUID, Set<String>> portalContacts = new HashMap<>();
  final Map<UUID, Long> cooldowns = new HashMap<>(),
      requestCooldowns = new HashMap<>(),
      portalCooldowns = new HashMap<>();

  public Teleports(Administration app) {
    this.app = app;
  }

  static long now() {
    return System.nanoTime() / 1_000_000;
  }

  public boolean busyFor(ServerPlayer p) {
    return waiting.containsKey(p.getUUID()) || loading.containsKey(p.getUUID());
  }

  public boolean busy() {
    return !waiting.isEmpty() || !loading.isEmpty();
  }

  public static Point point(ServerPlayer p) {
    return new Point(
        p.serverLevel().dimension().location().toString(),
        p.getX(),
        p.getY(),
        p.getZ(),
        p.getYRot(),
        p.getXRot());
  }

  public ServerLevel level(Point p) {
    ResourceLocation id = ResourceLocation.tryParse(p.dimension);
    return id == null ? null : app.server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
  }

  public String validate(ServerPlayer p, Point dest) {
    Point scoped = waterReturns.get(p.getUUID());
    return validate(
        p, dest, scoped != null && dest != null && !BackHistory.different(scoped, dest));
  }

  private String validate(ServerPlayer p, Point dest, boolean allowWater) {
    if (dest == null) return "Destination is not configured.";
    boolean rulesMove = app.rules != null && app.rules.forcing(p);
    if (app.rules != null
        && app.rules.pending(p)
        && !rulesMove
        && !app.rules.inside(dest)
        && !(app.moderation != null && app.moderation.permittedMove(p, dest))) {
      app.rules.rejectExit(p);
      app.rules.prompt(p, false);
      return "Accept the server rules before leaving the rules room.";
    }
    if (app.moderation != null
        && !rulesMove
        && app.moderation.confined(p)
        && !app.moderation.permittedMove(p, dest)) return "You cannot teleport while jailed.";
    if (!Double.isFinite(dest.x)
        || !Double.isFinite(dest.y)
        || !Double.isFinite(dest.z)
        || !Float.isFinite(dest.yaw)
        || !Float.isFinite(dest.pitch)) return "Destination contains invalid coordinates.";
    ServerLevel level = level(dest);
    if (level == null) return "Destination dimension is unavailable.";
    BlockPos pos = BlockPos.containing(dest.x, dest.y, dest.z);
    if (level.isOutsideBuildHeight(pos)
        || level.isOutsideBuildHeight(pos.above())
        || !level.getWorldBorder().isWithinBounds(pos))
      return "Destination is outside world bounds.";
    AABB box = p.getBoundingBox().move(dest.x - p.getX(), dest.y - p.getY(), dest.z - p.getZ());
    if (app.compat.admin(p)) {
      // Use vanilla loading/generation for real administrators, after bounds checks.
      // Include BlockCollisions' one-block margin so chunk-edge landing checks are complete.
      int minChunkX = (net.minecraft.util.Mth.floor(box.minX - 1.0E-7) - 1) >> 4;
      int maxChunkX = (net.minecraft.util.Mth.floor(box.maxX + 1.0E-7) + 1) >> 4;
      int minChunkZ = (net.minecraft.util.Mth.floor(box.minZ - 1.0E-7) - 1) >> 4;
      int maxChunkZ = (net.minecraft.util.Mth.floor(box.maxZ + 1.0E-7) + 1) >> 4;
      for (int x = minChunkX; x <= maxChunkX; x++)
        for (int z = minChunkZ; z <= maxChunkZ; z++)
          if (!level.hasChunk(x, z)) level.getChunk(x, z);
    }
    if (!level.hasChunkAt(pos))
      return "Destination chunk is unloaded; have an administrator load it before travel.";
    if (level.getBlockCollisions(p, box).iterator().hasNext()) return "Destination is obstructed.";
    for (BlockPos b : BlockPos.betweenClosed(pos.below(), pos.above())) {
      var state = level.getBlockState(b);
      if ((!state.getFluidState().isEmpty()
              && !(allowWater && state.getFluidState().is(FluidTags.WATER)))
          || state.getBlock() instanceof BaseFireBlock
          || state.is(Blocks.MAGMA_BLOCK)
          || state.is(Blocks.CACTUS)
          || state.is(Blocks.POWDER_SNOW)
          || state.is(Blocks.SWEET_BERRY_BUSH)) return "Destination contains a hazard.";
    }
    boolean waterSupport =
        allowWater
            && java.util.stream.Stream.of(pos.below(), pos, pos.above())
                .anyMatch(b -> level.getFluidState(b).is(FluidTags.WATER));
    if (!(app.compat.admin(p) && p.getAbilities().mayfly)
        && !waterSupport
        && level.getBlockState(pos.below()).getCollisionShape(level, pos.below()).isEmpty())
      return "Destination has no safe support.";
    if (!app.compat.admin(p)
        && !rulesMove
        && !staffForcing(p)
        && !(app.moderation != null && app.moderation.permittedMove(p, dest))) {
      if (app.moderation != null && app.moderation.cellAt(level, pos))
        return "You cannot teleport into a jail cell.";
      if (!app.regions.allowed(p.serverLevel(), p.blockPosition(), Flag.TELEPORT_OUT, app.settings)
          || !app.regions.allowed(level, pos, Flag.TELEPORT_IN, app.settings))
        return app.settings.denied;
      Region region = app.regions.at(level, pos);
      if (region != null && !app.compat.access(p, region.access, level, pos))
        return app.settings.denied;
    }
    return null;
  }

  boolean staffForcing(ServerPlayer player) {
    return staffMoves.containsKey(player.getUUID());
  }

  public void bring(ServerPlayer admin, ServerPlayer target) throws Exception {
    if (!app.compat.admin(admin)) throw new IllegalArgumentException("Administrator only.");
    if (admin == target) throw new IllegalArgumentException("Choose another player.");
    if (app.moderation != null && app.moderation.confined(target))
      throw new IllegalArgumentException("Release this player from jail first.");
    Point destination = point(admin);
    cancel(target, false);
    staffMoves.put(target.getUUID(), destination);
    try {
      teleport(target, destination, true);
    } finally {
      staffMoves.remove(target.getUUID());
    }
    app.storage.audit(
        app.settings,
        admin.getUUID().toString(),
        "tphere " + target.getUUID(),
        destination.describe(),
        "SUCCESS");
    tell(admin, "Player brought to you.");
  }

  public void teleport(ServerPlayer p, Point destination, boolean instant) throws Exception {
    teleport(p, destination, instant, null);
  }

  private void teleport(ServerPlayer p, Point destination, boolean instant, PortalTransit portal)
      throws Exception {
    teleport(p, destination, instant, portal, false);
  }

  public void back(ServerPlayer p) throws Exception {
    Point destination = app.storage.player(p.getUUID()).back;
    if (destination == null)
      throw new IllegalArgumentException("No previous death or teleport location.");
    teleport(p, destination, false, null, true);
  }

  private void teleport(
      ServerPlayer p, Point destination, boolean instant, PortalTransit portal, boolean allowWater)
      throws Exception {
    app.combat.requireTravel(p);
    if (portal != null) validatePortal(p, portal);
    if (waiting.containsKey(p.getUUID()) || loading.containsKey(p.getUUID()))
      throw new IllegalArgumentException("A teleport is already pending.");
    if (app.storage.state().trades.containsKey(p.getUUID().toString()))
      throw new IllegalArgumentException(
          "Resolve the pending shop transaction before teleporting.");
    if (!app.compat.admin(p)
        && !staffForcing(p)
        && !(app.moderation != null && app.moderation.forcing(p))
        && cooldowns.getOrDefault(p.getUUID(), 0L) > now())
      throw new IllegalArgumentException("Teleport cooldown is active.");
    String error = validate(p, destination, allowWater);
    if (error != null && error.startsWith("Destination chunk is unloaded")) {
      if (loading.size() >= app.settings.queuedLoads)
        throw new IllegalArgumentException("Destination loading is busy; try again shortly.");
      ServerLevel target = level(destination);
      net.minecraft.world.level.ChunkPos chunk =
          new net.minecraft.world.level.ChunkPos(
              BlockPos.containing(destination.x, destination.y, destination.z));
      var future = target.getChunkSource().chunkMap.read(chunk);
      loading.put(
          p.getUUID(),
          new Loading(
              destination,
              point(p),
              instant,
              now() + app.settings.loadTimeout * 1000L,
              future,
              portal,
              allowWater));
      tell(p, "Loading saved destination...");
      return;
    }
    if (error != null) throw new IllegalArgumentException(error);
    if (!instant && !app.compat.admin(p) && app.settings.warmup > 0) {
      waiting.put(
          p.getUUID(),
          new Waiting(destination, point(p), now() + app.settings.warmup * 1000L, allowWater));
      tell(p, "Teleporting in " + app.settings.warmup + " seconds.");
      return;
    }
    execute(p, destination, portal, allowWater);
  }

  private void execute(ServerPlayer p, Point dest) throws Exception {
    execute(p, dest, null);
  }

  private void execute(ServerPlayer p, Point dest, PortalTransit portal) throws Exception {
    execute(p, dest, portal, false);
  }

  private void execute(ServerPlayer p, Point dest, PortalTransit portal, boolean allowWater)
      throws Exception {
    app.combat.requireTravel(p);
    if (portal != null) validatePortal(p, portal);
    String error = validate(p, dest, allowWater);
    if (error != null) throw new IllegalArgumentException(error);
    p.closeContainer();
    Point previous = allowWater ? waterReturns.put(p.getUUID(), dest) : null;
    try {
      p.teleportTo(level(dest), dest.x, dest.y, dest.z, dest.yaw, dest.pitch);
    } finally {
      if (allowWater) {
        if (previous == null) waterReturns.remove(p.getUUID());
        else waterReturns.put(p.getUUID(), previous);
      }
    }
    // External protection mods may veto transit. Do not record successful arrival in that case.
    if (!point(p).dimension.equals(dest.dimension)
        || p.position().distanceToSqr(new Vec3(dest.x, dest.y, dest.z)) > 0.01)
      throw new IllegalArgumentException("Teleport was declined by another server rule.");

    if (!staffForcing(p)) cooldowns.put(p.getUUID(), now() + app.settings.cooldown * 1000L);
    portalCooldowns.put(p.getUUID(), now() + app.settings.portalCooldown * 1000L);
    app.protection.update(p);
    boolean forced = app.moderation != null && app.moderation.forcing(p);
    if (app.moderation != null) app.moderation.arrived(p);
    if (!forced) tell(p, "Teleported.");
  }

  public void warp(ServerPlayer p, String name) throws Exception {
    teleport(p, accessibleWarp(p, name).point, false);
  }

  public void portal(ServerPlayer p, Model.Portal portal) throws Exception {
    if (portal.warp == null || portal.warp.isEmpty())
      throw new IllegalArgumentException("Portal destination is not set.");
    Warp warp = accessibleWarp(p, portal.warp);
    teleport(p, warp.point, true, new PortalTransit(portal.id, portal.warp, point(p), warp.point));
  }

  private void validatePortal(ServerPlayer p, PortalTransit transit) {
    Model.Portal portal = app.storage.state().portals.get(transit.id);
    if (!app.settings.portals
        || portal == null
        || !transit.warp.equals(portal.warp)
        || !transit.origin.dimension.equals(portal.dimension))
      throw new IllegalArgumentException("Portal changed. Enter it again.");
    if (!point(p).dimension.equals(transit.origin.dimension))
      throw new IllegalArgumentException("Portal travel cancelled because you changed dimension.");
    ServerLevel source = level(transit.origin);
    BlockPos pos = BlockPos.containing(transit.origin.x, transit.origin.y, transit.origin.z);
    if (source == null
        || !app.compat.access(p, portal.access, source, pos)
        || !app.compat.admin(p)
            && !app.regions.allowed(source, pos, Flag.TELEPORT_OUT, app.settings))
      throw new IllegalArgumentException(app.settings.portalDenied);
    Warp warp = accessibleWarp(p, transit.warp);
    if (BackHistory.different(warp.point, transit.point))
      throw new IllegalArgumentException("Portal destination changed. Enter it again.");
  }

  private Warp accessibleWarp(ServerPlayer p, String name) {
    if (app.moderation != null && app.moderation.banned(p, "warpban"))
      throw new IllegalArgumentException("You cannot use warps right now.");
    Warp w = app.storage.state().warps.get(name);
    if (w == null) throw new IllegalArgumentException("Unknown warp: " + name);
    ServerLevel l = level(w.point);
    if (l == null
        || !app.compat.access(p, w.access, l, BlockPos.containing(w.point.x, w.point.y, w.point.z)))
      throw new IllegalArgumentException(app.settings.denied);
    return w;
  }

  public void request(ServerPlayer from, ServerPlayer to, boolean here) {
    app.combat.requireTravel(from);
    if (Vanish.hidden(from.getUUID()) || !Vanish.canSee(from, to))
      throw new IllegalArgumentException("Player is offline or messaging is unavailable");
    if (from == to) throw new IllegalArgumentException("Choose another player.");
    PlayerData target = app.storage.player(to.getUUID());
    if (target == null
        || !target.requestsEnabled
        || target.ignored.contains(from.getUUID().toString()))
      throw new IllegalArgumentException("That player is not accepting requests.");
    if (!app.compat.admin(from) && requestCooldowns.getOrDefault(from.getUUID(), 0L) > now())
      throw new IllegalArgumentException("Request cooldown is active.");
    Request existing = requests.get(to.getUUID());
    if (existing != null && existing.expiry > now())
      throw new IllegalArgumentException("That player already has a pending request.");
    requests.entrySet().removeIf(e -> e.getValue().from.equals(from.getUUID()));
    Request request =
        new Request(from.getUUID(), to.getUUID(), here, now() + app.settings.requestExpiry * 1000L);
    requests.put(to.getUUID(), request);
    requestCooldowns.put(from.getUUID(), now() + app.settings.requestCooldown * 1000L);
    tell(
        to,
        from.getGameProfile().getName()
            + (here ? " requests that you teleport to them." : " wants to teleport to you."));
    to.sendSystemMessage(
        Component.literal("[ACCEPT] ")
            .withStyle(
                s ->
                    s.withColor(net.minecraft.ChatFormatting.GREEN)
                        .withClickEvent(
                            new ClickEvent(
                                ClickEvent.Action.RUN_COMMAND, "/ffa tpaccept " + request.token)))
            .append(
                Component.literal("[DECLINE]")
                    .withStyle(
                        s ->
                            s.withColor(net.minecraft.ChatFormatting.RED)
                                .withClickEvent(
                                    new ClickEvent(
                                        ClickEvent.Action.RUN_COMMAND,
                                        "/ffa tpdeny " + request.token)))));
    tell(from, "Request sent.");
  }

  public void answer(ServerPlayer p, boolean accept) throws Exception {
    answer(p, accept, null);
  }

  public void answer(ServerPlayer p, boolean accept, UUID token) throws Exception {
    Request r = requests.get(p.getUUID());
    if (r == null || r.expiry < now()) {
      requests.remove(p.getUUID());
      throw new IllegalArgumentException("No unexpired request.");
    }
    if (token != null && !token.equals(r.token))
      throw new IllegalArgumentException(
          "That request button is stale. Use the current request message.");
    requests.remove(p.getUUID());
    ServerPlayer from = app.server.getPlayerList().getPlayer(r.from);
    if (from == null || !Vanish.canSee(p, from))
      throw new IllegalArgumentException("Requesting player is offline.");
    if (!accept) {
      tell(from, "Request declined.");
      return;
    }
    PlayerData prefs = app.storage.player(p.getUUID());
    if (!prefs.requestsEnabled || prefs.ignored.contains(from.getUUID().toString()))
      throw new IllegalArgumentException("Request blocked by current privacy preferences.");
    teleport(r.here ? p : from, point(r.here ? from : p), false);
  }

  void cancelForCombat(ServerPlayer p) {
    UUID id = p.getUUID();
    boolean removed = waiting.remove(id) != null;
    removed |= loading.remove(id) != null;
    removed |=
        requests
            .entrySet()
            .removeIf(e -> e.getValue().from.equals(id) || e.getValue().to.equals(id));
    if (removed) tell(p, "Teleport cancelled: you were hit by a player.");
  }

  public void cancel(ServerPlayer p) {
    cancel(p, true);
  }

  public void cancel(ServerPlayer p, boolean notify) {
    boolean removed = waiting.remove(p.getUUID()) != null;
    removed |= loading.remove(p.getUUID()) != null;
    removed |= requests.entrySet().removeIf(e -> e.getValue().from.equals(p.getUUID()));
    if (notify) tell(p, removed ? "Cancelled." : "Nothing pending.");
  }

  public void home(ServerPlayer p, String name, boolean set, boolean delete) throws Exception {
    var savedHomes = app.storage.player(p.getUUID()).homes;
    String existing =
        savedHomes.containsKey(name)
            ? name
            : savedHomes.keySet().stream()
                .filter(k -> k.equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    if (!set && !delete) {
      Point pt = existing == null ? null : savedHomes.get(existing);
      if (pt == null) throw new IllegalArgumentException("Unknown home.");
      teleport(p, pt, false);
      return;
    }
    Regions.checkName(name);
    if (set) {
      if (!app.compat.admin(p) && !app.settings.homeDimensions.contains(point(p).dimension))
        throw new IllegalArgumentException("Homes are disabled in this dimension.");
      if (!app.compat.admin(p)
          && !app.regions.allowed(
              p.serverLevel(), p.blockPosition(), Flag.HOME_CREATION, app.settings))
        throw new IllegalArgumentException("Homes cannot be created here.");
      if (!app.compat.admin(p)
          && existing == null
          && app.storage.player(p.getUUID()).homes.size()
              >= app.compat.homeLimit(p, app.settings.homeMax)
          && !app.compat.permission(p, "ffa.homes.unlimited"))
        throw new IllegalArgumentException("Home limit reached.");
      String error = validate(p, point(p));
      if (error != null) throw new IllegalArgumentException(error);
    } else if (existing == null) throw new IllegalArgumentException("Unknown home.");
    app.storage.update(
        s -> {
          var homes = s.players.get(p.getUUID().toString()).homes;
          if (existing != null) homes.remove(existing);
          if (!delete) homes.put(name, point(p));
        });
    tell(p, delete ? "Home deleted." : "Home set.");
  }

  public void random(ServerPlayer p) throws Exception {
    if (!app.settings.rtpDimensions.contains(point(p).dimension))
      throw new IllegalArgumentException("Random teleport disabled in this dimension.");
    for (int i = 0; i < app.settings.rtpAttempts; i++) {
      int
          x =
              p.blockPosition().getX()
                  + p.getRandom().nextInt(app.settings.rtpRadius * 2 + 1)
                  - app.settings.rtpRadius,
          z =
              p.blockPosition().getZ()
                  + p.getRandom().nextInt(app.settings.rtpRadius * 2 + 1)
                  - app.settings.rtpRadius;
      var pos = new BlockPos(x, p.blockPosition().getY(), z);
      if (!p.serverLevel().hasChunkAt(pos)) continue;
      int y = p.serverLevel().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
      Point d = new Point(point(p).dimension, x + .5, y, z + .5, p.getYRot(), p.getXRot());
      if (app.regions.protectedAt(p.serverLevel(), BlockPos.containing(d.x, d.y, d.z), app.settings)
          || app.compat.inSettlement(p.serverLevel(), BlockPos.containing(d.x, d.y, d.z))
          || validate(p, d) != null) continue;
      teleport(p, d, false);
      return;
    }
    throw new IllegalArgumentException(
        "No safe loaded wilderness destination found within the search limit.");
  }

  @SubscribeEvent
  public void tick(ServerTickEvent.Post e) {
    long time = now();
    for (var entry : new ArrayList<>(loading.entrySet())) {
      ServerPlayer player = app.server.getPlayerList().getPlayer(entry.getKey());
      Loading task = entry.getValue();
      if (player == null) {
        loading.remove(entry.getKey());
        continue;
      }
      if (time > task.expiry) {
        loading.remove(entry.getKey());
        tell(player, "Destination loading timed out.");
        continue;
      }
      if (!task.future.isDone()) continue;
      loading.remove(entry.getKey());
      try {
        if (task.portal != null) validatePortal(player, task.portal);
        if (task.portal == null
            && app.settings.cancelMove
            && (!point(player).dimension.equals(task.origin.dimension)
                || player
                        .position()
                        .distanceToSqr(new Vec3(task.origin.x, task.origin.y, task.origin.z))
                    > .01))
          throw new IllegalArgumentException("Teleport cancelled because you moved.");
        var saved = task.future.join();
        if (saved.isEmpty()
            || !Set.of("minecraft:full", "full").contains(saved.get().getString("Status")))
          throw new IllegalArgumentException(
              "Destination has no fully generated saved chunk; refusing terrain generation.");
        ServerLevel target = level(task.point);
        if (target == null)
          throw new IllegalArgumentException("Destination dimension no longer exists.");
        target.getChunk(BlockPos.containing(task.point.x, task.point.y, task.point.z));
        teleport(player, task.point, task.instant, task.portal, task.allowWater);
      } catch (Exception ex) {
        tell(player, ex.getMessage());
      }
      break;
    }
    var due = new ArrayList<>(waiting.entrySet());
    for (var entry : due) {
      ServerPlayer p = app.server.getPlayerList().getPlayer(entry.getKey());
      Waiting w = entry.getValue();
      if (p == null) {
        waiting.remove(entry.getKey());
        continue;
      }
      if (app.settings.cancelMove
          && (!point(p).dimension.equals(w.origin.dimension)
              || p.position().distanceToSqr(new Vec3(w.origin.x, w.origin.y, w.origin.z)) > .01)) {
        waiting.remove(entry.getKey());
        tell(p, "Teleport cancelled because you moved.");
        continue;
      }
      if (time >= w.due) {
        waiting.remove(entry.getKey());
        try {
          execute(p, w.point, null, w.allowWater);
        } catch (Exception ex) {
          tell(p, ex.getMessage());
        }
      }
    }
    if (app.server.getTickCount() % 200 == 0)
      requests.entrySet().removeIf(x -> x.getValue().expiry < time);
  }

  @SubscribeEvent
  public void logout(PlayerEvent.PlayerLoggedOutEvent e) {
    UUID id = e.getEntity().getUUID();
    waiting.remove(id);
    loading.remove(id);
    requests.entrySet().removeIf(x -> x.getValue().from.equals(id) || x.getValue().to.equals(id));
    cooldowns.remove(id);
    requestCooldowns.remove(id);
    portalCooldowns.remove(id);
    portalContacts.remove(id);
  }

  @SubscribeEvent
  public void respawn(PlayerRespawnPositionEvent e) {
    if (e.isFromEndFight()
        || app.settings.respawn.equals("vanilla")
        || app.storage.state().spawn == null) return;
    if (app.settings.respawn.equals("bed_first")
        && !e.getOriginalDimensionTransition().missingRespawnBlock()
        && ((ServerPlayer) e.getEntity()).getRespawnPosition() != null) return;
    ServerPlayer p = (ServerPlayer) e.getEntity();
    Point d = app.storage.state().spawn;
    if (validate(p, d) != null) {
      Administration.LOG.warn(
          "FFA respawn fallback unavailable; retaining vanilla destination for {}", p.getUUID());
      return;
    }
    e.setDimensionTransition(
        new DimensionTransition(
            level(d),
            new Vec3(d.x, d.y, d.z),
            Vec3.ZERO,
            d.yaw,
            d.pitch,
            DimensionTransition.DO_NOTHING));
    e.setCopyOriginalSpawnPosition(true);
  }

  public static void tell(ServerPlayer p, String message) {
    p.sendSystemMessage(Component.literal(message == null ? "Operation failed." : message));
  }
}
