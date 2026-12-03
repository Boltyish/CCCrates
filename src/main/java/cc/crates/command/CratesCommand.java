package cc.crates.command;

import cc.crates.api.GrantResult;
import cc.crates.api.RewardRealm;
import cc.crates.bukkit.CrateController;
import cc.crates.bukkit.ItemFactory;
import cc.crates.bukkit.Msg;
import cc.crates.bukkit.PlacementStore;
import cc.crates.catalog.CrateDefinition;
import cc.crates.integration.CrazyCratesScanner;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import cc.crates.service.CrateService;
import cc.crates.service.ProducerManager;
import cc.crates.service.Settings;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** /crates (alias /crate). Players get GUI + redemption; admin sub-commands need cccrates.admin (default: nobody). */
public final class CratesCommand implements TabExecutor {
    private final Plugin plugin;
    private final CrateController controller;
    private final CrateService service;
    private final ProducerManager producers;
    private final PlacementStore placements;
    private final Supplier<Settings> settings;
    private final Supplier<List<String>> reload;
    private final Supplier<List<String>> status;
    private final java.util.function.Function<Player, Block> targetBlock;

    public CratesCommand(Plugin plugin, CrateController controller, ProducerManager producers, PlacementStore placements,
                         Supplier<Settings> settings, Supplier<List<String>> reload, Supplier<List<String>> status) {
        this(plugin, controller, producers, placements, settings, reload, status, p -> p.getTargetBlockExact(6));
    }

