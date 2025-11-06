package com.example.crash;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class CrashPlugin extends JavaPlugin {

    private Economy econ;
    private final SecureRandom rng = new SecureRandom();

    private volatile boolean roundRunning = false;
    private volatile double multiplier = 1.0;
    private volatile double crashPoint = 1.0;

    private final Map<UUID, Double> betAmounts = new ConcurrentHashMap<>();
    private final Map<UUID, Double> cashedOutMultiplier = new ConcurrentHashMap<>();

    private long roundIntervalSeconds = 30;
    private long buildUpMillis = 5000;
    private long tickMillis = 500;
    private double tickIncreaseFactor = 0.1;
    private double houseEdge = 0.01;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        reloadPluginConfig();

        if (!setupEconomy()) {
            getLogger().severe("Vault or an economy plugin not found! Disabling plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        startRoundScheduler();
        getLogger().info("CrashPlugin enabled.");
    }

    private void reloadPluginConfig() {
        reloadConfig();
        roundIntervalSeconds = getConfig().getLong("round-interval-seconds", 30);
        buildUpMillis = getConfig().getLong("build-up-millis", 5000);
        tickMillis = getConfig().getLong("tick-millis", 500);
        tickIncreaseFactor = getConfig().getDouble("tick-increase-factor", 0.1);
        houseEdge = getConfig().getDouble("house-edge", 0.01);
    }

    @Override
    public void onDisable() {
        getLogger().info("CrashPlugin disabled.");
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) {
            return false;
        }
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            return false;
        }
        econ = rsp.getProvider();
        return econ != null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("crash")) {
            if (args.length == 0) {
                sender.sendMessage(color("&6/crash bet <amount> &7- place a bet for the current round"));
                sender.sendMessage(color("&6/crash cashout &7- cash out your current bet"));
                sender.sendMessage(color("&6/crash status &7- show current multiplier & round status"));
                sender.sendMessage(color("&6/crash start &7- (op) force start a round now"));
                return true;
            }

            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("bet")) {
                if (!(sender instanceof Player)) {
                    sender.sendMessage("Only players can bet.");
                    return true;
                }
                Player p = (Player) sender;
                if (!roundRunning) {
                    p.sendMessage(color("&cNo active round. Wait for the next round."));
                    return true;
                }
                if (args.length < 2) {
                    p.sendMessage(color("&cUsage: /crash bet <amount>"));
                    return true;
                }
                double amount;
                try {
                    amount = Double.parseDouble(args[1]);
                    if (amount <= 0) throw new NumberFormatException();
                } catch (NumberFormatException e) {
                    p.sendMessage(color("&cInvalid amount."));
                    return true;
                }
                if (!econ.has(p, amount)) {
                    p.sendMessage(color("&cYou don't have enough money."));
                    return true;
                }
                UUID id = p.getUniqueId();
                if (betAmounts.containsKey(id) && !cashedOutMultiplier.containsKey(id)) {
                    p.sendMessage(color("&cYou already have an active bet this round."));
                    return true;
                }
                econ.withdrawPlayer(p, amount);
                betAmounts.put(id, amount);
                cashedOutMultiplier.remove(id);
                p.sendMessage(color("&aBet placed: &e" + format(amount)));
                return true;

            } else if (sub.equals("cashout")) {
                if (!(sender instanceof Player)) {
                    sender.sendMessage("Only players can cash out.");
                    return true;
                }
                Player p = (Player) sender;
                UUID id = p.getUniqueId();
                if (!betAmounts.containsKey(id)) {
                    p.sendMessage(color("&cYou don't have an active bet this round."));
                    return true;
                }
                if (cashedOutMultiplier.containsKey(id)) {
                    p.sendMessage(color("&cYou already cashed out this round."));
                    return true;
                }
                double bet = betAmounts.get(id);
                double payout = bet * multiplier * (1.0 - houseEdge);
                payout = Math.round(payout * 100.0) / 100.0;
                econ.depositPlayer(p, payout);
                cashedOutMultiplier.put(id, multiplier);
                p.sendMessage(color("&aCashed out at &e" + String.format("%.2fx", multiplier) + "&a. Payout: &e" + format(payout)));
                return true;

            } else if (sub.equals("status")) {
                sender.sendMessage(color("&6Round running: &e" + roundRunning));
                sender.sendMessage(color("&6Multiplier: &e" + String.format("%.2fx", multiplier)));
                sender.sendMessage(color("&6Players betting: &e" + betAmounts.size()));
                return true;

            } else if (sub.equals("start")) {
                if (!sender.hasPermission("crash.start")) {
                    sender.sendMessage(color("&cYou do not have permission."));
                    return true;
                }
                new BukkitRunnable() {
                    public void run() {
                        if (!roundRunning) runRound();
                    }
                }.runTask(this);
                sender.sendMessage(color("&aStarting a round now."));
                return true;
            }
        }
        return false;
    }

    private String format(double amount) {
        try {
            return econ.format(amount);
        } catch (Throwable t) {
            return String.format("%.2f", amount);
        }
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    private void startRoundScheduler() {
        long intervalTicks = roundIntervalSeconds * 20L;
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!roundRunning) {
                runRound();
            }
        }, 20L, intervalTicks);
    }

    private void runRound() {
        roundRunning = true;
        multiplier = 1.0;
        cashedOutMultiplier.clear();
        crashPoint = generateCrashPoint();
        Bukkit.broadcastMessage(color("&a[Crash] New round starting! Place bets now with &e/crash bet <amount>&a."));
        new BukkitRunnable() {
            public void run() {
                new BukkitRunnable() {
                    public void run() {
                        if (multiplier >= crashPoint) {
                            multiplier = crashPoint;
                            broadcastCrash();
                            finishRound();
                            cancel();
                            return;
                        }
                        double increment = multiplier * tickIncreaseFactor;
                        double newMultiplier = multiplier + increment;
                        multiplier = newMultiplier;
                        String msg = color("&6[Crash] &e" + String.format("%.2fx", multiplier) + " &7- type &e/crash cashout &7to cash out!");
                        for (Player p : Bukkit.getOnlinePlayers()) {
                            p.sendActionBar(msg);
                        }
                    }
                }.runTaskTimer(CrashPlugin.this, 0L, Math.max(1L, tickMillis / 50L));
            }
        }.runTaskLater(this, Math.max(1L, buildUpMillis / 50L));
    }

    private void broadcastCrash() {
        Bukkit.broadcastMessage(color("&c[Crash] CRASH! Final multiplier: &e" + String.format("%.2fx", multiplier)));
        if (cashedOutMultiplier.isEmpty()) {
            Bukkit.broadcastMessage(color("&7No winners this round."));
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append(color("&aWinners: "));
            for (Map.Entry<UUID, Double> e : cashedOutMultiplier.entrySet()) {
                Player p = Bukkit.getPlayer(e.getKey());
                if (p != null && p.isOnline()) {
                    sb.append(p.getName()).append(" (").append(String.format("%.2fx", e.getValue())).append(") ");
                } else {
                    sb.append("(").append(e.getKey().toString().substring(0, 8)).append(") ");
                }
            }
            Bukkit.broadcastMessage(sb.toString());
        }
    }

    private void finishRound() {
        betAmounts.clear();
        cashedOutMultiplier.clear();
        roundRunning = false;
        multiplier = 1.0;
    }

    private double generateCrashPoint() {
        double r;
        do {
            r = rng.nextDouble();
        } while (r <= 0.0 || r > 1.0);
        double base = 1.0 / (1.0 - r);
        double adjusted = base * (1.0 - houseEdge * 0.5);
        double cap = getConfig().getDouble("max-multiplier", 1000.0);
        double finalVal = Math.min(adjusted, cap);
        finalVal = Math.round(finalVal * 100.0) / 100.0;
        if (finalVal < 1.0) finalVal = 1.0;
        getLogger().info("Generated crash point: " + finalVal);
        return finalVal;
    }
}
