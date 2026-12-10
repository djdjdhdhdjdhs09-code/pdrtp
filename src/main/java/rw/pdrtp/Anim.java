package rw.pdrtp;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.time.Duration;
import java.util.Locale;

/**
 * One teleport (same order as the reference video):
 * 1) title "TELEPORTING / SNEAK TO CANCEL TAKEOFF" + countdown in the action bar + yellow boss bar "TAKING OFF FROM ...",
 * 2) the player takes off straight up through the clouds (height counter, "OVER THE CLOUDS"),
 * 3) "LOADING CHUNKS" if the safe place is not found yet, 4) sent above the target, green boss bar "LANDING IN <biome>",
 * 5) falls down (Shift = skip), 6) title "TELEPORTED" + chat line.
 * Anything that involves the Nether (or a roof above the player) is a plain teleport.
 */
final class Anim extends BukkitRunnable {
    private enum Phase { COUNT, RISE, HOVER, WAIT, DROP }

    private final PDRTP pl;
    private final Player p;
    private final World world;
    private final ConfigurationSection cfg;
    private final boolean instant;
    private Phase phase = Phase.COUNT;
    private int t, ct, dropT, riseT, hoverT;
    private double riseTop, riseStart, lastY;
    private double totalDrop;
    private boolean levitating;
    private Location start;
    private volatile Location target;
    private volatile boolean failed;
    private boolean started, finished;
    private String biome = "";
    private BossBar bar;

    Anim(PDRTP pl, Player p, World world, ConfigurationSection cfg) {
        this.pl = pl;
        this.p = p;
        this.world = world;
        this.cfg = cfg;
        this.instant = p.hasPermission("pdrtp.instant");
    }

    private static Component c(String mini) {
        return PDRTP.MM.deserialize(mini);
    }

    private static String label(World w) {
        return switch (w.getEnvironment()) {
            case NETHER -> "THE NETHER";
            case THE_END -> "THE END";
            default -> "THE OVERWORLD";
        };
    }

    private static String nice(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : s.split(" ")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    void start() {
        start = p.getLocation().clone();
        p.sendMessage(c(pl.msg("chat-start")));
        bar = BossBar.bossBar(c(pl.msg("bossbar-up").replace("<world>", label(p.getWorld()))), 0f,
                BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
        p.showBossBar(bar);
        pl.finder().find(world, cfg.getInt("min", 500), cfg.getInt("max", 5000), cfg.getInt("center-x", 0), cfg.getInt("center-z", 0))
                .thenAccept(loc -> {
                    if (loc == null) {
                        failed = true;
                        return;
                    }
                    biome = nice(loc.getBlock().getBiome().getKey().getKey().replace('_', ' '));
                    target = loc;
                });
        started = true;
        runTaskTimer(pl, 0L, 2L);
    }

    boolean dropping() {
        return phase == Phase.RISE || phase == Phase.HOVER || phase == Phase.WAIT || phase == Phase.DROP;
    }

    /** the animation ends (player left, plugin disabled, or landed) */
    void stop() {
        if (finished) return;
        finished = true;
        if (started) {
            try {
                cancel();
            } catch (IllegalStateException ignored) {
            }
        }
        if (bar != null) p.hideBossBar(bar);
        if (levitating) p.removePotionEffect(PotionEffectType.LEVITATION);
        pl.running.remove(p.getUniqueId());
    }

    /** cancelled during the countdown, with a message */
    void abort(String reasonKey) {
        if (finished || phase != Phase.COUNT) return;
        stop();
        cancelled(reasonKey);
    }

    /** cancelled while flying up: the player falls back down without damage */
    private void cancelTakeoff(String reasonKey) {
        if (finished || (phase != Phase.RISE && phase != Phase.HOVER)) return;
        stop();
        p.setFallDistance(0f);
        pl.protect(p, 20);
        cancelled(reasonKey);
    }

    private void cancelled(String reasonKey) {
        p.clearTitle();
        p.sendActionBar(Component.empty());
        pl.play(p, "cancel");
        p.showTitle(Title.title(c("<red><bold>CANCELLED"), c("<gray>" + pl.msg(reasonKey)),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1500), Duration.ofMillis(500))));
    }

