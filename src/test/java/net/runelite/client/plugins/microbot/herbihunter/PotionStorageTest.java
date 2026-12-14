package net.runelite.client.plugins.microbot.herbihunter;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.MenuAction;
import net.runelite.api.ScriptID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.ScriptPauseController;
import net.runelite.client.plugins.microbot.util.Global;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PotionStorageTest {
    private static final int[] STAMINA = {ItemID._1DOSESTAMINA, ItemID._2DOSESTAMINA,
        ItemID._3DOSESTAMINA, ItemID._4DOSESTAMINA};

    @Test
    void sixVialsUseFiveAndOneAfterSelectingFourDoses() {
        try (Storage bank = new Storage()) {
            PotionStorage storage = new PotionStorage();
            assertEquals(40, storage.storedDoses(STAMINA[0]));
            assertEquals(10, storage.count(STAMINA[3]));
            assertTrue(storage.withdraw(STAMINA[3], 6));
            assertEquals(List.of(5, 1), bank.withdrawals);
            assertEquals(4, bank.selected);
            assertEquals(6, bank.received);
            assertEquals(16, bank.doses);
            assertTrue(storage.showRegularBank());
            assertFalse(bank.open);
        }
    }

    @Test
    void singleWithdrawalsWorkWhenFiveIsNotOffered() {
        try (Storage bank = new Storage()) {
            bank.fiveOffered = false;
            assertTrue(new PotionStorage().withdraw(STAMINA[3], 3));
            assertEquals(List.of(1, 1, 1), bank.withdrawals);
        }
    }

    @Test
    void missingReceiptStopsFurtherClicks() {
        try (Storage bank = new Storage()) {
            bank.receive = false;
            assertFalse(new PotionStorage().withdraw(STAMINA[3], 6));
            assertEquals(List.of(5), bank.withdrawals);
            assertEquals(0, bank.received);
        }
    }

    @Test
    void stockLimitedByVialsAndExistingDoses() {
        try (Storage bank = new Storage()) {
            bank.vials = 2;
            assertEquals(2, new PotionStorage().count(STAMINA[3]));
            assertEquals(5, HerbiboarScript.withdrawalAmount(24, 4, 4, 10, 27));
            assertEquals(2, HerbiboarScript.withdrawalAmount(24, 4, 4, 2, 27));
            assertEquals(1, HerbiboarScript.withdrawalAmount(24, 23, 2, 10, 1));
            assertEquals(0, HerbiboarScript.withdrawalAmount(24, 24, 4, 10, 27));
        }
    }

    @Test
    void closedBankIsNotAnOrdinaryBankAndDoesNotClickStaleWidgets() {
        try (Storage bank = new Storage()) {
            bank.bankVisible = false;
            assertFalse(new PotionStorage().showRegularBank());
            assertFalse(new PotionStorage().withdraw(STAMINA[3], 6));
            assertTrue(bank.withdrawals.isEmpty());
        }
    }

    @Test
    void partialReceiptCanResumeWithoutRepeatingTheFive() {
        try (Storage bank = new Storage()) {
            bank.failAfter = 1;
            PotionStorage storage = new PotionStorage();
            assertFalse(storage.withdraw(STAMINA[3], 6));
            assertEquals(5, bank.received);
            assertTrue(storage.showRegularBank());
            bank.failAfter = Integer.MAX_VALUE;
            int remaining = HerbiboarScript.withdrawalAmount(24, bank.received * 4, 4,
                storage.count(STAMINA[3]), 22);
            assertEquals(1, remaining);
            assertTrue(storage.withdraw(STAMINA[3], remaining));
            assertEquals(List.of(5, 1, 1), bank.withdrawals);
            assertEquals(6, bank.received);
        }
    }

    @Test
    void noVialsIsDistinctFromEmptyDoseStock() {
        try (Storage bank = new Storage()) {
            bank.vials = 0;
            PotionStorage storage = new PotionStorage();
            assertEquals(0, storage.availableVials());
            assertEquals(40, storage.storedDoses(STAMINA[3]));
            assertEquals(0, storage.count(STAMINA[3]));
            assertFalse(storage.withdraw(STAMINA[3], 1));
            assertTrue(bank.withdrawals.isEmpty());
        }
    }

    @Test
    void interruptionAfterFivePreservesReceiptAndStopsFurtherClicks() {
        try (Storage bank = new Storage()) {
            bank.interruptAfterFirst = true;
            PotionStorage storage = new PotionStorage();
            assertFalse(storage.withdraw(STAMINA[3], 6));
            assertEquals(List.of(5), bank.withdrawals);
            assertEquals(5, bank.received);
            assertTrue(storage.showRegularBank());
            bank.interruptAfterFirst = false;
            assertTrue(storage.withdraw(STAMINA[3], 1));
            assertEquals(List.of(5, 1), bank.withdrawals);
        }
    }

    @Test
    void mixedRegularAndStoredDosesCompleteTheActualRefillMethod() {
        try (Storage bank = new Storage()) {
            bank.regular[3] = 2;
            bank.regular[1] = 1;
            bank.doses = 14;
            bank.noted = true;
            HerbiboarScript script = new HerbiboarScript();
            try {
                assertTrue(script.ensureEnergyDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION, 24));
                assertArrayEquals(new int[]{0, 2, 0, 5}, bank.held);
                assertEquals(0, bank.doses);
                assertEquals(0, script.bankedDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION));
                assertTrue(bank.noted, "original note mode restored");
                assertFalse(bank.open, "returned to ordinary bank");
            } finally {
                script.disposeForUnload().shutdownNow();
            }
        }
    }

    @Test
    void interruptedNoteModeRestorationRetriesBeforeAnotherWithdrawal() {
        try (Storage bank = new Storage()) {
            bank.regular[3] = 6;
            bank.noted = true;
            bank.restoreNoteAllowed = false;
            HerbiboarScript script = new HerbiboarScript();
            try {
                assertFalse(script.ensureEnergyDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION, 24));
                assertEquals(6, bank.held[3]);
                assertFalse(bank.noted);
                bank.restoreNoteAllowed = true;
                assertTrue(script.ensureEnergyDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION, 24));
                assertEquals(6, bank.held[3]);
                assertTrue(bank.noted);
                assertTrue(bank.withdrawals.isEmpty());
            } finally {
                script.disposeForUnload().shutdownNow();
            }
        }
    }

    @Test
    void absentLiveBankContainerCannotProveExhaustion() {
        try (Storage bank = new Storage()) {
            bank.doses = 0;
            bank.liveContainerAvailable = false;
            HerbiboarScript script = new HerbiboarScript();
            try {
                assertEquals(-1, script.bankedDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION));
                bank.liveContainerAvailable = true;
                bank.regular[2] = 2;
                assertEquals(6, script.bankedDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION));
                bank.regular[2] = 0;
                assertEquals(0, script.bankedDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION));
            } finally {
                script.disposeForUnload().shutdownNow();
            }
        }
    }

    @Test
    void actualBankStockAndInventoryReceiptOverrideStaleHelperResults() {
        try (Storage bank = new Storage()) {
            bank.regular[3] = 6;
            bank.reportedBankStock = 0;
            bank.withdrawReportsSuccess = false;
            HerbiboarScript script = new HerbiboarScript();
            try {
                assertTrue(script.ensureEnergyDoses(HerbiboarConfig.RunEnergyOption.STAMINA_POTION, 24));
                assertEquals(6, bank.held[3]);
                assertTrue(bank.withdrawals.isEmpty());
            } finally {
                script.disposeForUnload().shutdownNow();
            }
        }
    }

    private static final class Storage implements AutoCloseable {
        private final MockedStatic<Microbot> microbot = mockStatic(Microbot.class);
        private final MockedStatic<Rs2Inventory> inventory = mockStatic(Rs2Inventory.class);
        private final MockedStatic<Global> waits = mockStatic(Global.class);
        private final MockedStatic<Rs2Bank> ordinary = mockStatic(Rs2Bank.class);
        private final MockedStatic<ScriptPauseController> pause = mockStatic(ScriptPauseController.class);
        private final int[] regular = new int[4];
        private final int[] held = new int[4];
        private final List<Integer> withdrawals = new ArrayList<>();
        private int selected = 2;
        private int doses = 40;
        private int vials = 10;
        private int scriptResult;
        private int received;
        private boolean open;
        private boolean receive = true;
        private boolean fiveOffered = true;
        private boolean bankVisible = true;
        private int failAfter = Integer.MAX_VALUE;
        private boolean noted;
        private boolean restoreNoteAllowed = true;
        private boolean liveContainerAvailable = true;
        private int reportedBankStock = -1;
        private boolean withdrawReportsSuccess = true;
        private boolean interruptAfterFirst;
        private long generation;

        Storage() {
            pause.when(ScriptPauseController::getGeneration).thenAnswer(call -> generation);
            Client client = mock(Client.class);
            ClientThread thread = mock(ClientThread.class);
            microbot.when(Microbot::getClient).thenReturn(client);
            microbot.when(Microbot::getClientThread).thenReturn(thread);
            when(thread.runOnClientThreadOptional(any())).thenAnswer(call ->
                Optional.ofNullable(call.<Callable<?>>getArgument(0).call()));
            EnumComposition finished = mock(EnumComposition.class);
            EnumComposition unfinished = mock(EnumComposition.class);
            EnumComposition variants = mock(EnumComposition.class);
            when(client.getEnum(EnumID.POTIONSTORE_POTIONS)).thenReturn(finished);
            when(client.getEnum(EnumID.POTIONSTORE_UNFINISHED_POTIONS)).thenReturn(unfinished);
            when(finished.getIntVals()).thenReturn(new int[]{438});
            when(unfinished.getIntVals()).thenReturn(new int[0]);
            when(client.getEnum(438)).thenReturn(variants);
            when(variants.getIntValue(anyInt())).thenAnswer(call -> STAMINA[call.<Integer>getArgument(0) - 1]);
            when(client.getVarbitValue(VarbitID.MM_POTION_STORAGE_UNLOCKED)).thenReturn(1);
            when(client.getVarbitValue(VarbitID.BANK_CURRENTTAB)).thenAnswer(call -> open ? 15 : 0);
            when(client.getVarpValue(VarPlayerID.POTIONSTORE_VIALS)).thenAnswer(call -> vials);
            ItemContainer container = mock(ItemContainer.class);
            when(container.getItems()).thenReturn(new Item[0]);
            when(client.getItemContainer(InventoryID.BANK)).thenAnswer(call -> liveContainerAvailable ? container : null);
            ordinary.when(Rs2Bank::isOpen).thenAnswer(call -> bankVisible);
            ordinary.when(Rs2Bank::getBankLiveEpoch).thenReturn(1);
            ordinary.when(Rs2Bank::hasWithdrawAsNote).thenAnswer(call -> noted);
            ordinary.when(Rs2Bank::setWithdrawAsItem).thenAnswer(call -> { noted = false; return true; });
            ordinary.when(Rs2Bank::setWithdrawAsNote).thenAnswer(call -> {
                if (!restoreNoteAllowed) return false;
                noted = true;
                return true;
            });
            for (int i = 0; i < STAMINA.length; i++) {
                final int index = i;
                final int id = STAMINA[i];
                when(container.count(id)).thenAnswer(call -> regular[index]);
                ordinary.when(() -> Rs2Bank.count(id)).thenAnswer(call ->
                    reportedBankStock < 0 ? regular[index] : reportedBankStock);
                inventory.when(() -> Rs2Inventory.count(id)).thenAnswer(call -> held[index]);
                inventory.when(() -> Rs2Inventory.itemQuantity(id)).thenAnswer(call -> held[index]);
                ordinary.when(() -> Rs2Bank.withdrawX(eq(id), anyInt())).thenAnswer(call -> {
                    int amount = call.getArgument(1);
                    if (noted || amount > regular[index]) return false;
                    regular[index] -= amount;
                    held[index] += amount;
                    return withdrawReportsSuccess;
                });
            }
            inventory.when(Rs2Inventory::emptySlotCount).thenAnswer(call ->
                28 - java.util.Arrays.stream(held).sum());
            when(client.getIntStack()).thenAnswer(call -> new int[]{scriptResult});
            doAnswer(call -> {
                int script = call.getArgument(0);
                scriptResult = script == ScriptID.POTIONSTORE_DOSES ? doses : selected;
                return null;
            }).when(client).runScript(any(Object[].class));
            Widget button = widget(InterfaceID.Bankmain.POTIONSTORE_BUTTON);
            Widget items = widget(InterfaceID.Bankmain.POTIONSTORE_ITEMS);
            Widget row = widget(InterfaceID.Bankmain.POTIONSTORE_ITEMS);
            Widget icon = widget(InterfaceID.Bankmain.POTIONSTORE_ITEMS);
            // Actual live stamina row was child 230, with Withdraw-1 at op 2.
            when(row.getActions()).thenAnswer(call -> new String[]{ null, "Withdraw-1",
                fiveOffered ? "Withdraw-5" : null, "Withdraw-10", null, "Withdraw-X"});
            when(icon.getActions()).thenReturn(new String[]{null, null, null, null, null,
                "1 Dose", "2 Dose", "3 Dose", "4 Dose"});
            when(icon.getItemId()).thenAnswer(call -> STAMINA[selected - 1]);
            Widget[] children = new Widget[232];
            children[230] = row;
            children[231] = icon;
            when(items.getChildren()).thenReturn(children);
            when(client.getWidget(InterfaceID.Bankmain.POTIONSTORE_BUTTON)).thenReturn(button);
            when(client.getWidget(InterfaceID.Bankmain.UNIVERSE)).thenAnswer(call -> bankVisible ? button : null);
            when(client.getWidget(InterfaceID.Bankmain.POTIONSTORE_ITEMS)).thenAnswer(call -> open ? items : null);
            when(client.getWidget(InterfaceID.Bankmain.POTIONSTORE_CONTAINER)).thenAnswer(call -> open ? items : null);
            waits.when(() -> Global.sleepUntil(any(), anyInt())).thenAnswer(call ->
                call.<BooleanSupplier>getArgument(0).getAsBoolean());
            waits.when(() -> Global.sleepUntilNotNull(any(), anyInt())).thenAnswer(call ->
                call.<Callable<?>>getArgument(0).call());
            microbot.when(() -> Microbot.doInvoke(any(NewMenuEntry.class), any(Rectangle.class))).thenAnswer(call -> {
                NewMenuEntry entry = call.getArgument(0);
                if (entry.getParam1() == InterfaceID.Bankmain.POTIONSTORE_BUTTON) {
                    open = !open;
                } else if (entry.getParam0() == 231) {
                    assertEquals(MenuAction.CC_OP_LOW_PRIORITY, entry.getType());
                    assertEquals(-1, entry.getItemId());
                    selected = entry.getIdentifier() - 5;
                } else {
                    assertEquals(230, entry.getParam0());
                    assertEquals(STAMINA[selected - 1], entry.getItemId());
                    assertEquals(MenuAction.CC_OP, entry.getType());
                    int amount = Integer.parseInt(entry.getOption().substring("Withdraw-".length()));
                    withdrawals.add(amount);
                    if (receive && withdrawals.size() <= failAfter) {
                        received += amount;
                        held[selected - 1] += amount;
                        doses -= selected * amount;
                        vials -= amount;
                        if (interruptAfterFirst) generation++;
                    }
                }
                return null;
            });
        }

        private static Widget widget(int id) {
            Widget widget = mock(Widget.class);
            when(widget.getId()).thenReturn(id);
            when(widget.getWidth()).thenReturn(40);
            when(widget.getHeight()).thenReturn(24);
            when(widget.getBounds()).thenReturn(new Rectangle(30, 30, 80, 80));
            return widget;
        }

        @Override public void close() {
            pause.close();
            ordinary.close();
            waits.close();
            inventory.close();
            microbot.close();
        }
    }
}
