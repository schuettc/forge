package forge.game;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Consumer;

public class GameRules {
    public enum LegendRule {
        PER_PLAYER, // each player keeps one of each name (current rules)
        ALL_DIE, // every copy goes, whoever controls it (Champions of Kamigawa to Magic 2014)
        NEWER_DIES // the oldest copy stays, whoever controls it (before Champions of Kamigawa)
    }

    public enum PlaneswalkerUniquenessRule {
        OFF, // current rules
        WORLD_WIDE, // planeswalkers sharing a type all go, whoever controls them (Lorwyn to Magic 2014)
        PER_PLAYER // a player keeps one of those sharing a type (Magic 2014 to Ixalan)
    }

    private final GameType gameType;
    private boolean manaBurn;
    private boolean orderCombatants;
    private LegendRule legendRule = LegendRule.PER_PLAYER;
    private PlaneswalkerUniquenessRule planeswalkerUniquenessRule = PlaneswalkerUniquenessRule.OFF;
    // the index (in game.getPlayers()) of the player who chooses play or draw in a fresh game, as the loser of the last game would; -1 is off
    private int startingPlayerChooser = -1;
    // timewalk's stacked deals: run once the libraries are shuffled, before the opening draw; null is off
    private Consumer<Game> librariesReady;
    // timewalk's stacked deals: the index (in game.getPlayers()) of the player who plays first in a fresh game, with no coin toss or choice; -1 is off
    private int startingPlayer = -1;
    // timewalk's stacked deals: nobody mulligans, as in a puzzle
    private boolean skipMulligans;
    private boolean combatDamageUsesStack;
    private int poisonCountersToLose = 10; // is commonly 10, but turns into 15 for 2HG
    private int gamesPerMatch = 3;
    private int gamesToWinMatch = 2;
    private boolean playForAnte = false;
    private boolean matchAnteRarity = false;
    private boolean anteIncludeBasicLands = false;
    private boolean AISideboardingEnabled = false;
    private boolean sideboardForAI = false;
    private boolean allowCheatShuffle = false;
    private final Set<GameType> appliedVariants = EnumSet.noneOf(GameType.class);
    private int simTimeout = 120;

    // it's a preference, not rule... but I could hardly find a better place for it
    private boolean useGrayText;

    // whether to warn about cards AI can't play well
    private boolean warnAboutAICards = true;

    public GameRules(final GameType type) {
        this.gameType = type;
    }

    public GameType getGameType() {
        return gameType;
    }

    public boolean hasManaBurn() {
        return manaBurn;
    }
    public void setManaBurn(final boolean manaBurn) {
        this.manaBurn = manaBurn;
    }

    public boolean hasOrderCombatants() {
        return orderCombatants;
    }
    public void setOrderCombatants(final boolean ordered) {
        this.orderCombatants = ordered;
    }

    public LegendRule getLegendRule() {
        return legendRule;
    }
    public void setLegendRule(final LegendRule legendRule) {
        this.legendRule = legendRule;
    }

    public PlaneswalkerUniquenessRule getPlaneswalkerUniquenessRule() {
        return planeswalkerUniquenessRule;
    }
    public void setPlaneswalkerUniquenessRule(final PlaneswalkerUniquenessRule planeswalkerUniquenessRule) {
        this.planeswalkerUniquenessRule = planeswalkerUniquenessRule;
    }

    /** Before Magic 2010 (Comprehensive Rules of February 2004, 310.1): combat damage goes on the stack and is dealt when it resolves. */
    public boolean hasCombatDamageOnStack() {
        return combatDamageUsesStack;
    }
    public void setCombatDamageOnStack(final boolean onStack) {
        this.combatDamageUsesStack = onStack;
    }

    /** A fresh game where this player (by index in the game's players) chooses to play or draw, as if they had lost the last game, in place of the coin toss; -1 (the default) leaves the coin toss. */
    public int getStartingPlayerChooser() {
        return startingPlayerChooser;
    }
    public void setStartingPlayerChooser(final int playerIndex) {
        this.startingPlayerChooser = playerIndex;
    }

