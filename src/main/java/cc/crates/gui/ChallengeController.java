package cc.crates.gui;

import cc.crates.bukkit.CrateController;
import cc.crates.bukkit.Msg;
import cc.crates.challenge.ChallengeEngine;
import cc.crates.challenge.ObjectiveDef;
import cc.crates.realm.RealmGate.Scope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** /challenges GUI: shows live progress, redeems each completion entitlement exactly once, never bypasses caps. */
public final class ChallengeController {
    private final CrateController controller;
    private final Supplier<ChallengeEngine> engine;

    public ChallengeController(CrateController controller, Supplier<ChallengeEngine> engine) {
        this.controller = controller;
        this.engine = engine;
    }

    private static final int[] SLOTS = Guis.interior(54);

    public void open(Player p) {
        Optional<Scope> sc = controller.requireScope(p);
        if (sc.isEmpty()) {
            return;
        }
        Scope scope = sc.get();
        ChallengeEngine eng = engine.get();
        if (eng == null || !eng.active(scope.realm())) {
            Msg.send(p, "Challenges are not active yet in this realm.");
            return;
        }
        eng.snapshot(scope).thenAccept(snap -> controller.sync(() -> {
            if (!controller.realms().mayRedeem(p, scope)) {
                return;
            }
            GuiHolder h = new GuiHolder(GuiHolder.Type.CHALLENGES, scope, null, 0);
            Inventory inv = h.create(54, Guis.title("Weekly Challenges"));
            Guis.frame(inv);
            int i = 0;
            for (ChallengeEngine.ObjectiveView v : snap.objectives()) {
                if (i >= SLOTS.length) {
                    break;
                }
                inv.setItem(SLOTS[i], objectiveItem(v));
                h.action(SLOTS[i], "obj:" + v.def().id());
                i++;
            }
            for (ChallengeEngine.ProgressionView v : snap.progressions()) {
                if (i >= SLOTS.length) {
                    break;
                }
                inv.setItem(SLOTS[i], progressionItem(v));
                h.action(SLOTS[i], "prog:" + v.def().crateId());
                i++;
            }
            for (ChallengeEngine.MetaView v : snap.metas()) {
                if (i >= SLOTS.length) {
                    break;
                }
                inv.setItem(SLOTS[i], metaItem(v));
                h.action(SLOTS[i], "meta:" + v.id());
                i++;
            }
            long hours = Math.max(0, Duration.between(Instant.now(), snap.resetsAt()).toHours());
            inv.setItem(48, Guis.named(Material.CLOCK, ChatColor.GOLD + "Resets in about " + hours + "h",
                    List.of(ChatColor.GRAY + "Week: " + snap.periodKey())));
            inv.setItem(49, Guis.button(Material.BARRIER, ChatColor.RED + "Close"));
            h.action(49, "close");
            inv.setItem(50, Guis.button(Material.SUNFLOWER, ChatColor.GOLD + "Refresh"));
            h.action(50, "ch-refresh");
            p.openInventory(inv);
        }));
    }

