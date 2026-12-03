package cc.crates.bukkit;

import cc.crates.catalog.Outcome;
import cc.crates.realm.RealmGate.Scope;
import cc.crates.service.DeliveryService;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Bukkit side of delivery. Every call happens on the main thread; the realm gate is re-evaluated each time. */
public final class BukkitDeliveryPort implements DeliveryService.Port {
    private final RealmService realms;

    public BukkitDeliveryPort(RealmService realms) {
        this.realms = realms;
    }

    @Override
    public Optional<Scope> currentScope(UUID account) {
        Player p = Bukkit.getPlayer(account);
        if (p == null) {
            return Optional.empty();
        }
        return realms.scopeOf(p).filter(s -> s.account().equals(account));
    }

    @Override
    public boolean hasRoom(UUID account, Outcome outcome) {
        Player p = Bukkit.getPlayer(account);
        return p != null && ItemFactory.hasRoom(p.getInventory(), ItemFactory.create(outcome));
    }

    @Override
    public boolean give(UUID account, Outcome outcome) {
        Player p = Bukkit.getPlayer(account);
        if (p == null) {
            return false;
        }
        List<ItemStack> items = ItemFactory.create(outcome);
        HashMap<Integer, ItemStack> left = p.getInventory().addItem(items.toArray(new ItemStack[0]));
        return left.isEmpty();
    }
}