    /** @param targetBlock which block the admin is looking at (seam for tests; the default is 6 blocks of line of sight) */
    public CratesCommand(Plugin plugin, CrateController controller, ProducerManager producers, PlacementStore placements,
                         Supplier<Settings> settings, Supplier<List<String>> reload, Supplier<List<String>> status,
                         java.util.function.Function<Player, Block> targetBlock) {
        this.targetBlock = targetBlock;
        this.plugin = plugin;
        this.controller = controller;
        this.service = controller.service();
        this.producers = producers;
        this.placements = placements;
        this.settings = settings;
        this.reload = reload;
        this.status = status;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("admin")) {
            // The server console is the owner by definition; a default-false permission is otherwise never granted to it.
            boolean console = sender instanceof org.bukkit.command.ConsoleCommandSender
                    || sender instanceof org.bukkit.command.RemoteConsoleCommandSender;
            if (!console && !sender.hasPermission("cccrates.admin")) {
                Msg.bad(sender, "You do not have permission.");
                return true;
            }
            admin(sender, Arrays.copyOfRange(args, 1, args.length));
            return true;
        }
        if (!(sender instanceof Player p)) {
            Msg.bad(sender, "Players only (admin tools: /crates admin).");
            return true;
        }
        switch (sub) {
            case "", "menu" -> controller.openMain(p, 0);
            case "preview" -> {
                if (!p.hasPermission("cccrates.preview")) {
                    return deny(p);
                }
                if (args.length < 2) {
                    Msg.send(p, "Usage: /crates preview <crate>");
                } else {
                    controller.openPreview(p, args[1].toLowerCase(Locale.ROOT));
                }
            }
            case "keys" -> keys(p);
            case "open" -> {
                if (args.length < 2) {
                    Msg.send(p, "Usage: /crates open <crate>");
                } else {
                    controller.open(p, args[1].toLowerCase(Locale.ROOT));
                }
            }
            case "claim" -> controller.claimPending(p);
            case "pending" -> controller.openPending(p);
            case "guaranteed" -> guaranteed(p, args);
            default -> Msg.send(p, "Try /crates, /crates preview <crate>, /crates keys, /crates open <crate>, /crates claim, /challenges");
        }
        return true;
    }

    private boolean deny(CommandSender s) {
        Msg.bad(s, "You do not have permission.");
        return true;
    }

    private void keys(Player p) {
        Optional<Scope> sc = controller.requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        service.balances(scope).thenAccept(map -> controller.sync(() -> {
            if (!controller.realms().mayRedeem(p, scope)) {
                return;
            }
            List<String> rows = new ArrayList<>();
            for (CrateDefinition d : service.catalog().forRealm(scope.realm())) {
                int n = map.getOrDefault(d.id(), 0);
                if (n > 0) {
                    rows.add(ChatColor.GOLD + d.name() + ChatColor.GRAY + " x" + ChatColor.YELLOW + n);
                }
            }
            Msg.send(p, rows.isEmpty() ? "You have no keys right now." : "Your keys: " + String.join(ChatColor.GRAY + ", ", rows));
        }));
    }

    private void guaranteed(Player p, String[] args) {
        if (!settings.get().guaranteedOption()) {
            Msg.send(p, "The guaranteed-reward option is not enabled on this server.");
            return;
        }
        Optional<Scope> sc = controller.requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        if (args.length < 2) {
            service.guaranteedPreference(sc.get()).thenAccept(on -> controller.sync(() ->
                    Msg.send(p, "Guaranteed selection is " + (on ? "ON" : "OFF") + ". Use /crates guaranteed on|off.")));
            return;
        }
        boolean on = args[1].equalsIgnoreCase("on");
        service.setGuaranteedPreference(sc.get(), on).thenRun(() -> controller.sync(() ->
                Msg.ok(p, "Guaranteed selection " + (on ? "enabled" : "disabled") + ".")));
    }

    // ------------------------------------------------------------------------------------------ admin

    private void admin(CommandSender s, String[] a) {
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> status.get().forEach(l -> Msg.send(s, l));
            case "reload" -> reload.get().forEach(l -> Msg.send(s, l));
            case "realm" -> realmInfo(s);
            case "place" -> place(s, a);
            case "remove" -> remove(s);
            case "list" -> list(s);
            case "givekey" -> giveKey(s, a);
            case "takekey" -> takeKey(s, a);
            case "balance" -> balance(s, a);
            case "audit" -> audit(s, a);
            case "uncertain" -> uncertain(s, a);
            case "scan" -> scan(s);
            default -> Msg.send(s, "Admin: status, reload, realm, place <crate>, remove, list, givekey <player> <crate> [n] [override] [event=<id>], "
                    + "takekey <player> <crate> [n], balance <player>, audit <player>, uncertain [list|resolve <id> delivered|pending|void], scan");
        }
    }

    private void realmInfo(CommandSender s) {
        controller.realms().diagnostics().forEach(l -> Msg.send(s, l));
        Msg.send(s, "Auth: " + controller.realms().auth().describe() + " | Groups: " + controller.realms().groups().describe());
        Msg.send(s, ChatColor.GOLD + "Loaded worlds (name | uuid | MyWorlds group):");
        for (World w : Bukkit.getWorlds()) {
            Msg.send(s, " " + Msg.plain(w.getName()) + " | " + w.getUID() + " | "
                    + controller.realms().groups().groupOf(w.getName()).orElse("unknown"));
        }
    }

    private void place(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) {
            Msg.bad(s, "In-game only.");
            return;
        }
        if (a.length < 2) {
            Msg.send(s, "Usage: /crates admin place <crate> (look at the block)");
            return;
        }
        CrateDefinition d = service.catalog().get(a[1].toLowerCase(Locale.ROOT));
        Block b = targetBlock.apply(p);
        if (d == null || b == null || b.getType().isAir()) {
            Msg.bad(s, "Unknown crate, or no block in view.");
            return;
        }
        Optional<Scope> sc = controller.realms().scopeOf(p);
        if (sc.isEmpty() || sc.get().realm() != d.realm()) {
            Msg.bad(s, "You must stand in a verified " + d.realm().id() + " world to place a " + d.realm().id() + " crate.");
            return;
        }
        PlacementStore.Placement pl = new PlacementStore.Placement(
                new PlacementStore.Key(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()), d.realm(), d.id());
        placements.add(pl, Msg.plain(s.getName())).thenAccept(ok -> controller.sync(() -> {
            Msg.send(s, ok ? "Placed " + d.name() + " crate at the target block." : "A crate is already placed there.");
            service.auditEvent(d.realm(), null, s.getName(), "PLACEMENT_ADD", d.id() + "@" + pl.key());
        }));
    }

    private void remove(CommandSender s) {
        if (!(s instanceof Player p)) {
            Msg.bad(s, "In-game only.");
            return;
        }
        Block b = targetBlock.apply(p);
        if (b == null) {
            Msg.bad(s, "No block in view.");
            return;
        }
        PlacementStore.Key key = new PlacementStore.Key(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        placements.remove(key).thenAccept(ok -> controller.sync(() -> {
            Msg.send(s, ok ? "Crate placement removed." : "No crate placed on that block.");
            if (ok) {
                service.auditEvent(null, null, s.getName(), "PLACEMENT_REMOVE", key.toString());
            }
        }));
    }

    private void list(CommandSender s) {
        List<PlacementStore.Placement> all = placements.all();
        Msg.send(s, all.size() + " placement(s)");
        for (PlacementStore.Placement p : all) {
            Msg.send(s, " " + p.crateId() + " [" + p.realm().id() + "] " + p.key().world() + " " + p.key().x() + "," + p.key().y() + "," + p.key().z());
        }
    }

    /** Verified-username resolution only: unknown or ambiguous names are refused, raw UUIDs are not accepted. */
    private void withAccount(CommandSender s, String name, java.util.function.Consumer<CrateService.AccountRef> then) {
        service.resolveName(name).thenAccept(ref -> controller.sync(() -> {
            if (ref.isEmpty()) {
                Msg.bad(s, "Unknown or ambiguous player. They must have logged in (authenticated) at least once.");
            } else {
                then.accept(ref.get());
            }
        }));
    }

    private void giveKey(CommandSender s, String[] a) {
        if (a.length < 3) {
            Msg.send(s, "Usage: /crates admin givekey <player> <crate> [n] [override] [event=<id>]");
            return;
        }
        CrateDefinition d = service.catalog().get(a[2].toLowerCase(Locale.ROOT));
        int n = 1;
        boolean override = false;
        String event = null;
        for (int i = 3; i < a.length; i++) {
            String x = a[i].toLowerCase(Locale.ROOT);
            if (x.equals("override")) {
                override = true;
            } else if (x.startsWith("event=")) {
                event = x.substring(6);
            } else {
                try {
                    n = Integer.parseInt(x);
                } catch (NumberFormatException e) {
                    Msg.bad(s, "Not a number: " + Msg.plain(x));
                    return;
                }
            }
        }
        if (d == null || n < 1 || n > 5) {
            Msg.bad(s, "Unknown crate, or count outside 1..5.");
            return;
        }
        final boolean ov = override;
        final int count = n;
        final String scopeId = event;
        withAccount(s, a[1], ref -> producers.adminGrant(Msg.plain(s.getName()), ref.account(), d.realm(), d.id(), count, scopeId, ov)
                .thenAccept(r -> controller.sync(() -> Msg.send(s, describe(r, ref.name(), d, count)))));
    }

    private static String describe(GrantResult r, String name, CrateDefinition d, int n) {
        return switch (r.status()) {
            case GRANTED -> ChatColor.GREEN + "Granted " + n + "x " + d.name() + " to " + name + ".";
            case ALREADY_GRANTED -> "Already applied.";
            case CAP_REACHED -> ChatColor.RED + "Cap reached (" + d.cap() + "): " + r.detail();
            case UNAVAILABLE -> ChatColor.RED + "Unavailable: " + r.detail();
            case DENIED -> ChatColor.RED + "Denied: " + r.detail();
        };
    }

    private void takeKey(CommandSender s, String[] a) {
        if (a.length < 3) {
            Msg.send(s, "Usage: /crates admin takekey <player> <crate> [n]");
            return;
        }
        CrateDefinition d = service.catalog().get(a[2].toLowerCase(Locale.ROOT));
        int n = 1;
        if (a.length > 3) {
            try {
                n = Integer.parseInt(a[3]);
            } catch (NumberFormatException e) {
                Msg.bad(s, "Not a number.");
                return;
            }
        }
        if (d == null || n < 1) {
            Msg.bad(s, "Unknown crate or bad count.");
            return;
        }
        final int count = n;
        withAccount(s, a[1], ref -> service.adminTake(ref.account(), d.realm(), d.id(), count, Msg.plain(s.getName()))
                .thenAccept(ok -> controller.sync(() -> Msg.send(s, ok ? "Took " + count + "x " + d.name() + " from " + ref.name()
                        + " (cap usage is not refunded)." : "Not enough keys."))));
    }

    private void balance(CommandSender s, String[] a) {
        if (a.length < 2) {
            Msg.send(s, "Usage: /crates admin balance <player>");
            return;
        }
        withAccount(s, a[1], ref -> {
            for (RewardRealm realm : RewardRealm.values()) {
                service.balances(new Scope(ref.account(), realm)).thenAccept(map -> controller.sync(() -> {
                    String txt = map.entrySet().stream().filter(e -> e.getValue() > 0)
                            .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
                    Msg.send(s, ref.name() + " [" + realm.id() + "]: " + (txt.isEmpty() ? "no keys" : txt));
                }));
            }
        });
    }

    private void audit(CommandSender s, String[] a) {
        if (a.length < 2) {
            Msg.send(s, "Usage: /crates admin audit <player>");
            return;
        }
        withAccount(s, a[1], ref -> service.recentAudit(ref.account(), 10).thenAccept(lines -> controller.sync(() -> {
            Msg.send(s, "Last " + lines.size() + " audit entries for " + ref.name() + ":");
            lines.forEach(l -> Msg.send(s, " " + Msg.plain(l)));
        })));
    }

    private void uncertain(CommandSender s, String[] a) {
        if (a.length >= 4 && a[1].equalsIgnoreCase("resolve")) {
            Claim.State target = switch (a[3].toLowerCase(Locale.ROOT)) {
                case "delivered" -> Claim.State.DELIVERED;
                case "pending" -> Claim.State.PENDING;
                case "void" -> Claim.State.VOID;
                default -> null;
            };
            if (target == null) {
                Msg.bad(s, "Target must be delivered, pending or void.");
                return;
            }
            service.resolveUncertain(a[2], target, Msg.plain(s.getName())).thenAccept(ok -> controller.sync(() ->
                    Msg.send(s, ok ? "Claim " + Msg.plain(a[2]) + " set to " + target + "." : "No such UNCERTAIN claim.")));
            return;
        }
        service.uncertainClaims().thenAccept(list -> controller.sync(() -> {
            Msg.send(s, list.size() + " UNCERTAIN claim(s). Verify in-game inventory/logs before resolving.");
            for (Claim c : list) {
                Msg.send(s, " " + c.id() + " " + c.realm().id() + " " + c.crateId() + " "
                        + String.join(", ", ItemFactory.describe(c.outcome())));
            }
        }));
    }

    private void scan(CommandSender s) {
        File folder = new File(plugin.getDataFolder().getParentFile(), "CrazyCrates");
        CrazyCratesScanner.Report r = CrazyCratesScanner.scan(folder);
        r.lines().forEach(l -> Msg.send(s, l));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        String cur = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        boolean admin = sender.hasPermission("cccrates.admin");
        if (args.length == 1) {
            out.addAll(List.of("menu", "preview", "keys", "open", "claim", "pending", "guaranteed"));
            if (admin) {
                out.add("admin");
            }
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("preview") || args[0].equalsIgnoreCase("open"))) {
            out.addAll(service.catalog().all().keySet());
        } else if (admin && args[0].equalsIgnoreCase("admin")) {
            if (args.length == 2) {
                out.addAll(List.of("status", "reload", "realm", "place", "remove", "list", "givekey", "takekey", "balance", "audit", "uncertain", "scan"));
            } else if (args.length == 3 && args[1].equalsIgnoreCase("place")) {
                out.addAll(service.catalog().all().keySet());
            } else if (args.length == 3 && List.of("givekey", "takekey", "balance", "audit").contains(args[1].toLowerCase(Locale.ROOT))) {
                Bukkit.getOnlinePlayers().forEach(pl -> out.add(pl.getName()));
            } else if (args.length == 4 && List.of("givekey", "takekey").contains(args[1].toLowerCase(Locale.ROOT))) {
                out.addAll(service.catalog().all().keySet());
            }
        }
        return out.stream().filter(x -> x.toLowerCase(Locale.ROOT).startsWith(cur)).sorted().collect(Collectors.toList());
    }
}
