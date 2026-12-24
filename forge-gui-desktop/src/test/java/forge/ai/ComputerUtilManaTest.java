package forge.ai;

import forge.ai.simulation.SimulationTest;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostParser;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamesimulationtests.util.PlayerControllerForTests;
import org.testng.annotations.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Auto payment should not tap every untapped source of one colour when the same cost can be paid
 * while leaving at least one source of each colour untapped. The number of sources used never changes.
 * A test payment counts a mana ability that sacrifices another permanent once for each permanent it can sacrifice.
 */
public class ComputerUtilManaTest extends SimulationTest {

    /**
     * Pays the cost in test mode with the given basic lands and returns how many of each land
     * name stay untapped. Land specs look like "Swamp:4".
     */
    private Map<String, Integer> payAndCountUntapped(final String cost, final int expectedTapped, final String... landSpecs) {
        return payAndCountUntapped(cost, expectedTapped, new String[0], landSpecs);
    }

    private Map<String, Integer> payAndCountUntapped(final String cost, final int expectedTapped, final String[] hand, final String... landSpecs) {
        Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);

        final Map<String, Integer> untapped = new HashMap<>();
        for (final String spec : landSpecs) {
            final String[] parts = spec.split(":");
            final int count = Integer.parseInt(parts[1]);
            for (int i = 0; i < count; i++) {
                // creatures that make mana must be able to tap right away
                addCard(parts[0], p).setSickness(false);
            }
            untapped.put(parts[0], count);
        }

        for (final String name : hand) {
            addCardToZone(name, p, ZoneType.Hand);
        }

        // any spell will do as the host, only the cost matters
        final Card host = addCardToZone("Grizzly Bears", p, ZoneType.Hand);
        final SpellAbility sa = host.getFirstSpellAbility();
        sa.setActivatingPlayer(p);

        final ManaCostBeingPaid toPay = new ManaCostBeingPaid(new ManaCost(new ManaCostParser(cost)));
        final CardCollection used = ComputerUtilMana.getManaSourcesToPayCost(toPay, sa, p, false);
        assertNotNull(used, "cost " + cost + " should be payable");
        assertEquals(used.size(), expectedTapped, "number of sources tapped for " + cost);

        for (final Card c : used) {
            untapped.merge(c.getName(), -1, Integer::sum);
        }
        return untapped;
    }

    private static void assertLeft(final Map<String, Integer> untapped, final String... lands) {
        for (final String land : lands) {
            assertTrue(untapped.get(land) >= 1, "expected at least one untapped " + land + ", got " + untapped);
        }
    }

    @Test
    public void genericPartKeepsBothColoursAvailable() {
        // {3}{B} with 4 Swamp + 2 Island: 3 Swamp + 1 Island leaves one of each
        assertLeft(payAndCountUntapped("3 B", 4, "Swamp:4", "Island:2"), "Swamp", "Island");
    }

    @Test
    public void genericPartPrefersTheOtherColour() {
        // {1}{B} with 2 Swamp + 4 Island: must not use both Swamps
        assertLeft(payAndCountUntapped("1 B", 2, "Swamp:2", "Island:4"), "Swamp", "Island");
    }

    @Test
    public void hybridShardLeavesBothColoursAvailable() {
        // {U/B} with 1 Swamp + 2 Island: pay with an Island so the Swamp stays
        assertLeft(payAndCountUntapped("U/B", 1, "Swamp:1", "Island:2"), "Swamp", "Island");
    }

    @Test
    public void coloredShardDoesNotDrainItsColour() {
        // {3}{W} with 2 Plains + 4 Island: only one Plains is needed
        assertLeft(payAndCountUntapped("3 W", 4, "Plains:2", "Island:4"), "Plains", "Island");
    }

    @Test
    public void threeColoursAreAllKept() {
        // {2}{R} with 2 of each of three types: one Mountain for R, the generic from Forest and Plains
        assertLeft(payAndCountUntapped("2 R", 3, "Mountain:2", "Forest:2", "Plains:2"), "Mountain", "Forest", "Plains");
    }

    @Test
    public void multiColourSourcesKeepWhatTheHandNeeds() {
        // {X}{G}{G} with X=2: Vigorbloom Charm {G}{W} is in hand, so a Plains and a green source must stay
        final Map<String, Integer> untapped = payAndCountUntapped("2 G G", 4, new String[] { "Vigorbloom Charm" },
                "Plains:2", "Forest:1", "Formidable Commons:2", "Greenhouse Propagator:1");
        assertLeft(untapped, "Plains");
        assertTrue(untapped.get("Forest") + untapped.get("Formidable Commons") + untapped.get("Greenhouse Propagator") >= 1,
                "expected a green source to stay untapped, got " + untapped);
    }

    @Test
    public void unavoidableDrainStillPaysWithSameNumberOfLands() {
        // {2}{B} with 2 Swamp + 2 Island taps 3 of 4 lands, so one colour is gone either way
        final Map<String, Integer> untapped = payAndCountUntapped("2 B", 3, "Swamp:2", "Island:2");
        assertEquals(untapped.get("Swamp") + untapped.get("Island"), 1);
    }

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
}
