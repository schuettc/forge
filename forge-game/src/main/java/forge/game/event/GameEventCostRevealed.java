package forge.game.event;

import java.util.Collection;
import java.util.List;

import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbility;

/**
 * Cards about to be revealed to pay a cost: who pays, the cards, the card whose ability the cost is for (its host)
 * and what paying it buys. Fired just before the reveal, so a listener can tell a cost's reveal from one a resolving
 * spell makes.
 */
public record GameEventCostRevealed(PlayerView payer, Collection<CardView> cards, CardView source, Purpose purpose)
        implements GameEvent {

    /** What a reveal paid for. */
    public enum Purpose {
        /** An unless-cost on an enters-tapped replacement: reveal or it enters tapped (Gilt-Leaf Palace). */
        ENTERS_UNTAPPED,
        /** A cost of casting the spell (Living Destiny). */
        CAST,
        /** A cost of activating an ability. */
        ACTIVATE,
        /** Any other cost. */
        OTHER
    }

    public GameEventCostRevealed {
        cards = List.copyOf(cards);
    }

    public GameEventCostRevealed(Player payer, Iterable<Card> cards, SpellAbility ability) {
        this(PlayerView.get(payer), CardView.getCollection(cards),
                ability == null ? null : CardView.get(ability.getHostCard()), purposeOf(ability));
    }

    /** What paying a cost of {@code ability} buys. */
    public static Purpose purposeOf(SpellAbility ability) {
        if (ability == null) {
            return Purpose.OTHER;
        }
        if (ability.hasParam("UnlessCost")) {
            return ability.getApi() == ApiType.Tap && ability.hasParam("ETB") ? Purpose.ENTERS_UNTAPPED : Purpose.OTHER;
        }
        if (ability.isSpell()) {
            return Purpose.CAST;
        }
        if (ability.isActivatedAbility()) {
            return Purpose.ACTIVATE;
        }
        return Purpose.OTHER;
    }

    @Override
    public <T> T visit(IGameEventVisitor<T> visitor) {
        return visitor.visit(this);
    }

    @Override
    public String toString() {
        return "" + payer + " reveals " + cards + " to pay a cost for " + source + " (" + purpose + ")";
    }
}
