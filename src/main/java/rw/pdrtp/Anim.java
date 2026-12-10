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
 * One teleport, in 3 parts:
 * 1) "loading chunks" while a safe place is searched, 2) title + chat countdown 3..2..1, 3) the player is lifted up with clouds
 * and wind, 4) sent above the target and falls down with a biome title, boss bar and a height counter (Shift = skip).
 * Anything that involves the Nether is a plain teleport (the Nether roof is bedrock).
 */
final class Anim extends BukkitRunnable {
    private enum Phase { SEARCH, COUNT, RISE, WAIT, DROP }

    private final PDRTP pl;
    private final Player p;
    private final World world;
    private final ConfigurationSection cfg;
    private final boolean instant;
    private Phase phase = Phase.SEARCH;
    private int t, ct, dropT, riseT;
    private double riseTop, lastY;
    private double totalDrop;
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

    void start() {
        start = p.getLocation().clone();
        pl.finder().find(world, cfg.getInt("min", 500), cfg.getInt("max", 5000), cfg.getInt("center-x", 0), cfg.getInt("center-z", 0))
                .thenAccept(loc -> {
                    if (loc == null) {
                        failed = true;
                        return;
                    }
                    biome = loc.getBlock().getBiome().getKey().getKey().replace('_', ' ');
                    target = loc;
                });
        started = true;
        runTaskTimer(pl, 0L, 2L);
    }

    boolean dropping() {
        return phase == Phase.RISE || phase == Phase.WAIT || phase == Phase.DROP;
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
        if (phase == Phase.RISE) p.removePotionEffect(PotionEffectType.LEVITATION);
        pl.running.remove(p.getUniqueId());
    }

