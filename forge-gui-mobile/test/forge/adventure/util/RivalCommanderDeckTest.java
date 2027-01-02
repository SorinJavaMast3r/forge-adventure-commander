package forge.adventure.util;

import forge.adventure.data.EnemyData;
import forge.adventure.util.RivalCommanderDeck.Tier;
import org.testng.Assert;
import org.testng.annotations.Test;

public class RivalCommanderDeckTest {
    private static Tier tier(int life, float difficulty, boolean boss) {
        EnemyData data = new EnemyData();
        data.life = life;
        data.difficulty = difficulty;
        data.boss = boss;
        return Tier.of(data);
    }

    @Test
    public void tiersFollowTheDifficultyOfTheEnemy() {
        Assert.assertEquals(tier(10, 0.1f, false), Tier.NOVICE);
        Assert.assertEquals(tier(15, 0.1f, false), Tier.REGULAR);
        Assert.assertEquals(tier(12, 1f, false), Tier.REGULAR);
        Assert.assertEquals(tier(25, 0.1f, false), Tier.VETERAN);
        Assert.assertEquals(tier(20, 2f, false), Tier.VETERAN);
        Assert.assertEquals(tier(18, 2f, true), Tier.BOSS);
        Assert.assertEquals(tier(80, 0f, false), Tier.BOSS);
    }
}
