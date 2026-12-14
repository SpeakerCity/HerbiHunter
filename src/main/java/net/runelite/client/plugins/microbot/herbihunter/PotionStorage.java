package net.runelite.client.plugins.microbot.herbihunter;

import java.awt.Rectangle;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.MenuAction;
import net.runelite.api.ScriptID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.ScriptPauseController;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;

import static net.runelite.client.plugins.microbot.util.Global.sleepUntil;
import static net.runelite.client.plugins.microbot.util.Global.sleepUntilNotNull;

/** Local copy of the Hub Herblore storage UI adapter; Hub plugins are packaged independently. */
@Slf4j
final class PotionStorage {
    private static final int STORAGE_TAB = 15;
    private static final int COMPONENTS_PER_POTION = 5;
    private static final int WAIT_TIMEOUT_MS = 3000;

    // Only the static enum data is cached. Stock and the selected dose are read from the client.
    private Map<Integer, Dose> dosesByItem;

    int count(int itemId) {
        return onClientThread(client -> count(client, findDose(client, itemId))).orElse(0);
    }

    /** -1 is an unavailable read, not an empty supply. */
    int availableVials() {
        return onClientThread(PotionStorage::vialCount).orElse(-1);
    }

    /** Raw family stock, counted once; -1 means it could not be read reliably. */
    int storedDoses(int itemId) {
        return onClientThread(client -> {
            if (client.getVarbitValue(VarbitID.MM_POTION_STORAGE_UNLOCKED) == 0) return 0;
            Dose dose = findDose(client, itemId);
            if (dose == null) return dosesByItem == null ? -1 : 0;
            client.runScript(ScriptID.POTIONSTORE_DOSES, dose.enumId);
            int[] stack = client.getIntStack();
            return stack == null || stack.length == 0 ? -1 : Math.max(0, stack[0]);
        }).orElse(-1);
    }

    boolean showRegularBank() {
        return show(false);
    }

    boolean withdraw(int itemId, int amount) {
        if (amount <= 0 || ScriptPauseController.isPaused()) {
            return false;
        }
        long generation = ScriptPauseController.getGeneration();
        Dose dose = onClientThread(client -> {
            Dose found = findDose(client, itemId);
            return count(client, found) >= amount ? found : null;
        }).orElse(null);
        if (dose == null) {
            log.warn("Potion Storage: insufficient stock for item {} x{}", itemId, amount);
            return false;
        }
        if (!show(true)) {
            log.warn("Potion Storage: could not open the storage tab");
            return false;
        }
        if (!selectDoses(dose)) {
            log.warn("Potion Storage: could not select {} doses for item {}", dose.doses, itemId);
            return false;
        }

        // Six vials is the usual Herbi Hunter request. Use the fixed 5 and 1
        // operations instead of relying on the bank's custom quantity prompt.
        int remaining = amount;
        while (remaining > 0) {
            if (ScriptPauseController.isPaused() || generation != ScriptPauseController.getGeneration()) return false;
            final int wanted = remaining;
            Click click = sleepUntilNotNull(() -> onClientThread(client ->
                findWithdrawal(client, itemId, wanted)).orElse(null), WAIT_TIMEOUT_MS);
            if (click == null) {
                log.warn("Potion Storage: no fixed withdrawal action for item {} ({} remaining)", itemId, remaining);
                return false;
            }
            if (ScriptPauseController.isPaused() || generation != ScriptPauseController.getGeneration()) return false;
            int before = Rs2Inventory.itemQuantity(itemId);
            int take = Integer.parseInt(click.entry.getOption().substring("Withdraw-".length()));
            log.info("Potion Storage: {} item {} (child {}, operation {})", click.entry.getOption(),
                itemId, click.entry.getParam0(), click.entry.getIdentifier());
            click.dispatch();
            if (!sleepUntil(() -> Rs2Inventory.itemQuantity(itemId) - before >= take, WAIT_TIMEOUT_MS)) {
                log.warn("Potion Storage: {} item {} not received (before {}, after {})",
                    click.entry.getOption(), itemId, before, Rs2Inventory.itemQuantity(itemId));
                return false;
            }
            // The wait already proved at least this fixed quantity arrived.
            // Do not subtract an independent inventory read that can fluctuate.
            remaining -= take;
        }
        return true;
    }