    /** Shift pressed */
    void sneak() {
        switch (phase) {
            case COUNT -> abort("sneak");
            case RISE, HOVER -> cancelTakeoff("sneak");
            case DROP -> skip();
            default -> {
            }
        }
    }

    @Override
    public void run() {
        if (finished) return;
        if (!p.isOnline()) {
            stop();
            return;
        }
        t += 2;
        switch (phase) {
            case COUNT -> count();
            case RISE -> rise();
            case HOVER -> hover();
            case DROP -> drop();
            default -> {
                if (t > 3000) stop();
            }
        }
    }

    private int secs() {
        return Math.max(1, pl.getConfig().getInt("countdown-seconds", 3));
    }

    /** title + "3s SHIFT TO CANCEL" in the action bar, and the boss bar slowly fills */
    private void count() {
        if (failed) {
            abort("no-spot");
            return;
        }
        if (!instant && pl.getConfig().getBoolean("cancel-on-move", false)) {
            Location now = p.getLocation();
            if (now.getWorld() != start.getWorld() || Math.hypot(now.getX() - start.getX(), now.getZ() - start.getZ()) > 0.6) {
                abort("moved");
                return;
            }
        }
        int total = instant ? 0 : secs() * 20;
        if (ct == 0 && !instant) {
            p.showTitle(Title.title(c(pl.msg("title")), c(pl.msg("subtitle")),
                    Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(total * 50L + 3000), Duration.ofMillis(500))));
            pl.play(p, "start");
        }
        if (ct >= total) {
            go();
            return;
        }
        if (ct % 20 == 0) {
            p.sendActionBar(c(pl.msg("count-bar").replace("<n>", String.valueOf((total - ct) / 20))));
            pl.play(p, "count");
        }
        bar.progress(Math.min(0.25f, 0.25f * ct / total));
        ct += 2;
    }

    /** the countdown is over: take off, or (Nether / roof above / no room) a plain teleport */
    private void go() {
        World pw = p.getWorld();
        double ceil = pw.getMaxHeight() - 4;
        boolean sky = pw.getHighestBlockYAt(p.getLocation()) <= p.getLocation().getBlockY() + 1;
        boolean flat = instant || !sky || pw.getEnvironment() == World.Environment.NETHER
                || target != null && target.getWorld().getEnvironment() == World.Environment.NETHER
                || world.getEnvironment() == World.Environment.NETHER;
        riseStart = p.getY();
        riseTop = Math.min(ceil, Math.max(riseStart + 100, pl.getConfig().getInt("rise-to-y", 260)));
        if (flat || riseTop - riseStart < 20) {
            enterHoverOrGo(false);
            return;
        }
        phase = Phase.RISE;
        riseT = 0;
        lastY = p.getY();
        p.clearTitle();
        int amp = (int) Math.max(0, Math.min(250, pl.getConfig().getInt("rise-speed", 80) - 1));
        p.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 20 * 30, amp, false, false, false));
        levitating = true;
        pl.play(p, "launch");
    }

    /** every 2 ticks while rising: clouds, wind, height counter, boss bar */
    private void rise() {
        riseT += 2;
        p.setFallDistance(0f);
        p.spawnParticle(Particle.CLOUD, p.getEyeLocation(), 70, 1.0, 0.8, 1.0, 0.02);
        p.getWorld().spawnParticle(Particle.CLOUD, p.getLocation(), 8, 0.4, 0.4, 0.4, 0.02);
        if (riseT % 4 == 0) pl.play(p, "rise");
        double y = p.getY();
        int cloudY = pl.getConfig().getInt("cloud-height", 192);
        String bartxt = y > cloudY ? pl.msg("clouds-bar") : pl.msg("rise-bar").replace("<n>", String.valueOf((int) Math.max(0, y - riseStart)));
        p.sendActionBar(c(bartxt));
        bar.progress((float) Math.max(0.25, Math.min(1.0, 0.25 + 0.75 * (y - riseStart) / Math.max(1, riseTop - riseStart))));
        boolean stuck = false;
        if (riseT % 20 == 0) {
            stuck = y - lastY < 1.0;
            lastY = y;
        }
        if (y >= riseTop - 1 || stuck || riseT > 400) {
            p.removePotionEffect(PotionEffectType.LEVITATION);
            levitating = false;
            enterHoverOrGo(true);
        }
    }

    /** the top is reached (or no takeoff): go on when the safe place is known, else wait with "LOADING CHUNKS" */
    private void enterHoverOrGo(boolean flying) {
        if (target != null) {
            teleportUp();
            return;
        }
        phase = Phase.HOVER;
        hoverT = 0;
        if (flying) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 20 * 30, 0, false, false, false));
            levitating = true;
        }
    }

    private void hover() {
        hoverT += 2;
        p.setFallDistance(0f);
        if (failed || hoverT > 400) {
            cancelTakeoff("no-spot");
            return;
        }
        p.sendActionBar(c(pl.msg("loading")));
        if (target != null) {
            if (levitating) p.removePotionEffect(PotionEffectType.LEVITATION);
            levitating = false;
            teleportUp();
        }
    }

    /** send the player high above the safe spot, then let them fall down to it */
    private void teleportUp() {
        Location dest = target;
        World w = dest.getWorld();
        double ceiling = (w.getEnvironment() == World.Environment.NETHER ? w.getLogicalHeight() : w.getMaxHeight()) - 3;
        boolean flat = instant || w.getEnvironment() == World.Environment.NETHER || p.getWorld().getEnvironment() == World.Environment.NETHER;
        double drop = flat ? 0 : Math.max(0, pl.getConfig().getInt("drop-height", 150));
        double y = Math.min(dest.getY() + drop, ceiling);
        totalDrop = Math.max(0, y - dest.getY());
        Location hi = dest.clone();
        hi.setY(y);
        hi.setYaw(p.getLocation().getYaw());
        hi.setPitch(totalDrop > 10 ? 60f : p.getLocation().getPitch());
        phase = Phase.WAIT;
        p.clearTitle();
        p.sendActionBar(Component.empty());
        p.setFallDistance(0f);
        p.teleportAsync(hi).thenAccept(ok -> Bukkit.getScheduler().runTask(pl, () -> {
            if (!ok || !p.isOnline()) {
                stop();
                return;
            }
            pl.play(p, "teleport");
            arrive();
        }));
    }

    private void arrive() {
        pl.setCooldown(p);
        pl.protect(p, pl.getConfig().getInt("protect-seconds", 5));
        if (totalDrop <= 10) {
            land();
            return;
        }
        bar.color(BossBar.Color.GREEN);
        bar.name(c(pl.msg("bossbar").replace("<biome>", biome)));
        bar.progress(0f);
        dropT = 0;
        phase = Phase.DROP;
    }

    /** every 2 ticks while falling: height counter, boss bar, wind sound, landing check */
    private void drop() {
        dropT += 2;
        p.setFallDistance(0f);
        double alt = p.getY() - target.getY();
        if (alt <= 1.6 || (dropT > 20 && p.isOnGround()) || dropT > 600) {
            land();
            return;
        }
        bar.progress((float) Math.max(0, Math.min(1, 1 - alt / totalDrop)));
        p.sendActionBar(c(pl.msg("skip").replace("<n>", String.valueOf((int) alt)).replace("<biome>", biome)));
        if (alt > totalDrop * 0.75) p.spawnParticle(Particle.CLOUD, p.getEyeLocation(), 40, 1.0, 0.8, 1.0, 0.02);
        if (dropT % 6 == 0) pl.play(p, "fall");
    }

    /** Shift pressed while falling: go straight to the ground */
    private void skip() {
        if (phase != Phase.DROP) return;
        phase = Phase.WAIT;
        p.setFallDistance(0f);
        p.teleportAsync(target).thenAccept(ok -> Bukkit.getScheduler().runTask(pl, this::land));
    }

    private void land() {
        p.setFallDistance(0f);
        pl.protect(p, pl.getConfig().getInt("protect-seconds", 5));
        p.sendActionBar(Component.empty());
        p.showTitle(Title.title(c(pl.msg("done-title")), c(pl.msg("done-subtitle").replace("<biome>", biome.toUpperCase(Locale.ROOT))),
                Title.Times.times(Duration.ofMillis(300), Duration.ofMillis(3000), Duration.ofMillis(1000))));
        p.sendMessage(c(pl.msg("chat-done").replace("<world>", label(target.getWorld()))));
        pl.play(p, "land");
        pl.play(p, "land2");
        stop();
    }
                                                    }
