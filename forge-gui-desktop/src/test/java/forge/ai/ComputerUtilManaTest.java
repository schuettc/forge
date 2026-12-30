package forge.ai;

import com.google.common.collect.Lists;
import forge.ai.simulation.SimulationTest;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostParser;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CounterEnumType;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamesimulationtests.util.PlayerControllerForTests;
import org.mockito.MockedStatic;
import org.testng.annotations.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Whether {@link ComputerUtilMana} can pay a cost with a source, and how much mana the source makes.
 * {@link ComputerUtilManaOrderTest} covers which source pays when several could.
 * A test payment counts a mana ability that sacrifices another permanent once for each permanent it can sacrifice.
 * A source that removes X counters to make mana removes only as many as the other sources leave unpaid.
 */
public class ComputerUtilManaTest extends SimulationTest {

    /** A player with these permanents and this many 2/2 tokens, in their own main phase. */
    private Player sacrificeBoard(final int tokens, final String... permanents) {
        Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        for (final String name : permanents) {
            addCard(name, p);
        }
        addTokens("b_2_2_zombie", tokens, p);
        return p;
    }

    private boolean canPay(final Player p, final String spell) {
        final SpellAbility sa = addCardToZone(spell, p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        return ComputerUtilMana.canPayManaCost(sa, p, 0, false);
    }

    private void payForReal(final Player p, final String manaCost) {
        final SpellAbility sa = addCardToZone("Grizzly Bears", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final ManaCostBeingPaid cost = new ManaCostBeingPaid(new ManaCost(new ManaCostParser(manaCost)));
        assertTrue(ComputerUtilMana.payManaCost(cost, sa, p, false) && cost.isPaid());
    }

    @Test
    public void rejectedLotusesShareOneManaSourceScan() {
        final Player player = sacrificeBoard(0, "Black Lotus", "Black Lotus");
        final Card bloom = addCard("Lotus Bloom", player);
        final SpellAbility wheel = addCardToZone("Wheel of Fortune", player, ZoneType.Hand).getFirstSpellAbility();
        wheel.setActivatingPlayer(player);

        try (MockedStatic<ComputerUtilMana> mana = mockStatic(ComputerUtilMana.class, CALLS_REAL_METHODS)) {
            assertFalse(ComputerUtilMana.canPayManaCost(wheel, player, 0, false));
            // One scan to find payment candidates and one to decide whether to spend a Lotus.
            mana.verify(() -> ComputerUtilMana.getAvailableManaSources(player, true), times(2));
        }

        bloom.setTapped(true);
        assertTrue(ComputerUtilMana.canPayManaCost(wheel, player, 0, false),
                "a new payment reevaluates the heuristic with two available sources");
    }

    @Test
    public void sacrificeSourceIsUsedOncePerFodder() {
        // Phyrexian Altar with three tokens pays for a three-drop on its own, but not for a four-drop
        final Player p = sacrificeBoard(3, "Phyrexian Altar");
        assertTrue(canPay(p, "Centaur Courser"), "{2}{G} with three tokens to sacrifice");
        assertFalse(canPay(p, "Hill Giant"), "{3}{R} needs a fourth token");
    }

    @Test
    public void sacrificeSourceNeedsFodderForEachUse() {
        assertFalse(canPay(sacrificeBoard(2, "Phyrexian Altar"), "Centaur Courser"), "{2}{G} needs a third token");
    }

    @Test
    public void sacrificeSourceMakingTwoManaIsUsedOncePerFodder() {
        // Ashnod's Altar makes {C}{C} per token
        final Player p = sacrificeBoard(2, "Ashnod's Altar");
        assertTrue(canPay(p, "Juggernaut"), "{4} with two tokens to sacrifice");
        assertFalse(canPay(p, "Gilded Lotus"), "{5} needs a third token");
    }

    @Test
    public void selfSacrificeSourceIsNotAlsoFodder() {
        // Blood Pet makes mana by sacrificing itself, so it can't also be sacrificed to Phyrexian Altar
        final Player p = sacrificeBoard(2, "Phyrexian Altar", "Blood Pet");
        assertTrue(canPay(p, "Centaur Courser"), "{2}{G} from two tokens and Blood Pet");
        assertFalse(canPay(p, "Hill Giant"), "{3}{R} would count Blood Pet twice");
    }

    private CardCollection sourcesToPay(final Player p, final String cost) {
        // applies the static abilities that grant the mana abilities
        p.getGame().getAction().checkStateEffects(true);
        final SpellAbility sa = addCardToZone("Grizzly Bears", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        return ComputerUtilMana.getManaSourcesToPayCost(new ManaCostBeingPaid(new ManaCost(new ManaCostParser(cost))), sa, p, false);
    }

    @Test
    public void grantedTwoManaAbilityOnLandPaysBothShards() {
        final Player p = sacrificeBoard(0, "Mountain", "Mountain");
        final Card forest = addCard("Forest", p);
        addCard("Gift of Paradise", p).attachToEntity(forest, null);
        assertEquals(sourcesToPay(p, "1 G"), new CardCollection(forest));
    }

    @Test
    public void grantedTwoManaAbilityOnTreasurePaysBothShards() {
        final Player p = sacrificeBoard(0, "Goldspan Dragon");
        final Card treasure = addToken("c_a_treasure_sac", p);
        assertEquals(sourcesToPay(p, "1 R"), new CardCollection(treasure));
    }

    @Test
    public void landIsNotSacrificedForMoreManaThanNeeded() {
        // Crystal Vein's sacrifice ability makes {C}{C}, but {1} only needs the tap ability
        final Player p = sacrificeBoard(0, "Crystal Vein");
        final SpellAbility sa = addCardToZone("Grizzly Bears", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        assertTrue(ComputerUtilMana.payManaCost(new ManaCostBeingPaid(new ManaCost(new ManaCostParser("1"))), sa, p, false));
        assertEquals(p.getCardsIn(ZoneType.Battlefield).size(), 1, "Crystal Vein should still be on the battlefield");
    }

    @Test
    public void humanScannedByAiCountsSacrificeMana() {
        final Player p = sacrificeBoard(2, "Phyrexian Altar", "Blood Pet");
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        assertFalse(canPay(p, "Hill Giant"), "without an AI controller the Altar is used once");

        // the available actions scan runs a human's payment under a temporary AI controller
        p.runWithController(() -> {
            assertFalse(p.isAI());
            assertTrue(canPay(p, "Centaur Courser"), "{2}{G} from two tokens and Blood Pet");
            assertFalse(canPay(p, "Hill Giant"), "{3}{R} would count Blood Pet twice");
        }, new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer()));
    }

    /** A player at this life with these permanents, untapped and ready, in their own main phase. */
    private Player boardAtLife(final int life, final String... permanents) {
        final Player p = sacrificeBoard(0, permanents);
        p.setLife(life, null);
        return p;
    }

    /** Whether the spell is payable for an AI player, and under the same AI controller with the AI's mana rules off. */
    private void assertOnlyTheAiDeclines(final Player p, final String spell) {
        assertFalse(canPay(p, spell), "the AI keeps its opinion on " + spell);
        final PlayerControllerAi noRules = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        noRules.setAppliesAiManaRules(false);
        p.runWithController(() -> assertTrue(canPay(p, spell), spell + " is payable by the rules"), noRules);
    }

    @Test
    public void lifeForPhyrexianManaIsTheAisToDecline() {
        for (final String spell : new String[] { "Gut Shot", "Gitaxian Probe", "Mental Misstep" }) {
            assertOnlyTheAiDeclines(boardAtLife(20), spell);
        }
    }

    @Test
    public void lifeForPhyrexianManaNeverRunsOut() {
        final Player p = boardAtLife(1);
        final PlayerControllerAi noRules = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        noRules.setAppliesAiManaRules(false);
        p.runWithController(() -> assertFalse(canPay(p, "Gut Shot"), "2 life at 1 life"), noRules);
    }

    @Test
    public void aLotusForACheapSpellIsTheAisToDecline() {
        assertOnlyTheAiDeclines(boardAtLife(20, "Tundra", "Black Lotus"), "Time Walk");
        assertOnlyTheAiDeclines(boardAtLife(20, "Tundra", "Lotus Bloom"), "Time Walk");
    }

    @Test
    public void aBonusColourIsTheAisToInsistOn() {
        assertOnlyTheAiDeclines(boardAtLife(20, "Mountain", "Mountain"), "Tin Street Hooligan");
    }

    @Test
    public void aLandThatKillsIsTheAisToSpare() {
        assertOnlyTheAiDeclines(boardAtLife(1, "City of Brass"), "Lightning Bolt");
    }

    @Test
    public void aLandsDamageIsTheAisToDecline() {
        for (final int life : new int[] { 3, 1 }) {
            assertOnlyTheAiDeclines(boardAtLife(life, "Underground River"), "Ponder");
        }
        for (final int life : new int[] { 5, 2 }) {
            assertOnlyTheAiDeclines(boardAtLife(life, "Ancient Tomb"), "Mind Stone");
        }
    }

    @Test
    public void theLastLifeIsTheAisToKeep() {
        assertOnlyTheAiDeclines(boardAtLife(2), "Gut Shot");
        assertOnlyTheAiDeclines(boardAtLife(4, "Swamp"), "Dismember");
        assertOnlyTheAiDeclines(boardAtLife(1, "Mana Confluence"), "Lightning Bolt");
        assertOnlyTheAiDeclines(boardAtLife(2, "Boseiju, Who Shelters All", "Wastes"), "Mind Stone");
    }

    @Test
    public void anAisViewOfAPersonsLastLifeStays() {
        // an AI reads its opponent's mana with this estimate, under the person's own controller
        final Player p = boardAtLife(1, "Mana Confluence");
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        assertEquals(ComputerUtilMana.getAvailableManaEstimate(p), 0);
    }

    /** What an automatic payment that spares the last-resort sources uses, or null when it can't pay. */
    private CardCollection paidWithoutLastResorts(final Player p, final String spell, final boolean spares) {
        return paidWithoutLastResorts(p, spell, null, spares);
    }

    /** As above for this cost instead of the spell's own (null: its own). */
    private CardCollection paidWithoutLastResorts(final Player p, final String spell, final String cost, final boolean spares) {
        final SpellAbility sa = addCardToZone(spell, p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        return paidWithoutLastResorts(p, sa,
                new ManaCostBeingPaid(cost == null ? sa.getPayCosts().getTotalMana() : new ManaCost(new ManaCostParser(cost))), spares);
    }

    private CardCollection paidWithoutLastResorts(final Player p, final SpellAbility sa, final ManaCostBeingPaid toPay, final boolean spares) {
        final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        payer.setAppliesAiManaRules(false);
        payer.setSparesLastResortMana(spares);
        final CardCollection[] used = new CardCollection[1];
        p.runWithController(() -> used[0] = ComputerUtilMana.getManaSourcesToPayCost(toPay, sa, p, false), payer);
        return used[0];
    }

    @Test
    public void lastResortSourcesAreSparedOnRequest() {
        assertNull(paidWithoutLastResorts(boardAtLife(20, "Tundra", "Black Lotus"), "Time Walk", true));
        assertNull(paidWithoutLastResorts(boardAtLife(1, "City of Brass"), "Lightning Bolt", true));
        assertNotNull(paidWithoutLastResorts(boardAtLife(2, "City of Brass"), "Lightning Bolt", true));
    }

    @Test
    public void aLotusGoesBeforeALandThatKills() {
        final CardCollection used = paidWithoutLastResorts(boardAtLife(1, "City of Brass", "Black Lotus"), "Lightning Bolt", false);
        assertEquals(used.size(), 1);
        assertEquals(used.get(0).getName(), "Black Lotus");
    }

    @Test
    public void aPaymentThatKillsIsSparedOnRequest() {
        assertNull(paidWithoutLastResorts(boardAtLife(1, "Underground River"), "Ponder", true));
        assertNull(paidWithoutLastResorts(boardAtLife(2), "Gut Shot", true));
        assertNull(paidWithoutLastResorts(boardAtLife(1, "Mana Confluence"), "Lightning Bolt", true));
        assertNotNull(paidWithoutLastResorts(boardAtLife(2, "Underground River"), "Ponder", true));
        final Player krrik = boardAtLife(3, "K'rrik, Son of Yawgmoth", "City of Brass");
        krrik.getGame().getAction().checkStaticAbilities();
        assertNull(paidWithoutLastResorts(krrik, "Lotus Petal", "B B", true), "2 life for one {B} and the City's 1 for the other");
        assertNotNull(paidWithoutLastResorts(krrik, "Lotus Petal", "B B", false), "2 life for one {B} and the City's 1 for the other");
    }

    @Test
    public void aLotusGoesBeforeAPaymentThatKills() {
        assertOnlyALotusPays(boardAtLife(1, "Mana Confluence", "Black Lotus"), "Lightning Bolt");
        assertOnlyALotusPays(boardAtLife(1, "Underground River", "Black Lotus"), "Ponder");
        assertOnlyALotusPays(boardAtLife(2, "Black Lotus"), "Gut Shot");
    }

    private void assertOnlyALotusPays(final Player p, final String spell) {
        final CardCollection used = paidWithoutLastResorts(p, spell, false);
        assertNotNull(used, spell);
        assertEquals(used.size(), 1, spell);
        assertEquals(used.get(0).getName(), "Black Lotus", spell);
    }

    /** The life a plan to pay this cost at 20 life says it takes. */
    private int lifeLost(final String cost, final String... permanents) {
        final Player p = boardAtLife(20, permanents);
        final SpellAbility sa = addCardToZone("Lotus Petal", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final ManaCostBeingPaid toPay = new ManaCostBeingPaid(new ManaCost(new ManaCostParser(cost)));
        assertNotNull(paidWithoutLastResorts(p, sa, toPay, false), cost);
        return toPay.getLifeLost();
    }

    @Test
    public void theLastLifePaysACostBeforeALandsDamageTakesIt() {
        assertNotNull(paidWithoutLastResorts(boardAtLife(1, "Ancient Tomb", "Mana Confluence", "Sulfurous Springs"),
                "Lotus Petal", "3 R", false), "Mana Confluence, then Ancient Tomb");
        assertNotNull(paidWithoutLastResorts(boardAtLife(1, "Plains", "Mana Confluence", "Underground River"),
                "Lotus Petal", "2 U", false), "Mana Confluence for {U}, Underground River for {C}");
    }

    /** Plans and pays this cost twice, as an automatic payment does, each time off the same untapped board. */
    private void assertPaysWithWhatItPlanned(final String cost, final int life, final boolean spares, final String... permanents) {
        final Player p = boardAtLife(life, permanents);
        final SpellAbility sa = addCardToZone("Lotus Petal", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        payer.setAppliesAiManaRules(false);
        payer.setSparesLastResortMana(spares);
        for (int time = 1; time <= 2; time++) {
            final List<SpellAbility> undoable = ComputerUtilMana.undoableManaAbilities(p);
            final CardCollection plan = paidWithoutLastResorts(p, sa, new ManaCostBeingPaid(new ManaCost(new ManaCostParser(cost))), spares);
            assertNotNull(plan, "planned, time " + time);
            undoable.forEach(ma -> ma.setUndoable(true));
            p.runWithController(() -> assertTrue(ComputerUtilMana.payManaCost(
                    new ManaCostBeingPaid(new ManaCost(new ManaCostParser(cost))), sa, p, false)), payer);
            final Set<Card> tapped = new HashSet<>();
            p.getLandsInPlay().stream().filter(Card::isTapped).forEach(tapped::add);
            assertEquals(tapped, new HashSet<>(plan), "paid with what was planned, time " + time);
            p.getLandsInPlay().forEach(c -> c.setTapped(false));
            p.getGame().getTriggerHandler().clearWaitingTriggers();
            p.getGame().getStack().clear();
            p.setLife(life, null);
        }
    }

    @Test
    public void aPaymentUsesTheSourcesItPlanned() {
        assertPaysWithWhatItPlanned("2 B B", 20, true, "Ancient Tomb", "City of Brass", "Ancient Tomb", "City of Brass", "Swamp");
        // Horizon Canopy's life can't be paid any more once Mana Confluence's is
        assertPaysWithWhatItPlanned("3 R", 1, false, "Mana Confluence", "Horizon Canopy", "Ancient Tomb", "City of Brass", "Swamp");
    }

    @Test
    public void lifeTakingManaIsWithheldOnRequest() {
        final Player p = boardAtLife(4, "Ancient Tomb", "Ancient Tomb", "Talisman of Dominance", "Island");
        final List<Set<SpellAbility>> toTry = ComputerUtilMana.lifeTakingManaToWithhold(p);
        // each of the two kinds, then the Talisman's coloured mana with a Tomb, and the two Tombs
        assertEquals(toTry.stream().map(Set::size).toList(), List.of(1, 1, 2, 2));
        final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        payer.setAppliesAiManaRules(false);
        payer.setWithheldMana(toTry.get(3));
        p.runWithController(() -> assertFalse(canPay(p, "Counsel of the Soratami"), "{2}{U} without either Tomb"), payer);
        payer.setWithheldMana(toTry.get(2));
        p.runWithController(() -> assertTrue(canPay(p, "Counsel of the Soratami"), "off the other Tomb"), payer);
    }

    @Test
    public void aPlanSaysTheLifeItTakes() {
        assertEquals(lifeLost("2", "Ancient Tomb"), 2);
        assertEquals(lifeLost("R", "City of Brass"), 1);
        assertEquals(lifeLost("R", "Mana Confluence"), 1);
        assertEquals(lifeLost("1 B/P", "Mana Confluence"), 3);
        assertEquals(lifeLost("R", "Mountain"), 0);
    }

    @Test
    public void lifeForASymbolWhoseColourTheRestNeedsIsNotTheAisWay() {
        assertOnlyTheAiDeclines(boardAtLife(20, "Swamp"), "Vault Skirge");
        assertOnlyTheAiDeclines(boardAtLife(20, "Forest", "Forest", "Forest"), "Birthing Pod");
    }

    @Test
    public void owedLifeCountsAgainstALandThatKills() {
        final Player p = boardAtLife(3, "City of Brass", "Llanowar Elves");
        p.getCreaturesInPlay().forEach(c -> c.setSickness(false));
        p.addLifeOwed(2);
        final CardCollection used = paidWithoutLastResorts(p, "Lotus Petal", "1", true);
        assertEquals(used.size(), 1);
        assertEquals(used.get(0).getName(), "Llanowar Elves");
        assertNull(paidWithoutLastResorts(p, "Lotus Petal", "2", true), "the second mana would take the City");
    }

    @Test
    public void aPlanCountsItsOwnDamageAndLife() {
        assertNull(paidWithoutLastResorts(boardAtLife(2, "City of Brass", "City of Brass"), "Lotus Petal", "2", true),
                "two Cities at 2 life");
        assertNull(paidWithoutLastResorts(boardAtLife(3, "City of Brass"), "Lotus Petal", "1 B/P", true),
                "2 life for the symbol and the City's 1");
        assertNull(paidWithoutLastResorts(boardAtLife(2, "Mana Confluence"), "Lotus Petal", "1 B/P", false),
                "2 life for the symbol and Mana Confluence's 1");
        assertNull(paidWithoutLastResorts(boardAtLife(3, "Mana Confluence"), "Lotus Petal", "1 B/P", true), "all 3 life");
        assertNotNull(paidWithoutLastResorts(boardAtLife(3, "Mana Confluence"), "Lotus Petal", "1 B/P", false), "all 3 life");
    }

    @Test
    public void manabarbsAtOneLifeIsTheAisToFear() {
        final Player p = boardAtLife(1, "Mountain");
        addCard("Manabarbs", p.getGame().getPlayers().get(0));
        assertOnlyTheAiDeclines(p, "Lightning Bolt");
    }

    @Test
    public void aPersonsFirstStepSavesWhatAnAiSaves() {
        final Player p = sacrificeBoard(0);
        addToken("c_a_treasure_sac", p);
        addCard("Bloodroot Apothecary", p.getGame().getPlayers().get(0));
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        payer.setSparesLastResortMana(true);
        p.runWithController(() -> assertFalse(canPay(p, "Savannah Lions"), "as an AI would pay first"), payer);
        payer.setAppliesAiManaRules(false);
        p.runWithController(() -> assertTrue(canPay(p, "Savannah Lions"), "then without its opinions"), payer);
    }

    @Test
    public void aColorFixerNeverCostsAPersonASpell() {
        final Player p = boardAtLife(20, "Arcum's Astrolabe", "Snow-Covered Forest", "Urza, Lord High Artificer", "Watery Grave");
        // what the hand still needs decides the order of the sources
        for (final String held : new String[] { "Nihil Spellbomb", "Thoughtseize", "Whir of Invention" }) {
            addCardToZone(held, p, ZoneType.Hand);
        }
        p.getCreaturesInPlay().forEach(c -> c.setSickness(false));
        p.getGame().getAction().checkStateEffects(true);
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        assertNotNull(paidWithoutLastResorts(p, "Thopter Foundry", true), "Urza taps the Astrolabe for {U}, Watery Grave pays {W/B}");
    }

    @Test
    public void aColorFixerIsUsedOnlyWhenNothingElsePays() {
        final CardCollection used = paidWithoutLastResorts(boardAtLife(20, "Chromatic Star", "Wastes", "Wastes", "Wastes"), "Dismember", true);
        assertEquals(used.size(), 1, "{1} and 4 life");
        assertEquals(used.get(0).getName(), "Wastes");
        assertNotNull(paidWithoutLastResorts(boardAtLife(20, "Chromatic Star", "Wastes"), "Lightning Bolt", true), "{R} off the Star");
        assertNull(paidWithoutLastResorts(boardAtLife(20, "Chromatic Star", "Wastes", "Lotus Bloom"), "Lightning Bolt", true),
                "the next step pays with the Lotus");
    }

    /** A person's board at this life, untapped and ready. */
    private Player personsBoard(final int life, final String... permanents) {
        final Player p = boardAtLife(life, permanents);
        p.getGame().getAction().checkStateEffects(true);
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        return p;
    }

    /**
     * Pays as the Auto button does: with the first of its three steps that finds a payment, which then has to pay the spell
     * off, with the cards it named and for the life it named.
     * @return the cards it named, or null when no step finds a payment
     */
    private CardCollection autoPays(final Player p, final String spell) {
        final SpellAbility sa = addCardToZone(spell, p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final CardCollection board = new CardCollection(p.getCardsIn(ZoneType.Battlefield));
        for (int step = 1; step <= 3; step++) {
            final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
            payer.setAppliesAiManaRules(step == 1);
            payer.setSparesLastResortMana(step < 3);
            final List<SpellAbility> undoable = ComputerUtilMana.undoableManaAbilities(p);
            final ManaCostBeingPaid planned = new ManaCostBeingPaid(sa.getPayCosts().getTotalMana());
            final CardCollection[] plan = new CardCollection[1];
            p.runWithController(() -> plan[0] = ComputerUtilMana.getManaSourcesToPayCost(planned, sa, p, false), payer);
            if (plan[0] == null) {
                continue;
            }
            undoable.forEach(ma -> ma.setUndoable(true));
            final int life = p.getLife();
            final String what = spell + ", step " + step + ", with " + plan[0];
            p.runWithController(() -> assertTrue(ComputerUtilMana.payManaCost(
                    new ManaCostBeingPaid(sa.getPayCosts().getTotalMana()), sa, p, false), "paid: " + what), payer);
            final Set<Card> used = new HashSet<>();
            board.stream().filter(c -> c.isTapped() || !c.isInPlay()).forEach(used::add);
            assertEquals(used, new HashSet<>(plan[0]), what);
            // City of Brass's damage waits on the stack; none of these boards has one
            assertEquals(life - p.getLife(), planned.getLifeLost(), "life: " + what);
            assertEquals(p.getLifeOwed(), 0, what);
            return plan[0];
        }
        return null;
    }

    @Test
    public void aFixersPaymentIsFinishedWithLifeForTheOtherSymbol() {
        final Player p = personsBoard(4, "Blast Zone", "Chromatic Star", "Sanctum of Ugin", "Urza's Tower");
        assertNotNull(autoPays(p, "Dismember"), "{1} and {B} off the Star, 2 life");
        assertEquals(p.getLife(), 2);
    }

    @Test
    public void aFixersPaymentIsFinishedWithTheManaItPlanned() {
        final Player p = personsBoard(2, "Chromatic Star", "Irrigation Ditch");
        assertNotNull(autoPays(p, "Burning Wish"), "{G}{U} off the Ditch: one for the Star's {R}, one for {1}");
    }

    @Test
    public void aFixersCostTakesOnlyTheLifeThePlanSays() {
        final Player p = personsBoard(1, "Chromatic Star", "Ancient Tomb", "Adarkar Wastes");
        assertNotNull(autoPays(p, "Giant Growth"));
        assertEquals(p.getLife(), 1, "Adarkar Wastes pays the Star, not Ancient Tomb");
        for (final int life : new int[] { 1, 2, 3, 20 }) {
            for (final String other : new String[] { "Wastes", "Swamp", "Horizon Canopy", "Adarkar Wastes" }) {
                autoPays(personsBoard(life, "Chromatic Star", "Ancient Tomb", other), "Giant Growth");
                autoPays(personsBoard(life, "Chromatic Star", "Ancient Tomb", other), "Colossal Might");
            }
        }
    }

    @Test
    public void aPersonsXCountsTheLandsBesideAColorFixer() {
        final Player p = boardAtLife(20, "Forest", "Wastes", "Chromatic Star", "Terrarion");
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        final SpellAbility sa = addCardToZone("Engineered Explosives", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        assertEquals(ComputerUtilMana.determineLeftoverMana(sa, p, false), 2);
    }

    @Test
    public void aPersonKeepsOneSourceForEachColorInHand() {
        final Player p = boardAtLife(3, "Forest", "Horizon Canopy", "Sacred Foundry", "Stirring Wildwood", "Stomping Ground");
        for (final String held : new String[] { "Bonfire of the Damned", "Deathrite Shaman", "Knight of the Reliquary", "Stony Silence" }) {
            addCardToZone(held, p, ZoneType.Hand);
        }
        final CardCollection used = paidWithoutLastResorts(p, "Ajani Vengeant", true);
        assertTrue(used.stream().noneMatch(c -> c.getName().equals("Horizon Canopy")), "life to keep a second source untapped: " + used);
    }

    @Test
    public void foodChainWaitsForWhatElsePays() {
        final Player p = boardAtLife(5, "Elvish Spirit Guide", "Food Chain", "Skirk Prospector", "Sol Ring", "Taiga");
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        payer.setSparesLastResortMana(true);
        final SpellAbility sa = addCardToZone("Goblin Warchief", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final CardCollection[] used = new CardCollection[1];
        p.runWithController(() -> used[0] = ComputerUtilMana.getManaSourcesToPayCost(
                new ManaCostBeingPaid(sa.getPayCosts().getTotalMana()), sa, p, false), payer);
        assertTrue(used[0].stream().noneMatch(c -> c.getName().equals("Food Chain")), used[0].toString());
    }

    @Test
    public void aPaymentSpendsTheCountersItPlanned() {
        final Player p = boardAtLife(20, "Swamp", "Swamp", "Swamp");
        final Card battery = addCard("Blue Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 5);
        final SpellAbility sa = addCardToZone("Lotus Petal", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        final CardCollection plan = paidWithoutLastResorts(p, sa, new ManaCostBeingPaid(new ManaCost(new ManaCostParser("3 U"))), true);
        final PlayerControllerAi payer = new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer());
        payer.setAppliesAiManaRules(false);
        payer.setSparesLastResortMana(true);
        p.runWithController(() -> assertTrue(ComputerUtilMana.payManaCost(
                new ManaCostBeingPaid(new ManaCost(new ManaCostParser("3 U"))), sa, p, false)), payer);
        final Set<Card> tapped = new HashSet<>();
        p.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isTapped).forEach(tapped::add);
        assertEquals(tapped, new HashSet<>(plan), "paid with what was planned");
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 5, "the lands pay the rest");
    }

    @Test
    public void humanScannedByAiCountsLotusForACheapSpell() {
        final Player p = sacrificeBoard(0, "Lotus Bloom");
        assertFalse(canPay(p, "Savannah Lions"), "the AI keeps a Lotus for a spell of mana value 4 or more");

        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        p.runWithController(() -> assertTrue(canPay(p, "Savannah Lions")),
                new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer()));
    }

    @Test
    public void humanScannedByAiPaysChannelLifeAtLowLife() {
        final Player p = sacrificeBoard(0);
        p.setLife(5, null);
        final Card channelEffect = addCardToZone("Channel", p, ZoneType.Command);
        channelEffect.addSpellAbility(AbilityFactory.getAbility(channelEffect, "ABMana"));
        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        p.runWithController(() -> assertTrue(canPay(p, "Sol Ring")),
                new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer()));
    }

    @Test
    public void humanScannedByAiCountsATreasureWhoseSacrificeIsPunished() {
        final Player p = sacrificeBoard(0);
        addToken("c_a_treasure_sac", p);
        addCard("Bloodroot Apothecary", p.getGame().getPlayers().get(0));
        assertFalse(canPay(p, "Savannah Lions"), "the AI won't take two poison counters for a Treasure");

        p.dangerouslySetController(new PlayerControllerForTests(p.getGame(), p, p.getLobbyPlayer()));
        p.runWithController(() -> assertTrue(canPay(p, "Savannah Lions")),
                new PlayerControllerAi(p.getGame(), p, p.getLobbyPlayer()));
    }

    @Test
    public void batteryRemovesOnlyTheCountersItNeeds() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        final Card battery = addCard("Blue Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 5);

        payForReal(p, "2 U U");
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 2, "its first {U} needs no counter");
    }

    @Test
    public void batteryKeepsItsCountersWhenLandsCanPay() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCards("Swamp", 3, p);
        final Card battery = addCard("Blue Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 5);

        payForReal(p, "3 U");
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 5);
    }

    @Test
    public void batteryAddsCountersForWhatTheLandsCannotPay() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Swamp", p);
        final Card battery = addCard("Blue Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 5);

        payForReal(p, "3 U");
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 3);
        assertTrue(AiCardMemory.getMemorySet(p, AiCardMemory.MemorySetMana.UNPAID_COSTS).isEmpty(),
                "trials with too few counters are not unpaid costs");
    }

    @Test
    public void testPaymentCountsBatteryCounters() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Island", p);
        addCard("Blue Mana Battery", p).setCounters(CounterEnumType.CHARGE, 3);
        assertTrue(canPay(p, "Air Elemental"), "{3}{U}{U}: the Island and the Battery's free {U} pay two, its counters the rest");
    }

    @Test
    public void twoCounterSourcesRemoveOnlyWhatTheCostNeeds() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCards("Wastes", 2, p);
        final Card battery = addCard("Black Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 5);
        final Card silos = addCard("Sand Silos", p);
        silos.setCounters(CounterEnumType.STORAGE, 5);

        payForReal(p, "2 U U B");
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 5, "Silos makes {U}{U}, the Battery its free {B}, the Wastes {2}");
        assertEquals(silos.getCounters(CounterEnumType.STORAGE), 3);
    }

    @Test
    public void signetIsPaidByACounterSourceThatAlsoPaysAColor() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Plains", p);
        addCard("Azorius Signet", p);
        final Card battery = addCard("Blue Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 3);

        payForReal(p, "W W U U");
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 2);
    }