    private static Click findWithdrawal(Client client, int itemId, int remaining) {
        for (int quantity : new int[]{10, 5, 1}) {
            if (quantity > remaining) continue;
            Click click = findRowAction(client, itemId, false, "Withdraw-" + quantity);
            if (click != null) return click;
        }
        return null;
    }

    private boolean show(boolean open) {
        if (onClientThread(client -> bankVisible(client) && isOpen(client) == open).orElse(false)) {
            return true;
        }
        Click click = onClientThread(client -> {
            if (!bankVisible(client)) return null;
            Widget button = client.getWidget(InterfaceID.Bankmain.POTIONSTORE_BUTTON);
            return visible(button) ? new Click(button, -1, 1, "Potion store", button.getBounds(), -1) : null;
        }).orElse(null);
        if (click == null || click.bounds == null || click.bounds.isEmpty()) {
            return false;
        }
        click.dispatch();
        return sleepUntil(() -> onClientThread(client -> bankVisible(client) && isOpen(client) == open)
            .orElse(false), WAIT_TIMEOUT_MS);
    }

    private static boolean bankVisible(Client client) {
        // Same bank root as Rs2Bank.isOpen(), but read on the client thread
        // without triggering the pin handler from a widget callback.
        return visible(client.getWidget(InterfaceID.Bankmain.UNIVERSE));
    }

    private static boolean isOpen(Client client) {
        return client.getVarbitValue(VarbitID.BANK_CURRENTTAB) == STORAGE_TAB
            || visible(client.getWidget(InterfaceID.Bankmain.POTIONSTORE_CONTAINER));
    }

    private boolean selectDoses(Dose dose) {
        int selected = onClientThread(client -> scriptInt(client, ScriptID.POTIONSTORE_WITHDRAW_DOSES, dose.enumId))
            .orElse(0);
        if (selected == dose.doses) {
            return true;
        }
        int shownItem = onClientThread(client -> client.getEnum(dose.enumId).getIntValue(selected)).orElse(-1);
        if (shownItem <= 0) {
            return false;
        }

        Click click = awaitRowAction(shownItem, true, dose.doses + " Dose");
        if (click == null) {
            log.warn("Potion Storage: missing dose action for current item {} (selected {}, requested {})",
                shownItem, selected, dose.doses);
            return false;
        }
        log.info("Potion Storage: selecting {} (child {}, operation {})", click.entry.getOption(),
            click.entry.getParam0(), click.entry.getIdentifier());
        click.dispatch();
        return sleepUntil(() -> onClientThread(client ->
            scriptInt(client, ScriptID.POTIONSTORE_WITHDRAW_DOSES, dose.enumId) == dose.doses
        ).orElse(false), WAIT_TIMEOUT_MS);
    }

    private static Click awaitRowAction(int shownItem, boolean doseAction, String option) {
        return sleepUntilNotNull(() -> onClientThread(client ->
            findRowAction(client, shownItem, doseAction, option)
        ).orElse(null), WAIT_TIMEOUT_MS);
    }

    private static Click findRowAction(Client client, int shownItem, boolean doseAction, String option) {
        if (!bankVisible(client) || !isOpen(client)) return null;
        Widget items = client.getWidget(InterfaceID.Bankmain.POTIONSTORE_ITEMS);
        Widget[] children = visible(items) ? items.getDynamicChildren() : null;
        if (visible(items) && (children == null || children.length == 0)) {
            children = items.getChildren();
        }
        if (children == null) {
            return null;
        }

        // The potion icon follows the withdrawal widget in each group of five children.
        for (int i = 1; i < children.length; i += COMPONENTS_PER_POTION) {
            Widget icon = children[i];
            if (!visible(icon) || icon.getItemId() != shownItem) {
                continue;
            }
            int index = doseAction ? i : i - 1;
            Widget widget = children[index];
            String[] actions = visible(widget) ? widget.getActions() : null;
            int op = actionIndex(actions, option);
            if (op > 0) {
                Rectangle bounds = scrollTo(client, items, widget);
                if (bounds != null && !bounds.isEmpty()) {
                    return new Click(widget, index, op, actions[op - 1].trim(), bounds,
                        doseAction ? -1 : shownItem);
                }
            }
        }
        return null;
    }