    private static ItemStack objectiveItem(ChallengeEngine.ObjectiveView v) {
        ObjectiveDef d = v.def();
        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.GRAY + d.description());
        for (int i = 0; i < v.progress().length; i++) {
            ObjectiveDef.Requirement r = d.requirements().get(i);
            lore.add(ChatColor.WHITE + ItemLabel.metric(r.metric().name()) + " " + Guis.bar(v.progress()[i][0], v.progress()[i][1]));
        }
        lore.add("");
        Material m;
        if (v.lockReason() != null) {
            lore.add(ChatColor.RED + v.lockReason());
            m = Material.GRAY_DYE;
        } else if (v.claimed()) {
            lore.add(ChatColor.DARK_GREEN + "Reward used");
            m = Material.LIME_DYE;
        } else if (v.completed()) {
            lore.add(d.crateId() != null ? ChatColor.GREEN + "Completed! Click to claim your key" : ChatColor.GREEN + "Completed! Counts toward progression crates");
            m = Material.EMERALD;
        } else {
            lore.add(ChatColor.YELLOW + "In progress");
            m = switch (d.tier()) {
                case BASIC -> Material.IRON_INGOT;
                case ADVANCED -> Material.GOLD_INGOT;
                case MAJOR -> Material.DIAMOND;
            };
        }
        if (d.crateId() != null) {
            lore.add(ChatColor.GRAY + "Reward: " + ChatColor.GOLD + d.crateId() + " key");
        }
        return Guis.named(m, ChatColor.GOLD + d.name() + ChatColor.DARK_GRAY + " [" + d.tier().name().toLowerCase() + "]", lore);
    }

    private static ItemStack progressionItem(ChallengeEngine.ProgressionView v) {
        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.GRAY + "Needs " + v.def().count() + " unused "
                + (v.def().combatOnly() ? "combat " : "") + v.def().tier().name().toLowerCase() + " completions");
        lore.add(ChatColor.WHITE + "You have " + v.available());
        Material m = Material.CHEST;
        if (v.lockReason() != null) {
            lore.add(ChatColor.RED + v.lockReason());
            m = Material.GRAY_DYE;
        } else if (v.available() >= v.def().count()) {
            lore.add(ChatColor.GREEN + "Click to redeem");
            m = Material.ENDER_CHEST;
        }
        return Guis.named(m, ChatColor.GOLD + "Progression: " + v.def().crateId(), lore);
    }

    private static ItemStack metaItem(ChallengeEngine.MetaView v) {
        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.WHITE + v.detail());
        Material m = Material.NETHER_STAR;
        if (v.lockReason() != null) {
            lore.add(ChatColor.RED + v.lockReason());
            m = Material.GRAY_DYE;
        } else if (v.claimed()) {
            lore.add(ChatColor.DARK_GREEN + "Reward used");
            m = Material.LIME_DYE;
        } else if (v.ready()) {
            lore.add(ChatColor.GREEN + "Click to claim");
        }
        return Guis.named(m, ChatColor.LIGHT_PURPLE + v.label(), lore);
    }

    public void click(Player p, GuiHolder holder, String verb, String arg) {
        ChallengeEngine eng = engine.get();
        if (eng == null) {
            return;
        }
        Scope scope = holder.scope();
        java.util.concurrent.CompletableFuture<ChallengeEngine.RedeemResult> f = switch (verb) {
            case "obj" -> {
                ObjectiveDef d = eng.config().objectives().get(arg);
                if (d == null || d.crateId() == null) {
                    Msg.send(p, "This objective counts toward the progression crates below.");
                    yield null;
                }
                yield eng.redeemObjective(scope, arg);
            }
            case "prog" -> eng.redeemProgression(scope, arg);
            case "meta" -> eng.redeemMeta(scope, arg);
            default -> null;
        };
        if (f == null) {
            return;
        }
        f.whenComplete((r, err) -> controller.sync(() -> {
            if (err != null) {
                Msg.bad(p, "Could not redeem right now. Nothing was consumed.");
                return;
            }
            if (!controller.realms().mayRedeem(p, scope)) {
                return;
            }
            switch (r.status()) {
                case GRANTED -> Msg.ok(p, "Key earned: " + r.crateId() + ". Use /crates to open it.");
                case ALREADY_CLAIMED -> Msg.send(p, "Already used.");
                case NOT_COMPLETED, NOT_ENOUGH -> Msg.send(p, "Not complete yet.");
                case CAPPED -> Msg.send(p, "You reached this key's limit for now; nothing was consumed.");
                case LOCKED -> Msg.send(p, "That reward is not available yet; nothing was consumed.");
                default -> { }
            }
            open(p);
        }));
    }

    /** Small helper kept separate so GUI wording can change without touching logic. */
    static final class ItemLabel {
        private ItemLabel() {
        }

        static String metric(String name) {
            String s = name.toLowerCase().replace('_', ' ');
            return Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }
    }
}