    /** the teleport is cancelled with a message (only before the player is sent up) */
    void abort(String reasonKey) {
        if (finished || dropping()) return;
        stop();
        p.clearTitle();
        p.sendActionBar(Component.empty());
        pl.play(p, "cancel");
        p.showTitle(Title.title(c("<red><bold>CANCELLED"), c("<gray>" + pl.msg(reasonKey)),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1500), Duration.ofMillis(500))));
    }

    @Override
    public void run() {
        if (finished) return;
        if (!p.isOnline()) {
            stop();
            return;
        }
        t += 2;
        if (phase == Phase.DROP) {
            drop();
            return;
        }
        if (phase == Phase.RISE) {
            rise();
            return;
        }
        if (phase == Phase.WAIT) {
            if (t > 1200) stop();
            return;
        }
        if (!instant && pl.getConfig().getBoolean("cancel-on-move", true)) {
            Location now = p.getLocation();
            if (now.getWorld() != start.getWorld() || Math.hypot(now.getX() - start.getX(), now.getZ() - start.getZ()) > 0.6) {
                abort("moved");
                return;
            }
        }
        if (failed) {
            abort("no-spot");
            return;
        }
        if (phase == Phase.SEARCH) {
            if (target == null) {
                p.sendActionBar(c(pl.msg("loading")));
                if (t > 400) abort("no-spot");
                return;
            }
            if (instant) {
                go();
                return;
            }
            p.sendActionBar(Component.empty());
            phase = Phase.COUNT;
            ct = 0;
            second(secs());
            return;
        }
        ct += 2;
        if (ct % 20 == 0) {
            int left = secs() - ct / 20;
            if (left <= 0) go();
            else second(left);
        }
    }

    private int secs() {
        return Math.max(1, pl.getConfig().getInt("countdown-seconds", 3));
    }

    /** title + subtitle + chat line + tick sound, once per second */
    private void second(int n) {
        String num = String.valueOf(n);
        p.showTitle(Title.title(c(pl.msg("title")), c(pl.msg("subtitle").replace("<n>", num)),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1300), Duration.ofMillis(100))));
        p.sendMessage(c(pl.msg("chat-count").replace("<n>", num)));
        pl.play(p, "count");
    }

    /** the countdown is over: lift the player up (clouds + wind), or go straight to the target when there is no room */
    private void go() {
        World pw = p.getWorld();
        double ceil = (pw.getEnvironment() == World.Environment.NETHER ? pw.getLogicalHeight() : pw.getMaxHeight()) - 3;
        boolean flat = instant || pw.getEnvironment() == World.Environment.NETHER || target.getWorld().getEnvironment() == World.Environment.NETHER;
        double rise = flat ? 0 : Math.min(Math.max(0, pl.getConfig().getInt("rise-height", 100)), ceil - p.getY());
        if (rise < 10) {
            teleportUp();
            return;
        }
        phase = Phase.RISE;
        riseT = 0;
        riseTop = p.getY() + rise;
        lastY = p.getY();
        p.clearTitle();
        p.sendActionBar(Component.empty());
        int amp = (int) Math.max(0, Math.min(250, pl.getConfig().getInt("rise-speed", 30) - 1));
        p.addPotionEffect(new PotionEffect(PotionEffectType.LEVITATION, 20 * 30, amp, false, false, false));
        pl.play(p, "launch");
    }

    /** every 2 ticks while rising: clouds around the screen, wind, and the check for the top */
    private void rise() {
        riseT += 2;
        p.setFallDistance(0f);
        Location e = p.getEyeLocation();
        p.spawnParticle(Particle.CLOUD, e, 70, 1.0, 0.8, 1.0, 0.02);
        p.getWorld().spawnParticle(Particle.CLOUD, p.getLocation(), 8, 0.4, 0.4, 0.4, 0.02);
        if (riseT % 4 == 0) pl.play(p, "rise");
        double y = p.getY();
        boolean stuck = false;
        if (riseT % 20 == 0) {
            stuck = y - lastY < 1.0;
            lastY = y;
        }
        if (y >= riseTop - 1 || stuck || riseT > 400) endRise();
    }

    private void endRise() {
        if (phase != Phase.RISE) return;
        p.removePotionEffect(PotionEffectType.LEVITATION);
        teleportUp();
    }

    /** send the player high above the safe spot, then let them fall down to it */
    private void teleportUp() {
        Location dest = target;
        World w = dest.getWorld();
        double ceiling = (w.getEnvironment() == World.Environment.NETHER ? w.getLogicalHeight() : w.getMaxHeight()) - 3;
        boolean flat = instant || w.getEnvironment() == World.Environment.NETHER || p.getWorld().getEnvironment() == World.Environment.NETHER;
        double drop = flat ? 0 : Math.max(0, pl.getConfig().getInt("drop-height", 120));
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
        pl.protect(p);
        String pretty = biome.toUpperCase(Locale.ROOT);
        int dx = (int) (target.getX() - cfg.getInt("center-x", 0)), dz = (int) (target.getZ() - cfg.getInt("center-z", 0));
        double dist = Math.sqrt((double) dx * dx + (double) dz * dz);
        String how = dist < 2000 ? "close by" : dist < 6000 ? "far" : "far away";
        p.showTitle(Title.title(c(pl.msg("arrive-title").replace("<biome>", pretty)),
                c(pl.msg("arrive-subtitle").replace("<how>", how).replace("<x>", String.valueOf(target.getBlockX()))
                        .replace("<z>", String.valueOf(target.getBlockZ()))),
                Title.Times.times(Duration.ofMillis(400), Duration.ofMillis(3600), Duration.ofMillis(1000))));
        if (totalDrop <= 10) {
            land();
            return;
        }
        String nice = biome.isEmpty() ? "" : Character.toUpperCase(biome.charAt(0)) + biome.substring(1);
        bar = BossBar.bossBar(c(pl.msg("bossbar").replace("<biome>", nice)), 1f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        p.showBossBar(bar);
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
        bar.progress((float) Math.max(0, Math.min(1, alt / totalDrop)));
        p.sendActionBar(c(pl.msg("skip").replace("<n>", String.valueOf((int) alt))));
        if (alt > totalDrop * 0.75) p.spawnParticle(Particle.CLOUD, p.getEyeLocation(), 40, 1.0, 0.8, 1.0, 0.02);
        if (dropT % 6 == 0) pl.play(p, "fall");
    }

    /** Shift pressed: finish the rise, or go straight to the ground while falling */
    void skip() {
        if (phase == Phase.RISE) {
            endRise();
            return;
        }
        if (phase != Phase.DROP) return;
        phase = Phase.WAIT;
        p.setFallDistance(0f);
        p.teleportAsync(target).thenAccept(ok -> Bukkit.getScheduler().runTask(pl, this::land));
    }

    private void land() {
        p.setFallDistance(0f);
        pl.protect(p);
        p.sendActionBar(Component.empty());
        pl.play(p, "land");
        pl.play(p, "land2");
        stop();
    }
}
