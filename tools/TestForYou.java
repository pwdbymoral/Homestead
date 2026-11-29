package com.homestead.launcher;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Checks the taste scoring. After build.sh:
 * javac -cp classes:$ANDROID_JAR -d /tmp/t tools/TestForYou.java
 * java -ea -cp /tmp/t:classes:$ANDROID_JAR com.homestead.launcher.TestForYou
 */
public class TestForYou {
    public static void main(String[] x) {
        TasteModel m = new TasteModel();
        for (int i = 0; i < 3; i++) m.learn(Arrays.asList("g:Drama", "k:heist"), 1);
        m.learn(Arrays.asList("g:Drama", "k:war"), -1);
        List<String> heist = Arrays.asList("g:Drama", "k:heist"), plain = Arrays.asList("g:Drama", "k:new"),
                war = Arrays.asList("g:Drama", "k:war");
        Map<String, Integer> df = TasteModel.count(Arrays.asList(heist, plain, war));
        double h = m.score(heist, df, 3), p = m.score(plain, df, 3), w = m.score(war, df, 3);
        assert h > p && p > w && w < 0 : h + " " + p + " " + w;
        assert m.score(Arrays.<String>asList(), df, 3) == 0;
        assert ForYou.blend(new double[] {1, -1}) < ForYou.blend(new double[] {0.2, 0.2});
        assert ForYou.blend(new double[] {1, 0}) == 0.125 && ForYou.blend(new double[] {1, 1}) == 1;
        assert ForYou.spread(Arrays.asList("a", "a", "a", "b"), 2, 20).equals(Arrays.asList(0, 1, 3, 2));
        assert ForYou.spread(Arrays.asList("a", "a", "a"), 1, 20).size() == 3;
        System.out.println("ok");
    }
}
