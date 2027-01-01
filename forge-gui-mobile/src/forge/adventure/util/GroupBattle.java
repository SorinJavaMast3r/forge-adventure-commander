package forge.adventure.util;

import com.badlogic.gdx.utils.Array;
import forge.adventure.character.EnemySprite;
import forge.adventure.data.BiomeData;
import forge.adventure.data.EnemyData;
import forge.adventure.data.WorldData;
import forge.util.Aggregates;
import forge.util.MyRandom;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Multiplayer battles for Adventure's Commander modes (fork feature, kept in one place so upstream merges stay easy).
 * Every fight is a free-for-all against up to three rivals. In a boss fight they are the boss and two adventurers who
 * are after the same treasure. Events keep their own rules.
 */
public final class GroupBattle {
    public static final int MAX_OPPONENTS = 3;
    /** Chance of a group of one and of two; the rest are groups of three. */
    private static final float CHANCE_ONE = 0.15f;
    private static final float CHANCE_TWO = 0.35f;
    /** Chance that a dungeon enemy is joined by two rivals instead of one. */
    private static final float CHANCE_TWO_RIVALS = 0.65f;
    /** A similar rival is drawn at random among this many best matches, so it is not always the same one. */
    private static final int BEST_MATCHES = 8;

    /** Weaker characters, such as farmers and apprentices, do not go after a boss. */
    private static final int ADVENTURER_MIN_LIFE = 18;

    private static final Set<String> ADVENTURER_TAGS = Set.of("Human", "Holy", "Knight", "Soldier", "Angel");
    private static final Set<String> VILLAIN_TAGS = Set.of("Evil", "Undead", "Demon", "Unholy", "Boss", "Phyrexian",
            "Vampire", "Zombie", "Devil", "Criminal", "Bandit", "Cultist", "Monster");
    /** Tags too common to tell that two enemies belong together. */
    private static final Set<String> GENERIC_TAGS = Set.of("Boss", "Humanoid", "Intelligent", "Leader");

    /** One AI seat of the match. Index is the position in the sprite's nextEnemy chain. */
    public record Seat(EnemySprite sprite, EnemyData data, int index, int team) {
        /** In a group, the others of an enemy's chain go by their own names. */
        public String name() { return index == 0 ? sprite.getDisplayName() : data.getDisplayName(); }
    }

    private GroupBattle() { }

    /** What a player gets for a beaten rival after losing the battle: half the cards, gold and shards, and nothing unique. */
    public static Array<Reward> partOf(Array<Reward> loot) {
        Array<Reward> cards = new Array<>();
        Array<Reward> part = new Array<>();
        for (int i = 0; i < loot.size; i++) {
            Reward reward = loot.get(i);
            int half = reward.getCount() / 2;
            if (reward.getType() == Reward.Type.Card)
                cards.add(reward);
            else if (half > 0 && (reward.getType() == Reward.Type.Gold || reward.getType() == Reward.Type.Shards))
                part.add(new Reward(reward.getType(), half));
        }
        cards.shuffle();
        cards.truncate((cards.size + 1) / 2);
        cards.addAll(part);
        return cards;
    }

    public static boolean isEnabled() {
        return Current.player().isCommanderMode();
    }

    public static int rollGroupSize() {
        return groupSize(MyRandom.getRandom().nextFloat());
    }

    static int groupSize(float roll) {
        if (roll < CHANCE_ONE)
            return 1;
        return roll < CHANCE_ONE + CHANCE_TWO ? 2 : MAX_OPPONENTS;
    }

    /**
     * The AI seats of a match: the enemy, those who join the fight and then its own nextEnemy chain.
     * @param freeForAll splits up enemies that the data puts on one team, so nobody has to fight three against one.
     *                   Without it and without rivals, the chain is played exactly as upstream does.
     */
    public static List<Seat> seats(EnemySprite enemy, List<EnemySprite> rivals, boolean freeForAll) {
        List<Seat> seats = new ArrayList<>();
        boolean grouped = freeForAll || !rivals.isEmpty();
        seats.add(new Seat(enemy, enemy.getData(), 0, grouped ? 1 : enemy.getData().teamNumber)); // the player is team 0
        for (EnemySprite rival : rivals)
            seats.add(new Seat(rival, rival.getData(), 0, seats.size() + 1));
        int limit = grouped ? MAX_OPPONENTS : 8;
        int index = 1;
        for (EnemyData next = enemy.getData().nextEnemy; next != null && seats.size() < limit; next = next.nextEnemy)
            seats.add(new Seat(enemy, next, index++, grouped ? seats.size() + 1 : next.teamNumber));
        return seats;
    }

    /** How many can join a fight, besides the enemy and those it always brings along. */
    private static int freeSeats(EnemySprite enemy) {
        int free = MAX_OPPONENTS - 1;
        for (EnemyData next = enemy.getData().nextEnemy; next != null; next = next.nextEnemy)
            free--;
        return Math.max(0, free);
    }