    @Test
    public void haruspexDoesNotRemoveTheCountersKeepingItAlive() {
        final Player p = sacrificeBoard(0, "Forest");
        final Card haruspex = addCard("Haruspex", p); // 2/2
        haruspex.setSickness(false);
        haruspex.setCounters(CounterEnumType.P1P1, 2);
        haruspex.setDamage(3);
        assertFalse(canPay(p, "Grizzly Bears"));
    }

    @Test
    public void haruspexWithUndyingMayRemoveItsLastCounters() {
        final Player p = sacrificeBoard(0, "Forest");
        final Card haruspex = addCard("Haruspex", p); // 2/2
        haruspex.setSickness(false);
        haruspex.setCounters(CounterEnumType.P1P1, 2);
        haruspex.setDamage(3);
        haruspex.addChangedCardKeywords(Lists.newArrayList("Undying"), null, false, p.getGame().getNextTimestamp(), null);
        assertTrue(canPay(p, "Grizzly Bears"));
    }

    @Test
    public void batteryPayingASignetsCostAddsNoCounterForItsOwnMana() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        final Card battery = addCard("Blue Mana Battery", p);
        battery.setCounters(CounterEnumType.CHARGE, 3);
        final SpellAbility signet = addCard("Azorius Signet", p).getManaAbilities().get(0);
        signet.setActivatingPlayer(p);

