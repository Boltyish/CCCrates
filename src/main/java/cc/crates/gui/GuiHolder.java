package cc.crates.gui;

import cc.crates.realm.RealmGate.Scope;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Marks an inventory as one of ours and binds the session to an account AND realm. */
public final class GuiHolder implements InventoryHolder {
    public enum Type { MAIN, PREVIEW, PENDING, REVEAL, CHALLENGES }

    private final Type type;
    private final Scope scope;
    private final String data;
    private final int page;
    private final Map<Integer, String> actions = new HashMap<>();
    private Inventory inventory;

    public GuiHolder(Type type, Scope scope, String data, int page) {
        this.type = type;
        this.scope = scope;
        this.data = data;
        this.page = page;
    }

    public Inventory create(int size, String title) {
        inventory = Bukkit.createInventory(this, size, title);
        return inventory;
    }

    public Type type() {
        return type;
    }

    public Scope scope() {
        return scope;
    }

    public String data() {
        return data;
    }

    public int page() {
        return page;
    }

    public void action(int slot, String action) {
        actions.put(slot, action);
    }

    public String actionAt(int slot) {
        return actions.get(slot);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