    /** Who joins a fight on the world map: the nearest enemies in sight, or adventurers in a boss fight. */
    public static List<EnemySprite> forWorld(EnemySprite enemy, List<EnemySprite> inSight) {
        if (!isEnabled())
            return Collections.emptyList();
        if (enemy.getData().boss)
            return adventurers(enemy);
        return inSight.stream()
                .filter(other -> other != enemy && !other.getData().boss)
                .sorted(Comparator.comparingDouble(other -> other.pos().dst2(enemy.pos())))
                .limit(freeSeats(enemy))
                .collect(Collectors.toList());
    }

    /** Who joins a fight inside a map, where enemies are placed by hand, so the rivals are newcomers. */
    public static List<EnemySprite> forMap(EnemySprite enemy, BiomeData biome) {
        if (!isEnabled())
            return Collections.emptyList();
        if (enemy.getData().boss)
            return adventurers(enemy);
        int count = Math.min(freeSeats(enemy), MyRandom.getRandom().nextFloat() < CHANCE_TWO_RIVALS ? 2 : 1);
        List<EnemySprite> rivals = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            EnemyData rival = localRival(biome);
            if (rival == null)
                rival = similarTo(enemy.getData());
            if (rival != null)
                rivals.add(new EnemySprite(rival));
        }
        return rivals;
    }

    /** Who joins a round of an arena: two more fighters of the kind that the arena hosts. */
    public static List<EnemySprite> forArena(EnemySprite enemy, String[] enemyPool) {
        if (!isEnabled())
            return Collections.emptyList();
        List<EnemyData> pool = new ArrayList<>();
        for (String name : enemyPool) {
            EnemyData data = WorldData.getEnemy(name);
            if (canJoin(data) && !pool.contains(data))
                pool.add(data);
        }
        return pick(pool, enemy);
    }

    private static List<EnemySprite> adventurers(EnemySprite boss) {
        return pick(candidates(data -> data.life >= ADVENTURER_MIN_LIFE && isAdventurer(data)), boss);
    }

    /** Fills the free seats of a fight with different enemies, or with similar ones if there are not enough. */
    private static List<EnemySprite> pick(List<EnemyData> pool, EnemySprite enemy) {
        pool.remove(enemy.getData());
        Collections.shuffle(pool, MyRandom.getRandom());
        List<EnemySprite> rivals = new ArrayList<>();
        for (int i = 0; i < freeSeats(enemy); i++) {
            EnemyData rival = i < pool.size() ? pool.get(i) : similarTo(enemy.getData());
            if (rival != null)
                rivals.add(new EnemySprite(rival));
        }
        return rivals;
    }

    private static EnemyData localRival(BiomeData biome) {
        if (biome == null || biome.getEnemyList().isEmpty())
            return null;
        for (int i = 0; i < 10; i++) {
            EnemyData data = biome.getEnemy(1.0f);
            if (canJoin(data))
                return data;
        }
        return null;
    }

    static boolean isAdventurer(EnemyData data) {
        List<String> tags = tags(data);
        return tags.stream().anyMatch(ADVENTURER_TAGS::contains) && tags.stream().noneMatch(VILLAIN_TAGS::contains)
                && !data.getName().startsWith("Corrupted") && !data.getName().startsWith("Fallen");
    }

    private static EnemyData similarTo(EnemyData leader) {
        List<EnemyData> others = candidates(data -> !data.getName().equals(leader.getName()));
        others.sort(Comparator.comparingInt((EnemyData data) -> similarity(leader, data)).reversed());
        return others.isEmpty() ? null : Aggregates.random(others.subList(0, Math.min(BEST_MATCHES, others.size())));
    }

    /** Shared colors count double, because they are what makes two decks alike; colors the leader lacks count against. */
    static int similarity(EnemyData leader, EnemyData other) {
        Set<Character> leaderColors = colors(leader);
        int score = 0;
        for (char color : colors(other))
            score += leaderColors.contains(color) ? 2 : -1;
        Set<String> shared = new HashSet<>(tags(leader));
        shared.retainAll(tags(other));
        shared.removeAll(GENERIC_TAGS);
        return score + shared.size();
    }

    private static List<EnemyData> candidates(Predicate<EnemyData> filter) {
        List<EnemyData> result = new ArrayList<>();
        for (EnemyData data : new Array.ArrayIterator<>(WorldData.getAllEnemies())) {
            if (canJoin(data) && filter.test(data))
                result.add(data);
        }
        return result;
    }

    private static boolean canJoin(EnemyData data) {
        return data != null && !data.boss && !data.copyPlayerDeck && data.nextEnemy == null
                && data.deck != null && data.deck.length > 0;
    }

    private static List<String> tags(EnemyData data) {
        //some enemies have null entries in their data
        return data.questTags == null ? Collections.emptyList() : Arrays.stream(data.questTags).filter(Objects::nonNull).collect(Collectors.toList());
    }

    private static Set<Character> colors(EnemyData data) {
        Set<Character> colors = new HashSet<>();
        if (data.colors != null) {
            for (char color : data.colors.toUpperCase(Locale.ROOT).toCharArray())
                colors.add(color);
        }
        return colors;
    }
}