        // a mana ability's own cost is paid without caps on X
        final ManaCostBeingPaid cost = new ManaCostBeingPaid(new ManaCost(new ManaCostParser("1")));
        assertTrue(ComputerUtilMana.payManaCost(cost, signet, p, false) && cost.isPaid());
        assertEquals(battery.getCounters(CounterEnumType.CHARGE), 3);
    }

    @Test
    public void testPaymentWithAStorageLandLeavesNoXBehind() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        final Card vault = addCard("Bottomless Vault", p);
        vault.setCounters(CounterEnumType.STORAGE, 4);

        assertTrue(canPay(p, "Gravedigger")); // {3}{B}
        assertNull(vault.getManaAbilities().get(0).getXManaCostPaid());
    }

    @Test
    public void snowStorageLandStillMakesManaForASnowShard() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        final Card vault = addCard("Bottomless Vault", p);
        vault.addType("Snow");
        vault.setCounters(CounterEnumType.STORAGE, 3);

        payForReal(p, "S");
        assertEquals(vault.getCounters(CounterEnumType.STORAGE), 2);
    }

    @Test
    public void manaEstimateCountsRemovableCounters() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Plains", p);
        addCard("Blue Mana Battery", p).setCounters(CounterEnumType.CHARGE, 3);
        addCard("Bottomless Vault", p).setCounters(CounterEnumType.STORAGE, 2);

        // Plains 1, Battery {U} plus one per counter, Vault one per counter
        assertEquals(ComputerUtilMana.getAvailableManaEstimate(p), 1 + 4 + 2);
    }

    @Test
    public void nykthosChoosesTheColorThePaymentNeeds() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCards("Island", 2, p);
        addCard("Nykthos, Shrine to Nyx", p);
        addCard("Leatherback Baloth", p);
        // blue is the most prominent color, but green has as much devotion
        addCards("Merfolk of the Pearl Trident", 3, p);

        payForReal(p, "G G G");
    }

    @Test
    public void failedTestPaymentClearsTheColorPickedForNykthos() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Plains", p);
        addCard("Azorius Signet", p);
        final Card nykthos = addCard("Nykthos, Shrine to Nyx", p);
        addCard("White Knight", p);
        addCards("Merfolk of the Pearl Trident", 3, p);

        final SpellAbility sa = addCardToZone("Grizzly Bears", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        assertNull(ComputerUtilMana.getManaSourcesToPayCost(new ManaCostBeingPaid(new ManaCost(new ManaCostParser("W W W W"))), sa, p, false));

        final SpellAbility devotion = nykthos.getManaAbilities().stream().filter(ma -> ma.getApi() == ApiType.ChooseColor).findFirst().orElseThrow();
        assertEquals(devotion.getSubAbility().getManaPart().getExpressChoice(), "", "a color left behind would steer Nykthos's next activation");
    }

    @Test
    public void testPaymentCountsDevotionMana() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Nyx Lotus", p);
        addCard("Leatherback Baloth", p);
        assertTrue(canPay(p, "Leatherback Baloth"), "{G}{G}{G}: Nyx Lotus adds one {G} for each of the Baloth's");
    }

    @Test
    public void chosenPlayerManaGoesToTheAi() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Victory Chimes", p);
        payForReal(p, "1");
    }

    @Test
    public void chosenPlayerChoosesTheColorThePaymentNeeds() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Spectral Searchlight", p);
        payForReal(p, "U");
    }

    @Test
    public void chosenPlayerManaPaysWithASacrificeCost() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        addCard("Valleymaker", p).setSickness(false);
        addCard("Forest", p);
        payForReal(p, "G G G");
    }

    @Test
    public void colorChoosingFilterFixesColor() {
        final Player p = initAndCreateGame().getPlayers().get(1);
        addCard("Forest", p);
        addCard("Foraging Wickermaw", p);
        payForReal(p, "U");
    }

    /**
     * The estimate and the payment have to agree. Lion's Eye Diamond is left out on purpose: the payer never takes it for
     * a spell (it is an instant-speed ability that discards the hand, and the loops crack it by themselves), so the
     * estimate says no and the payment says no.
     */
    private void estimateAndPaymentAgree(final Player p, final String spell) {
        final SpellAbility sa = addCardToZone(spell, p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        assertTrue(ComputerUtilMana.canPayManaCost(sa, p, 0, false), "the estimate for " + spell);
        assertTrue(ComputerUtilMana.payManaCost(sa.getPayCosts(), p, sa, false), "the payment of " + spell);
    }

    @Test
    public void lotusPetalPaysForBrainstorm() {
        final Player p = sacrificeBoard(0, "Lotus Petal");
        estimateAndPaymentAgree(p, "Brainstorm");
    }

    @Test
    public void lionsEyeDiamondIsNotAnAutomaticSourceForASpell() {
        final Player p = sacrificeBoard(0, "Lion's Eye Diamond");
        final SpellAbility sa = addCardToZone("Burning Wish", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        assertFalse(ComputerUtilMana.canPayManaCost(sa, p, 0, false), "the estimate must not count the Diamond");
        assertFalse(ComputerUtilMana.payManaCost(sa.getPayCosts(), p, sa, false), "and the payer must not take it");
    }

    @Test
    public void phyrexianLifePaymentRespectsKarnsSylex() {
        final Player p = sacrificeBoard(0, "Karn's Sylex");
        p.setLife(14, null);
        final SpellAbility sa = addCardToZone("Phyrexian Metamorph", p, ZoneType.Hand).getFirstSpellAbility();
        assertFalse(ComputerUtilMana.canPayLifeForManaShard(p, sa, 2));
    }

    @Test
    public void phyrexianLifePaymentHonorsNeverPolicy() {
        final Player p = sacrificeBoard(0);
        final SpellAbility sa = addCardToZone("Mental Misstep", p, ZoneType.Hand).getFirstSpellAbility();
        assertFalse(ComputerUtilMana.canPayLifeForManaShard(p, sa, 2));
    }

    @Test
    public void phyrexianLifePaymentHonorsOnFatalDamagePolicy() {
        final Player p = sacrificeBoard(0);
        final SpellAbility sa = addCardToZone("Gut Shot", p, ZoneType.Hand).getFirstSpellAbility();
        assertFalse(ComputerUtilMana.canPayLifeForManaShard(p, sa, 2));
        p.getGame().getPlayers().get(0).setLife(1, null);
        assertTrue(ComputerUtilMana.canPayLifeForManaShard(p, sa, 2));
    }

    /** A player in their own main phase. */
    private Player auraBoard() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        return p;
    }

    private Card enchant(final Player p, final String aura, final Card land) {
        final Card c = addCard(aura, p);
        c.attachToEntity(land, null);
        p.getGame().getAction().checkStateEffects(true);
        return c;
    }

    @Test
    public void auraChosenColorPaysAShard() {
        final Player p = auraBoard();
        final Card forest = addCard("Forest", p);
        enchant(p, "Utopia Sprawl", forest).setChosenColors(Lists.newArrayList("blue"));
        assertTrue(canPay(p, "Coral Merfolk"));
        payForReal(p, "1 U");
        assertTrue(forest.isTapped());
    }

    @Test
    public void auraAnyColorIgnoresMostCommonColorInHand() {
        final Player p = auraBoard();
        enchant(p, "Fertile Ground", addCard("Forest", p));
        addCard("Forest", p);
        for (int i = 0; i < 3; i++) {
            addCardToZone("Coral Merfolk", p, ZoneType.Hand);
        }
        assertTrue(canPay(p, "Goblin Piker"));
        payForReal(p, "1 R");
    }

    @Test
    public void auraAnyColorMakesThePlannedColor() {
        final Player p = auraBoard();
        enchant(p, "Fertile Ground", addCard("Forest", p));
        addCard("Plains", p);
        assertTrue(canPay(p, "Azorius First-Wing"));
        payForReal(p, "W U");
    }

    @Test
    public void auraColorsKeepThePlainsForWhite() {
        final Player p = auraBoard();
        enchant(p, "Utopia Sprawl", addCard("Forest", p)).setChosenColors(Lists.newArrayList("blue"));
        enchant(p, "Fertile Ground", addCard("Forest", p));
        addCard("Plains", p);
        // both Forests are needed for blue, so the Plains has to pay {W}
        payForReal(p, "W U U");
    }

    @Test
    public void auraAnyColorPaysTheShardItsLandLeaves() {
        final Player p = auraBoard();
        enchant(p, "Fertile Ground", addCard("Forest", p));
        addCard("Island", p);
        // the Forest pays {G}, so the extra mana has to be blue
        assertTrue(canPay(p, "Voidslime"));
        payForReal(p, "G U U");
    }
}
