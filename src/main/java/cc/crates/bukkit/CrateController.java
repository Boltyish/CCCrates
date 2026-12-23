package cc.crates.bukkit;

import cc.crates.api.spi.OneBlockAdapter;
import cc.crates.catalog.CrateDefinition;
import cc.crates.catalog.Outcome;
import cc.crates.gui.Guis;
import cc.crates.gui.GuiHolder;
import cc.crates.integration.OneBlockPolicy;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.Claim;
import cc.crates.service.CrateService;
import cc.crates.service.DeliveryService;
import cc.crates.service.Settings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;

/**
 * Orchestrates GUI, key redemption and delivery on the main thread. Every entry point re-derives the realm scope from
 * live, verified facts; a player outside an eligible realm gets no GUI, no key consumption, no selection and no delivery.
 */
public final class CrateController {
    private final Plugin plugin;
    private final RealmService realms;
    private final CrateService service;
    private final DeliveryService delivery;
    private final Supplier<Settings> settings;
    private final Supplier<OneBlockAdapter> oneblock;
    private final Set<UUID> opening = Collections.synchronizedSet(new HashSet<>());
    private final Map<UUID, Long> deniedLogged = new java.util.concurrent.ConcurrentHashMap<>();

    public CrateController(Plugin plugin, RealmService realms, CrateService service, DeliveryService delivery,
                           Supplier<Settings> settings, Supplier<OneBlockAdapter> oneblock) {
        this.plugin = plugin;
        this.realms = realms;
        this.service = service;
        this.delivery = delivery;
        this.settings = settings;
        this.oneblock = oneblock;
    }

    public RealmService realms() {
        return realms;
    }

    public CrateService service() {
        return service;
    }

