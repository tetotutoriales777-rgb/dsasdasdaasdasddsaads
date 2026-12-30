package witherandstuff;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

class Boss extends BukkitRunnable {
    private static final int SPAWN_TICKS = 300;      // 15 segundos
    private static final double RANGE = 80;
    private static final double RADIUS = 10;         // círculo de la ráfaga
    private static final double BAR_HEALTH = 1024;

    final Wither wither;
    private final Main plugin;
    private final World world;
    private final Set<UUID> damagers = new HashSet<>();
    private final List<ItemDisplay> heads = new ArrayList<>();
    private final List<Entity> spawned = new ArrayList<>();
    private final Set<BukkitRunnable> tasks = new HashSet<>();

    private int ticks, nextAttack, musicAt;
    private double toughness = 10;
    private boolean fighting, half, enraged, busy, dying, chargeNext = true, ended, hidden, shielded;
    private final List<Entity> guards = new ArrayList<>();

    Boss(Main plugin, Wither wither) {
        this.plugin = plugin;
        this.wither = wither;
        this.world = wither.getWorld();
    }

    void start() {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (ended) return;
            wither.setInvulnerabilityTicks(SPAWN_TICKS);
            wither.getAttribute(Attribute.MAX_HEALTH).setBaseValue(BAR_HEALTH);
            wither.setHealth(BAR_HEALTH / 3);
            wither.setRemoveWhenFarAway(false);
            playMusic("boss");
        }, 1L);
        runTaskTimer(plugin, 2L, 1L);
    }

    @Override public void run() {
        ticks++;
        if (!wither.isValid()) { end(false); return; }
        if (ticks % 20 == 0) wither.getLocation().getChunk().addPluginChunkTicket(plugin);
        if (ticks % 2 == 0) moveHeads();
        if (dying) return;

        if (!fighting) {
            spiral(wither.getLocation(), ticks);
            if (ticks >= SPAWN_TICKS) {
                fighting = true;
                double life = plugin.getConfig().getDouble("vida.base")
                        + plugin.getConfig().getDouble("vida.por-jugador") * players().size();
                toughness = Math.max(1, life / BAR_HEALTH);
                wither.setHealth(BAR_HEALTH);
                summonSkeletons();
                nextAttack = ticks + 100;
            }
            return;
        }

        int loop = plugin.getConfig().getInt("musica.duracion-boss-segundos") * 20;
        if (loop > 0 && ticks - musicAt >= loop) playMusic("boss");

        double fraction = wither.getHealth() / BAR_HEALTH;
        if (!half && fraction <= 0.5) {
            half = true;
            createHeads();
            roar();
        }
        if (!enraged && fraction <= 0.25) {
            enraged = true;
            summonSkeletons();
            roar();
        }
        if (shielded) { holdShield(); return; }
        if (half && !hidden && ticks % (enraged ? 8 : 30) == 0) headShot();

        List<Player> players = players();
        if (!busy && ticks >= nextAttack && !players.isEmpty()) {
            Player target = players.get(ThreadLocalRandom.current().nextInt(players.size()));
            if (chargeNext) hunt(); else barrage(target);
            chargeNext = !chargeNext;
        }
    }

    // ---------- Daño ----------

    void hurt(EntityDamageEvent e, Player attacker) {
        if (e.getCause() == EntityDamageEvent.DamageCause.KILL) return;
        if (shielded) {
            sound(wither.getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.6f);
            e.setCancelled(true);
            return;
        }
        if (!fighting || dying || hidden) { e.setCancelled(true); return; }
        e.setDamage(e.getDamage() / (toughness * (enraged ? 2 : 1)));
        if (attacker != null && e.getFinalDamage() > 0) damagers.add(attacker.getUniqueId());
        if (e.getFinalDamage() >= wither.getHealth()) {
            e.setCancelled(true);
            die();
        }
    }

    /** Daño fijo que ignora armadura (la absorción sí protege). */
    private void hit(Player p, double amount) {
        double absorbed = Math.min(p.getAbsorptionAmount(), amount);
        p.setAbsorptionAmount(p.getAbsorptionAmount() - absorbed);
        double rest = amount - absorbed;
        if (p.getHealth() <= rest) p.damage(10000, wither);
        else {
            p.setHealth(p.getHealth() - rest);
            p.playHurtAnimation(0);
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_HURT, 1f, 1f);
        }
    }

    // ---------- Ataques ----------

    /** Desaparece y embiste por la espalda a cada jugador, uno por uno, en orden al azar. */
    private void hunt() {
        begin();
        List<Player> order = players();
        Collections.shuffle(order);
        Deque<Player> queue = new ArrayDeque<>(order);
        vanish();

        task(new BukkitRunnable() {
            int t, warning, pause = 60;          // la primera vez desaparece 3 segundos
            Location start;
            Vector forward, side;
            final Set<UUID> alreadyHit = new HashSet<>();
            final double length = 18, halfWidth = 3;

            @Override public void run() {
                if (start == null) {             // escondido, esperando
                    if (pause-- > 0) return;
                    Player p = queue.poll();
                    while (p != null && !players().contains(p)) p = queue.poll();
                    if (p == null) { reveal(); finish(this); return; }
                    appearBehind(p);
                    return;
                }
                t++;
                if (t <= warning) {
                    if (t % 4 == 1) rectangle();
                    return;
                }
                double progress = Math.min(1, (t - warning) / 10.0);
                double reached = length * progress;
                Location now = point(start, forward, reached, side, 0).add(0, 0.5, 0);
                now.setDirection(forward);
                wither.teleport(now);
                world.spawnParticle(Particle.EXPLOSION, now, 3, 1, 1, 1);
                sound(now, Sound.ENTITY_WITHER_BREAK_BLOCK, 1f);
                for (Player p : players()) {
                    Vector rel = p.getLocation().toVector().subtract(start.toVector());
                    double along = rel.dot(forward);
                    if (along >= 0 && along <= reached && Math.abs(rel.dot(side)) <= halfWidth
                            && Math.abs(rel.getY()) < 4 && alreadyHit.add(p.getUniqueId())) {
                        hit(p, plugin.getConfig().getDouble("dano.embestida"));
                        p.setVelocity(forward.clone().multiply(1.2).setY(0.6));
                    }
                }
                if (progress >= 1) {
                    start = null;
                    if (!queue.isEmpty()) { vanish(); pause = enraged ? 6 : 14; }
                    else pause = 0;
                }
            }

            private void appearBehind(Player p) {
                Vector look = p.getLocation().getDirection().setY(0);
                if (look.lengthSquared() < 0.01) look = new Vector(1, 0, 0);
                forward = look.normalize();
                side = new Vector(-forward.getZ(), 0, forward.getX());
                start = floor(p.getLocation()).subtract(forward.clone().multiply(7));
                t = 0;
                warning = enraged ? 22 : 30;
                alreadyHit.clear();
                face(start, forward);
                reveal();
                world.spawnParticle(Particle.LARGE_SMOKE, start.clone().add(0, 2, 0), 80, 1, 1.5, 1, 0.05);
                sound(start, Sound.ENTITY_ENDERMAN_TELEPORT, 0.5f);
                sound(start, Sound.BLOCK_BELL_USE, 0.6f);
                p.playSound(p.getLocation(), Sound.ENTITY_WARDEN_SONIC_CHARGE, 1f, 1.4f);
            }

            private void rectangle() {
                for (double d = 0; d <= length; d += 0.7) {
                    red(point(start, forward, d, side, -halfWidth));
                    red(point(start, forward, d, side, halfWidth));
                }
                for (double w = -halfWidth; w <= halfWidth; w += 0.7) {
                    red(point(start, forward, 0, side, w));
                    red(point(start, forward, length, side, w));
                }
            }
        });
    }

    private void vanish() {
        hidden = true;
        world.spawnParticle(Particle.LARGE_SMOKE, wither.getLocation().add(0, 1.5, 0), 80, 1, 1.5, 1, 0.05);
        sound(wither.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 0.7f);
        for (Player p : world.getPlayers()) {
            p.hideEntity(plugin, wither);
            heads.forEach(h -> p.hideEntity(plugin, h));
        }
    }

    private void reveal() {
        if (!hidden) return;
        hidden = false;
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showEntity(plugin, wither);
            heads.forEach(h -> p.showEntity(plugin, h));
        }
    }

    private void barrage(Player target) {
        begin();
        Location center = floor(target.getLocation());
        Location above = center.clone().add(0, 9, 0);
        wither.teleport(above);
        sound(center, Sound.ENTITY_WITHER_AMBIENT, 0.5f);
        sound(center, Sound.BLOCK_BELL_RESONATE, 1f);

        task(new BukkitRunnable() {
            int t;
            @Override public void run() {
                t++;
                if (t % 4 == 1) {
                    for (int i = 0; i < 90; i++) {
                        double a = Math.PI * 2 * i / 90;
                        red(center.clone().add(Math.cos(a) * RADIUS, 0.2, Math.sin(a) * RADIUS));
                    }
                }
                if (t % 20 == 0 && t <= 80) sound(center, Sound.BLOCK_BELL_USE, 0.5f + t / 80f);
                if (t <= 90) return;               // 4.5 s de aviso
                if (t % 2 == 0) {
                    for (int i = 0; i < 4; i++) {
                        double a = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
                        double r = Math.sqrt(ThreadLocalRandom.current().nextDouble()) * RADIUS;
                        skull(center.clone().add(Math.cos(a) * r, 8, Math.sin(a) * r), new Vector(0, -1, 0), "visual");
                    }
                }
                // El golpe llega 1.5 s después de empezar: todavía se puede salir
                if (t == 120) {
                    world.spawnParticle(Particle.EXPLOSION_EMITTER, center, 12, 5, 1, 5);
                    sound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.6f);
                    for (Player p : players()) {
                        Location l = p.getLocation();
                        double dx = l.getX() - center.getX(), dz = l.getZ() - center.getZ();
                        if (dx * dx + dz * dz <= RADIUS * RADIUS && Math.abs(l.getY() - center.getY()) < 7)
                            hit(p, plugin.getConfig().getDouble("dano.rafaga"));
                    }
                }
                if (t >= 140) finish(this);
            }
        });
    }

    private void headShot() {
        List<Player> players = players();
        if (players.isEmpty() || heads.isEmpty()) return;
        ItemDisplay head = heads.get(ThreadLocalRandom.current().nextInt(heads.size()));
        Player p = players.get(ThreadLocalRandom.current().nextInt(players.size()));
        Vector dir = p.getEyeLocation().toVector().subtract(head.getLocation().toVector()).normalize();
        skull(head.getLocation(), dir, "cabeza");
        sound(head.getLocation(), Sound.ENTITY_WITHER_SHOOT, 1.2f);
    }

    private void skull(Location at, Vector dir, String type) {
        world.spawn(at, WitherSkull.class, s -> {
            s.setShooter(wither);
            s.setDirection(dir);
            s.setPersistent(false);
            s.getPersistentDataContainer().set(plugin.skullKey, PersistentDataType.STRING, type);
        });
    }

    private void summonSkeletons() {
        // Corta el ataque en curso y levanta el escudo
        cancelTasks();
        reveal();
        busy = false;
        shielded = true;
        wither.setAI(false);
        sound(wither.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 0.5f);
        for (Player p : players()) {
            for (int i = 0; i < 3; i++) {
                double a = Math.PI * 2 * i / 3 + ThreadLocalRandom.current().nextDouble();
                Location at = floor(p.getLocation().add(Math.cos(a) * 3, 1, Math.sin(a) * 3));
                if (!at.getBlock().isPassable()) at = p.getLocation();
                world.spawnParticle(Particle.SOUL_FIRE_FLAME, at.clone().add(0, 1, 0), 30, 0.3, 0.8, 0.3, 0.02);
                WitherSkeleton guard = world.spawn(at, WitherSkeleton.class, s -> {
                    s.setPersistent(false);
                    s.setRemoveWhenFarAway(false);
                    s.setGlowing(true);
                    s.setTarget(p);
                });
                spawned.add(guard);
                guards.add(guard);
            }
        }
    }

    /** El Wither no ataca ni recibe daño hasta que caigan todos sus skeletons. */
    private void holdShield() {
        guards.removeIf(g -> !g.isValid());
        if (guards.isEmpty()) {
            shielded = false;
            wither.setAI(true);
            nextAttack = ticks + 30;
            sound(wither.getLocation(), Sound.ITEM_SHIELD_BREAK, 0.5f);
            sound(wither.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, 0.5f);
            world.spawnParticle(Particle.EXPLOSION_EMITTER, wither.getLocation(), 3, 1, 1, 1);
            return;
        }
        if (ticks % 4 == 0) {                      // esfera de escudo
            Location c = wither.getLocation().add(0, 1.5, 0);
            for (int ring = 1; ring < 8; ring++) {
                double v = Math.PI * ring / 8;
                for (int i = 0; i < 16; i++) {
                    double a = Math.PI * 2 * i / 16 + ticks * 0.05;
                    world.spawnParticle(Particle.SOUL_FIRE_FLAME, c.clone().add(Math.sin(v) * Math.cos(a) * 3,
                            Math.cos(v) * 3, Math.sin(v) * Math.sin(a) * 3), 1, 0, 0, 0, 0);
                }
            }
        }
        if (ticks % 100 == 0) {                    // trae de vuelta a los que quedaron lejos o atascados
            List<Player> players = players();
            if (players.isEmpty()) return;
            for (Entity g : guards) {
                if (players.stream().noneMatch(p -> p.getLocation().distanceSquared(g.getLocation()) < 24 * 24))
                    g.teleport(players.get(ThreadLocalRandom.current().nextInt(players.size())).getLocation());
            }
        }
    }

    // ---------- Cabezas ----------

    private void createHeads() {
        if (!heads.isEmpty()) return;
        for (int i = 0; i < 5; i++) {
            heads.add(world.spawn(wither.getLocation(), ItemDisplay.class, d -> {
                d.setItemStack(new ItemStack(Material.WITHER_SKELETON_SKULL));
                d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                        new Vector3f(2.2f, 2.2f, 2.2f), new AxisAngle4f()));
                d.setTeleportDuration(2);
                d.setPersistent(false);
            }));
        }
    }

    private void moveHeads() {
        if (heads.isEmpty()) return;
        Location base = wither.getLocation();
        double yaw = Math.toRadians(base.getYaw());
        Vector side = new Vector(Math.cos(yaw), 0, Math.sin(yaw));
        for (int i = 0; i < heads.size(); i++) {
            Location l;
            if (dying) {
                double a = ticks * 0.15 + Math.PI * 2 * i / heads.size();
                l = base.clone().add(Math.cos(a) * 4, 2, Math.sin(a) * 4);
            } else {
                double a = Math.PI * (i + 0.5) / heads.size();   // arco sobre el Wither
                l = base.clone().add(side.clone().multiply(Math.cos(a) * 4.5)).add(0, 3.5 + Math.sin(a) * 2.5, 0);
            }
            l.setYaw(base.getYaw() + 180);
            l.setPitch(0);
            heads.get(i).teleport(l);
        }
    }

    // ---------- Muerte ----------

    private void die() {
        dying = true;
        fighting = false;
        cancelTasks();
        reveal();
        removeSpawned();
        wither.setAI(false);
        wither.setInvulnerable(true);
        wither.setHealth(1);
        createHeads();
        stopMusic("boss");
        playMusic("victoria");

        List<UUID> winners = new ArrayList<>(damagers);
        task(new BukkitRunnable() {
            int t;
            final Map<UUID, ItemDisplay> stars = new HashMap<>();
            @Override public void run() {
                t++;
                Location center = wither.getLocation().add(0, 1.5, 0);
                if (t % 3 == 0) spiral(wither.getLocation(), t * 3);
                if (t % 15 == 0 && t < 120) {
                    world.spawnParticle(Particle.EXPLOSION_EMITTER, center, 1);
                    sound(center, Sound.ENTITY_WITHER_HURT, 0.5f);
                }
                if (t == 120) {
                    for (UUID id : winners) {
                        stars.put(id, world.spawn(center, ItemDisplay.class, d -> {
                            d.setItemStack(new ItemStack(Material.NETHER_STAR));
                            d.setBillboard(Display.Billboard.CENTER);
                            d.setGlowing(true);
                            d.setTeleportDuration(2);
                            d.setPersistent(false);
                        }));
                    }
                    spawned.addAll(stars.values());
                    sound(center, Sound.BLOCK_BEACON_ACTIVATE, 1.5f);
                }
                if (t > 120 && t % 2 == 0) {            // las estrellas vuelan en arco hacia cada uno
                    double k = Math.min(1, (t - 120) / 60.0);
                    stars.forEach((id, star) -> {
                        Player p = Bukkit.getPlayer(id);
                        if (p == null || !p.getWorld().equals(world)) return;
                        Vector from = center.toVector();
                        Vector pos = from.clone().add(p.getEyeLocation().toVector().subtract(from).multiply(k));
                        pos.setY(pos.getY() + Math.sin(Math.PI * k) * 5);
                        star.teleport(pos.toLocation(world));
                        world.spawnParticle(Particle.END_ROD, pos.toLocation(world), 2, 0.1, 0.1, 0.1, 0.01);
                    });
                }
                if (t >= 182) {
                    winners.forEach(plugin::giveStar);
                    world.spawnParticle(Particle.EXPLOSION_EMITTER, center, 8, 2, 2, 2);
                    world.spawnParticle(Particle.TOTEM_OF_UNDYING, center, 400, 1, 1, 1, 0.8);
                    sound(center, Sound.ENTITY_WITHER_DEATH, 0.8f);
                    wither.remove();
                    end(false);
                }
            }
        });
    }

    // ---------- Utilidades ----------

    void end(boolean shutdown) {
        if (ended) return;
        ended = true;
        cancel();
        cancelTasks();
        reveal();
        removeSpawned();
        heads.forEach(Entity::remove);
        heads.clear();
        stopMusic("boss");
        world.removePluginChunkTickets(plugin);
        if (shutdown) {
            if (dying) damagers.forEach(plugin::giveStar);
            wither.remove();
        }
        plugin.bossEnded();
    }

    private void begin() {
        busy = true;
        wither.setAI(false);
    }

    private void finish(BukkitRunnable r) {
        r.cancel();
        tasks.remove(r);
        busy = false;
        wither.setAI(true);
        nextAttack = ticks + (enraged ? 20 : 140);
    }

    private void task(BukkitRunnable r) {
        tasks.add(r);
        r.runTaskTimer(plugin, 1L, 1L);
    }

    private void cancelTasks() {
        tasks.forEach(BukkitRunnable::cancel);
        tasks.clear();
    }

    private void removeSpawned() {
        spawned.forEach(Entity::remove);
        spawned.clear();
    }

    private List<Player> players() {
        List<Player> list = new ArrayList<>();
        for (Player p : world.getPlayers()) {
            if (!p.isDead() && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE)
                    && p.getLocation().distanceSquared(wither.getLocation()) <= RANGE * RANGE) list.add(p);
        }
        return list;
    }

    private void playMusic(String which) {
        musicAt = ticks;
        String key = plugin.getConfig().getString("musica." + which);
        for (Player p : world.getPlayers())
            if (p.getLocation().distanceSquared(wither.getLocation()) <= RANGE * RANGE)
                p.playSound(p, key, SoundCategory.RECORDS, 1f, 1f);
    }

    private void stopMusic(String which) {
        String key = plugin.getConfig().getString("musica." + which);
        for (Player p : Bukkit.getOnlinePlayers()) p.stopSound(key, SoundCategory.RECORDS);
    }

    private void roar() {
        sound(wither.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.5f);
        world.spawnParticle(Particle.EXPLOSION_EMITTER, wither.getLocation(), 5, 2, 2, 2);
    }

    private void sound(Location at, Sound s, float pitch) {
        world.playSound(at, s, 4f, pitch);
    }

    private void red(Location l) {
        world.spawnParticle(Particle.DUST, l, 1, 0, 0, 0, 0, new Particle.DustOptions(Color.RED, 2f), true);
    }

    private void spiral(Location base, int t) {
        for (int i = 0; i < 4; i++) {
            double a = t * 0.2 + Math.PI / 2 * i;
            world.spawnParticle(Particle.SOUL_FIRE_FLAME,
                    base.clone().add(Math.cos(a) * 3, (t % 60) / 15.0, Math.sin(a) * 3), 2, 0, 0, 0, 0);
        }
    }

    private void face(Location start, Vector forward) {
        Location l = start.clone().add(0, 1.5, 0);
        l.setDirection(forward);
        wither.teleport(l);
    }

    private static Location point(Location start, Vector forward, double d, Vector side, double w) {
        return start.clone().add(forward.clone().multiply(d)).add(side.clone().multiply(w)).add(0, 0.2, 0);
    }

    /** Baja hasta encontrar suelo (sirve también en el Nether, con techo). */
    private Location floor(Location from) {
        Location l = from.clone();
        for (int i = 0; i < 12 && l.clone().subtract(0, 1, 0).getBlock().isPassable(); i++) l.subtract(0, 1, 0);
        l.setY(Math.floor(l.getY()));
        return l;
    }
}
