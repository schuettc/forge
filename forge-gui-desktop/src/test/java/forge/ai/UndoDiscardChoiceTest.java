package forge.ai;

import com.google.common.collect.Lists;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.CardCollection;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.undo.UndoManager;
import forge.game.zone.ZoneType;
import forge.gui.interfaces.IGuiGame;
import forge.player.LobbyPlayerHuman;
import forge.player.PlayerControllerHuman;
import org.mockito.Mockito;
import org.testng.annotations.Test;

import java.util.List;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Choosing a card from another player's hand (Duress) shows the hand without a reveal, and still ends the undo history of
 * the seat that looks: what it saw can't be taken back.
 */
public class UndoDiscardChoiceTest extends AITest {

    @Test(timeOut = 30000)
    public void seeingAHandToChooseADiscardEndsTheOtherSeatsHistory() throws Exception {
        final List<RegisteredPlayer> players = Lists.newArrayList(
                new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerHuman("kept")),
                new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerHuman("other")));
        final GameRules rules = new GameRules(GameType.Constructed);
        final Game game = new Game(players, rules, new Match(rules, players, "Test"));
        game.setAge(GameStage.Play);
        final Player kept = game.getPlayers().get(0);
        final Player other = game.getPlayers().get(1);
        for (final Player p : game.getPlayers()) {
            ((PlayerControllerHuman) p.getController()).setGui(Mockito.mock(IGuiGame.class));
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, other);
        addCardToZone("Grizzly Bears", kept, ZoneType.Hand);
        final SpellAbility duress = addCardToZone("Duress", other, ZoneType.Hand).getFirstSpellAbility();
        duress.setActivatingPlayer(other);

        final UndoManager undo = game.getUndoManager();
        undo.keepFor(kept);
        undo.checkpoint(game, other);
        other.setLife(18, null);
        undo.checkpoint(game, other);
        assertTrue(undo.canUndo(other));

        final PlayerControllerHuman chooser = (PlayerControllerHuman) other.getController();
        final CardCollection hand = new CardCollection(kept.getCardsIn(ZoneType.Hand));
        final Thread choice = new Thread(() -> chooser.chooseCardsToDiscardFrom(kept, duress, new CardCollection(hand), 1, 1,
                new DelayedReveal(hand, ZoneType.Hand, PlayerView.get(kept))));
        choice.setDaemon(true);
        choice.start();
        while (choice.isAlive() && chooser.getInputQueue().getInput() == null) {
            Thread.onSpinWait();
        }
        assertFalse(undo.canUndo(other), "the hand was seen");
        chooser.getInputQueue().clearInputs();
    }
}
