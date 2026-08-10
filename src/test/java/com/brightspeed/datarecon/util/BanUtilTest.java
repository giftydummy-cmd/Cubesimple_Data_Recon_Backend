package com.brightspeed.datarecon.util;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plain unit tests. Deliberately no {@code @SpringBootTest}: booting the context would create the
 * BigQuery client and run the startup connectivity query, which must not happen during a build.
 */
class BanUtilTest {

    @Test
    void cleanTrimsDropsBlanksAndDeduplicates() {
        List<String> cleaned = BanUtil.clean(Arrays.asList("  BAN001 ", "", null, "BAN002", "BAN001"));
        assertEquals(List.of("BAN001", "BAN002"), cleaned);
    }

    @Test
    void cleanOfNullIsEmpty() {
        assertTrue(BanUtil.clean(null).isEmpty());
    }

    @Test
    void normalizeUpperCasesAndTrims() {
        assertEquals("BAN001", BanUtil.normalize("  ban001 "));
        assertEquals("", BanUtil.normalize(null));
    }

    @Test
    void normalizeAllDeduplicatesCaseCollisions() {
        assertEquals(List.of("BAN001", "BAN002"),
                BanUtil.normalizeAll(List.of("ban001", "BAN001", "Ban002")));
    }
}