    public void sync(Runnable r) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, r);
        }
    }

    /** Scope or a denial message (no GUI, no key use). The denial names its reason and is logged (at most once a minute per player). */
    public Optional<Scope> requireScope(Player p) {
        Optional<Scope> s = realms.scopeOf(p);
        if (s.isEmpty()) {
            String why = realms.denialReason(p).orElse("not eligible right now");
            Msg.bad(p, "Crates are only available in an eligible, verified realm after you have logged in. Head to Survival and try again. (" + why + ")");
            long now = System.currentTimeMillis();
            Long last = deniedLogged.get(p.getUniqueId());
            if (last == null || now - last >= 60_000L) {
                deniedLogged.put(p.getUniqueId(), now);
                plugin.getLogger().info("[realm] denied " + p.getName() + " in '" + p.getWorld().getName() + "': " + why);
            }
        }
        return s;
    }

    /** Why this crate cannot be opened right now by this scope, if it cannot. */
    public Optional<String> lockReason(Scope scope, CrateDefinition d) {
        if (d.realm() != scope.realm()) {
            return Optional.of("Belongs to another realm");
        }
        if (!service.crateEnabled(d)) {
            return Optional.of("Not available yet");
        }
        if (d.realm() == cc.crates.api.RewardRealm.ONEBLOCK) {
            return OneBlockPolicy.lockReason(d, settings.get(), oneblock.get(), scope.account());
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------------------------------ GUIs

    public void openMain(Player p, int page) {
        Optional<Scope> sc = requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        service.balances(scope).thenAccept(balances -> sync(() -> {
            if (!realms.mayRedeem(p, scope)) {
                return;
            }
            List<CrateDefinition> list = new ArrayList<>(service.catalog().forRealm(scope.realm()));
            int[] slots = Guis.INTERIOR_54;
            int pages = Math.max(1, (list.size() + slots.length - 1) / slots.length);
            int pg = Math.max(0, Math.min(page, pages - 1));
            GuiHolder h = new GuiHolder(GuiHolder.Type.MAIN, scope, null, pg);
            Inventory inv = h.create(54, Guis.title("Crates - " + scope.realm().name().charAt(0) + scope.realm().name().substring(1).toLowerCase()));
            Guis.frame(inv);
            for (int i = 0; i < slots.length && pg * slots.length + i < list.size(); i++) {
                CrateDefinition d = list.get(pg * slots.length + i);
                String lock = lockReason(scope, d).orElse(null);
                inv.setItem(slots[i], Guis.crateItem(d, balances.getOrDefault(d.id(), 0), service.crateEnabled(d),
                        service.keySourceEnabled(d), lock, service.limitText(d)));
                h.action(slots[i], "crate:" + d.id());
            }
            inv.setItem(48, Guis.button(Material.CHEST_MINECART, ChatColor.GOLD + "Pending rewards"));
            h.action(48, "pending");
            if (pg > 0) {
                inv.setItem(45, Guis.button(Material.ARROW, ChatColor.GOLD + "Previous page"));
                h.action(45, "page:" + (pg - 1));
            }
            if (pg < pages - 1) {
                inv.setItem(53, Guis.button(Material.ARROW, ChatColor.GOLD + "Next page"));
                h.action(53, "page:" + (pg + 1));
            }
            inv.setItem(49, Guis.button(Material.BARRIER, ChatColor.RED + "Close"));
            h.action(49, "close");
            p.openInventory(inv);
        }));
    }

    public void openPreview(Player p, String crateId) {
        Optional<Scope> sc = requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        CrateDefinition d = service.catalog().get(crateId);
        if (d == null || d.realm() != scope.realm()) {
            Msg.bad(p, "That crate does not exist in this realm.");
            return;
        }
        service.balance(scope.account(), scope.realm(), crateId).thenAccept(keys -> sync(() -> {
            if (!realms.mayRedeem(p, scope)) {
                return;
            }
            GuiHolder h = new GuiHolder(GuiHolder.Type.PREVIEW, scope, crateId, 0);
            Inventory inv = h.create(45, Guis.title(d.name() + " Crate"));
            Guis.frame(inv);
            for (int i = 0; i < d.outcomes().size() && i < Guis.PREVIEW_SLOTS.length; i++) {
                inv.setItem(Guis.PREVIEW_SLOTS[i], Guis.outcomeItem(d.outcomes().get(i), d.totalWeight()));
            }
            String lock = lockReason(scope, d).orElse(null);
            inv.setItem(4, Guis.crateItem(d, keys, service.crateEnabled(d), service.keySourceEnabled(d), lock, service.limitText(d)));
            if (lock == null && keys > 0) {
                inv.setItem(22, Guis.button(Material.LIME_STAINED_GLASS_PANE, ChatColor.GREEN + "" + ChatColor.BOLD + "Open (uses 1 key)"));
                h.action(22, "open:" + crateId);
            } else {
                inv.setItem(22, Guis.named(Material.GRAY_STAINED_GLASS_PANE, ChatColor.GRAY + "Cannot open",
                        List.of(ChatColor.DARK_GRAY + (lock != null ? lock : "You have no key for this crate"))));
            }
            inv.setItem(40, Guis.button(Material.ARROW, ChatColor.GOLD + "Back"));
            h.action(40, "back");
            p.openInventory(inv);
        }));
    }

    public void openPending(Player p) {
        Optional<Scope> sc = requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        service.claims(scope, Claim.State.PENDING).thenAccept(list -> sync(() -> {
            if (!realms.mayRedeem(p, scope)) {
                return;
            }
            GuiHolder h = new GuiHolder(GuiHolder.Type.PENDING, scope, null, 0);
            Inventory inv = h.create(54, Guis.title("Pending Rewards"));
            Guis.frame(inv);
            int[] slots = Guis.INTERIOR_54;
            for (int i = 0; i < slots.length && i < list.size(); i++) {
                Claim c = list.get(i);
                CrateDefinition d = service.catalog().get(c.crateId());
                inv.setItem(slots[i], Guis.claimItem(c, d == null ? c.crateId() : d.name()));
                h.action(slots[i], "claim:" + c.id());
            }
            inv.setItem(49, Guis.button(Material.ARROW, ChatColor.GOLD + "Back"));
            h.action(49, "back");
            p.openInventory(inv);
        }));
    }

    // ------------------------------------------------------------------------------------------ redemption

    public void open(Player p, String crateId) {
        Optional<Scope> sc = requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        CrateDefinition d = service.catalog().get(crateId);
        if (d == null) {
            Msg.bad(p, "Unknown crate.");
            return;
        }
        Optional<String> lock = lockReason(scope, d);
        if (lock.isPresent()) {
            Msg.bad(p, d.name() + " cannot be opened: " + lock.get());
            return;
        }
        if (!opening.add(p.getUniqueId())) {
            Msg.bad(p, "Finish your current opening first.");
            return;
        }
        service.guaranteedPreference(scope).thenCompose(pref -> service.open(scope, crateId, pref)).whenComplete((res, err) -> sync(() -> {
            opening.remove(p.getUniqueId());
            if (err != null) {
                plugin.getLogger().warning("Open failed: " + err.getClass().getSimpleName());
                Msg.bad(p, "Something went wrong. No key was lost; try again or contact staff.");
                return;
            }
            switch (res.status()) {
                case NO_KEY -> Msg.bad(p, "You have no " + d.name() + " key.");
                case UNKNOWN_CRATE, LOCKED -> Msg.bad(p, "That crate cannot be opened here.");
                case OPENED -> reveal(p, scope, d, res.claim());
                default -> { }
            }
        }));
    }

    /** Cosmetic reveal. The prize was persisted BEFORE this animation; closing the GUI changes nothing. */
    private void reveal(Player p, Scope scope, CrateDefinition d, Claim claim) {
        if (!realms.mayRedeem(p, scope)) {
            Msg.send(p, "Your " + d.name() + " reward is saved. Use /crates claim in " + scope.realm().name().toLowerCase() + " to receive it.");
            return;
        }
        GuiHolder h = new GuiHolder(GuiHolder.Type.REVEAL, scope, claim.id(), 0);
        Inventory inv = h.create(27, Guis.title(d.name() + " Crate"));
        Guis.frame(inv);
        p.openInventory(inv);
        final List<Outcome> outcomes = d.outcomes();
        new BukkitRunnable() {
            int frame = 0;

            @Override
            public void run() {
                if (frame < 10) {
                    inv.setItem(13, Guis.outcomeItem(outcomes.get(frame % outcomes.size()), d.totalWeight()));
                    if (p.isOnline()) {
                        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.5f, 1.0f + frame * 0.05f);
                    }
                    frame++;
                    return;
                }
                cancel();
                inv.setItem(13, Guis.claimItem(claim, d.name()));
                if (p.isOnline()) {
                    p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
                }
                finish(p, scope, d, claim);
            }
        }.runTaskTimer(plugin, 0L, 4L);
    }

    private void finish(Player p, Scope scope, CrateDefinition d, Claim claim) {
        delivery.deliver(claim).whenComplete((r, err) -> sync(() -> {
            if (err != null) {
                plugin.getLogger().warning("Delivery failed: " + err.getClass().getSimpleName());
                Msg.bad(p, "Delivery hit a problem. Your prize is safe; staff will reconcile it.");
                return;
            }
            switch (r) {
                case DELIVERED -> Msg.ok(p, "You received: " + String.join(", ", ItemFactory.describe(claim.outcome())));
                case NO_ROOM -> Msg.send(p, "Your inventory is full. Your prize is saved - make room and use /crates claim.");
                case NOT_IN_REALM -> Msg.send(p, "Your prize is saved and will be delivered in " + scope.realm().name().toLowerCase() + ".");
                case BUSY -> { }
                case UNCERTAIN -> Msg.bad(p, "Delivery could not be confirmed. Do not worry - staff will reconcile it.");
                default -> { }
            }
        }));
    }

    public void claimPending(Player p) {
        Optional<Scope> sc = requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        delivery.deliverAll(scope).whenComplete((n, err) -> sync(() -> {
            if (err != null) {
                Msg.bad(p, "Claiming hit a problem; nothing was lost.");
            } else if (n == 0) {
                Msg.send(p, "Nothing to claim right now (or your inventory is full).");
            } else {
                Msg.ok(p, "Delivered " + n + " reward" + (n == 1 ? "" : "s") + ".");
            }
        }));
    }

    public void claimOne(Player p, GuiHolder holder, String claimId) {
        if (!realms.mayRedeem(p, holder.scope())) {
            p.closeInventory();
            return;
        }
        service.claims(holder.scope(), Claim.State.PENDING).thenAccept(list -> sync(() -> {
            for (Claim c : list) {
                if (c.id().equals(claimId)) {
                    finish(p, holder.scope(), service.catalog().get(c.crateId()), c);
                    return;
                }
            }
        }));
    }

    /** Tell a player in an eligible realm that rewards are waiting. */
    public void notifyPending(Player p) {
        realms.scopeOf(p).ifPresent(scope -> service.claims(scope, Claim.State.PENDING).thenAccept(list -> {
            if (!list.isEmpty()) {
                sync(() -> {
                    if (p.isOnline() && realms.mayRedeem(p, scope)) {
                        Msg.send(p, "You have " + ChatColor.GOLD + list.size() + ChatColor.GRAY + " reward(s) waiting. Use /crates claim.");
                    }
                });
            }
        }));
    }

    public Map<String, CrateDefinition> crates() {
        return service.catalog().all();
    }

}