    /** timewalk's stacked deals: run by Match.startGame right after the libraries are shuffled (prepareAllZones), before ante and the opening draw; null (the default) runs nothing. */
    public Consumer<Game> getLibrariesReady() {
        return librariesReady;
    }
    public void setLibrariesReady(final Consumer<Game> hook) {
        this.librariesReady = hook;
    }

    /** timewalk's stacked deals: in a fresh game this player (by index in the game's players) plays first, with no coin toss and no play-or-draw choice; -1 (the default) leaves the coin toss and the chooser. */
    public int getStartingPlayer() {
        return startingPlayer;
    }
    public void setStartingPlayer(final int playerIndex) {
        this.startingPlayer = playerIndex;
    }

    /** timewalk's stacked deals: true skips the mulligan step, as a puzzle game does; false (the default) leaves it. */
    public boolean isSkipMulligans() {
        return skipMulligans;
    }
    public void setSkipMulligans(final boolean skip) {
        this.skipMulligans = skip;
    }

    public int getPoisonCountersToLose() {
        return hasAppliedVariant(GameType.TwoHeadedGiant) ? 15 : poisonCountersToLose; // 810.8d
    }
    public void setPoisonCountersToLose(final int amount) {
        this.poisonCountersToLose = amount;
    }

    public int getGamesPerMatch() {
        return gamesPerMatch;
    }
    public void setGamesPerMatch(final int gamesPerMatch) {
        this.gamesPerMatch = gamesPerMatch;
        this.gamesToWinMatch = gamesPerMatch / 2 + 1;
    }

    public boolean useAnte() {
        return playForAnte;
    }
    public void setPlayForAnte(final boolean useAnte) {
        this.playForAnte = useAnte;
    }

    public boolean getMatchAnteRarity() {
        return matchAnteRarity;
    }
    public void setMatchAnteRarity(final boolean matchRarity) {
        matchAnteRarity = matchRarity;
    }

    public boolean getAnteIncludeBasicLands() {
        return anteIncludeBasicLands;
    }
    public void setAnteIncludeBasicLands(final boolean includeBasicLands) {
        anteIncludeBasicLands = includeBasicLands;
    }

    public boolean getSideboardForAI() {
        return sideboardForAI;
    }
    public void setSideboardForAI(final boolean sideboard) {
        sideboardForAI = sideboard;
    }

    public boolean getAISideboardingEnabled() {
        return AISideboardingEnabled;
    }
    public void setAISideboardingEnabled(final boolean aiSideboarding) {
        AISideboardingEnabled = aiSideboarding;
    }

    public boolean isAllowCheatShuffle() {
        return allowCheatShuffle;
    }
    public void setAllowCheatShuffle(boolean allowCheatShuffle) {
        this.allowCheatShuffle = allowCheatShuffle;
    }

    public int getGamesToWinMatch() {
        return gamesToWinMatch;
    }

    public void setAppliedVariants(final Set<GameType> appliedVariants) {
        if (appliedVariants != null && !appliedVariants.isEmpty())
            this.appliedVariants.addAll(appliedVariants);
    }

    public void addAppliedVariant(final GameType variant) {
        this.appliedVariants.add(variant);
    }

    public boolean hasAppliedVariant(final GameType variant) {
        return appliedVariants.contains(variant);
    }

    public boolean hasCommander() {
        return appliedVariants.contains(GameType.Commander)
                || appliedVariants.contains(GameType.Oathbreaker)
                || appliedVariants.contains(GameType.TinyLeaders)
                || appliedVariants.contains(GameType.Brawl)
                || appliedVariants.contains(GameType.DuelCommander);
    }

    /** Teams take turns and hold priority together (CR 805), as in Two-Headed Giant. */
    public boolean hasSharedTeamTurns() {
        return appliedVariants.contains(GameType.TwoHeadedGiant);
    }

    public boolean useGrayText() {
        return useGrayText;
    }
    public void setUseGrayText(final boolean useGrayText) {
        this.useGrayText = useGrayText;
    }

    public boolean warnAboutAICards() {
        return warnAboutAICards;
    }
    public void setWarnAboutAICards(final boolean warnAboutAICards) {
        this.warnAboutAICards = warnAboutAICards;
    }

    public int getSimTimeout() {
        return this.simTimeout;
    }

    public void setSimTimeout(final int duration) {
        this.simTimeout = duration;
    }
}