    private static int actionIndex(String[] actions, String option) {
        if (actions != null) {
            for (int i = 0; i < actions.length; i++) {
                if (actions[i] != null && option.equalsIgnoreCase(actions[i].trim())) {
                    return i + 1;
                }
            }
        }
        return 0;
    }

    private static Rectangle scrollTo(Client client, Widget items, Widget child) {
        Rectangle viewport = items.getBounds();
        if (viewport == null || viewport.isEmpty()) {
            return null;
        }
        int scroll = items.getScrollY();
        int y = child.getRelativeY();
        if (y < scroll || y + child.getHeight() > scroll + viewport.height) {
            int maxScroll = Math.max(0, items.getScrollHeight() - viewport.height);
            scroll = Math.max(0, Math.min(maxScroll, y - (viewport.height - child.getHeight()) / 2));
            items.setScrollY(scroll);
            client.runScript(ScriptID.UPDATE_SCROLLBAR, InterfaceID.Bankmain.POTIONSTORE_SCROLLBAR,
                InterfaceID.Bankmain.POTIONSTORE_ITEMS, scroll);
        }
        // Child render coordinates are refreshed on the next frame.
        return viewport.intersection(new Rectangle(
            viewport.x + child.getRelativeX() - items.getScrollX(), viewport.y + y - scroll,
            child.getWidth(), child.getHeight()));
    }

    private Dose findDose(Client client, int itemId) {
        if (itemId <= 0 || client.getVarbitValue(VarbitID.MM_POTION_STORAGE_UNLOCKED) == 0) {
            return null;
        }
        if (dosesByItem == null) {
            dosesByItem = indexDoses(client);
        }
        return dosesByItem != null ? dosesByItem.get(itemId) : null;
    }

    private static Map<Integer, Dose> indexDoses(Client client) {
        Map<Integer, Dose> index = new HashMap<>();
        for (int group : new int[]{EnumID.POTIONSTORE_POTIONS, EnumID.POTIONSTORE_UNFINISHED_POTIONS}) {
            EnumComposition potions = client.getEnum(group);
            if (potions == null || potions.getIntVals() == null) {
                return null;
            }
            for (int enumId : potions.getIntVals()) {
                EnumComposition variants = client.getEnum(enumId);
                if (variants == null) {
                    return null;
                }
                for (int doses = 1; doses <= 4; doses++) {
                    int itemId = variants.getIntValue(doses);
                    if (itemId > 0) {
                        index.put(itemId, new Dose(enumId, doses));
                    }
                }
            }
        }
        return index;
    }

    private static int count(Client client, Dose dose) {
        if (dose == null) {
            return 0;
        }
        int doses = scriptInt(client, ScriptID.POTIONSTORE_DOSES, dose.enumId);
        return Math.min(Math.max(0, doses) / dose.doses, vialCount(client));
    }

    private static int vialCount(Client client) {
        return Math.max(0, client.getVarpValue(VarPlayerID.POTIONSTORE_VIALS));
    }

    private static int scriptInt(Client client, int script, int potion) {
        client.runScript(script, potion);
        int[] stack = client.getIntStack();
        return stack != null && stack.length > 0 ? Math.max(0, stack[0]) : -1;
    }

    private static boolean visible(Widget widget) {
        return widget != null && !widget.isHidden();
    }

    private static <T> Optional<T> onClientThread(Function<Client, T> action) {
        Client client = Microbot.getClient();
        return client == null ? Optional.empty()
            : Microbot.getClientThread().runOnClientThreadOptional(() -> action.apply(client));
    }

    private static final class Dose {
        private final int enumId;
        private final int doses;

        private Dose(int enumId, int doses) {
            this.enumId = enumId;
            this.doses = doses;
        }
    }

    private static final class Click {
        private final NewMenuEntry entry;
        private final Rectangle bounds;

        private Click(Widget widget, int child, int op, String option, Rectangle bounds, int itemId) {
            this.entry = new NewMenuEntry()
                .param0(child)
                .param1(widget.getId())
                .opcode((op >= 6 ? MenuAction.CC_OP_LOW_PRIORITY : MenuAction.CC_OP).getId())
                .identifier(op)
                .itemId(itemId)
                .option(option)
                .target(Objects.toString(widget.getName(), ""));
            this.bounds = bounds;
        }

        private void dispatch() {
            Microbot.doInvoke(entry, bounds);
        }
    }
}
