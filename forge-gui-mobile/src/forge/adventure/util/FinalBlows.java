package forge.adventure.util;

import com.google.common.eventbus.Subscribe;
import forge.game.Game;
import forge.game.player.GameLossReason;
import forge.game.event.GameEventPlayerDamaged;
import forge.game.event.GameEventPlayerLivesChanged;
import forge.game.event.GameEventPlayerPoisoned;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Remembers who last hurt each player of a game, to tell whom a player finished off.
 * Subscribe it to the events of the game, which arrive on the game's own thread.
 */
public class FinalBlows {
    private static final Set<GameLossReason> BY_A_BLOW = EnumSet.of(GameLossReason.LifeReachedZero,
            GameLossReason.Poisoned, GameLossReason.CommanderDamage);

    private final Game game;
    private final Map<PlayerView, PlayerView> lastBlow = new HashMap<>();
    /** Players whose damage was announced, but not yet taken from their life. */
    private final Set<PlayerView> damaged = new HashSet<>();

    public FinalBlows(Game game) {
        this.game = game;
    }

    @Subscribe
    public void onDamage(GameEventPlayerDamaged event) {
        if (event.amount() <= 0 || event.source() == null)
            return;
        lastBlow.put(event.target(), event.source().getController());
        if (!event.infect())
            damaged.add(event.target());
    }

    @Subscribe
    public void onPoison(GameEventPlayerPoisoned event) {
        if (event.amount() > 0)
            lastBlow.put(event.receiver(), event.source());
    }

    /** Life lost without damage belongs to whoever controls the resolving spell or ability, or else was a payment. */
    @Subscribe
    public void onLifeChanged(GameEventPlayerLivesChanged event) {
        if (event.newLives() >= event.oldLives() || damaged.remove(event.player()))
            return;
        SpellAbility cause = game.getStack().getResolvingAbility();
        Player causer = cause == null ? null : cause.getActivatingPlayer();
        lastBlow.put(event.player(), causer == null ? event.player() : causer.getView());
    }

    /** Everybody that the given player finished off: with damage, life loss or poison, but not by milling. */
    public Set<RegisteredPlayer> by(RegisteredPlayer killer) {
        Set<RegisteredPlayer> victims = new HashSet<>();
        for (Player player : game.getRegisteredPlayers()) {
            if (player.getRegisteredPlayer() == killer || player.getOutcome() == null || !BY_A_BLOW.contains(player.getOutcome().lossState))
                continue;
            PlayerView last = lastBlow.get(player.getView());
            if (last != null && last.equals(viewOf(killer)))
                victims.add(player.getRegisteredPlayer());
        }
        return victims;
    }

    private PlayerView viewOf(RegisteredPlayer registered) {
        for (Player player : game.getRegisteredPlayers()) {
            if (player.getRegisteredPlayer() == registered)
                return player.getView();
        }
        return null;
    }
}
