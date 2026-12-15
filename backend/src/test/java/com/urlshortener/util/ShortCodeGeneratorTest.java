package com.urlshortener.util;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Plain unit test: no Spring, no DB, runs in milliseconds. */
class ShortCodeGeneratorTest {

    private final ShortCodeGenerator generator = new ShortCodeGenerator();

    @Test
    void everyCodeIsSevenCharactersFromTheAlphabet() {
        for (int i = 0; i < 10_000; i++) {
            assertThat(generator.next()).matches("[0-9a-zA-Z]{7}");
        }
    }

    @Test
    void codesDoNotRepeatInPractice() {
        // 100,000 codes out of 3.5 trillion: the chance of even one repeat is about 0.14%
        // (birthday problem), so this test is reliable. The real guarantee is still the DB index.
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 100_000; i++) {
            seen.add(generator.next());
        }
        assertThat(seen).hasSize(100_000);
    }

    @Test
    void everyCharacterIsUsedRoughlyEqually() {
        // 700,000 characters / 62 symbols = about 11,290 each. A biased generator (e.g. one that
        // used "random % 62" on a byte) would show some symbols far more often than others.
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < 100_000; i++) {
            for (char c : generator.next().toCharArray()) {
                counts.merge(c, 1, Integer::sum);
            }
        }
        assertThat(counts).hasSize(62);
        assertThat(counts.values()).allSatisfy(n -> assertThat(n).isBetween(10_500, 12_100));
    }
}
