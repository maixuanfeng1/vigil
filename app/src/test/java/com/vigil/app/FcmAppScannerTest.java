package com.vigil.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class FcmAppScannerTest {
    private static final List<FcmAppScanner.AppEntry> CACHED_ENTRIES = Arrays.asList(
            new FcmAppScanner.AppEntry("org.telegram.messenger", "Telegram", true),
            new FcmAppScanner.AppEntry("com.example.removed", "Removed App", true),
            new FcmAppScanner.AppEntry("com.local.notes", "Offline Notes", false)
    );

    @Test
    public void findMissingPackagesReturnsOnlyMissingEntries() {
        Set<String> installed = new HashSet<>(Arrays.asList(
                "org.telegram.messenger",
                "com.example.disabled"));
        List<String> selected = Arrays.asList(
                "org.telegram.messenger",
                "com.example.disabled",
                "com.example.removed",
                "",
                null,
                "com.example.removed");

        Set<String> missing = FcmAppScanner.findMissingPackages(selected, installed::contains);
        assertEquals(Collections.singleton("com.example.removed"), missing);
    }

    @Test
    public void findMissingPackagesHandlesNullAndEmptyInput() {
        assertTrue(FcmAppScanner.findMissingPackages(null, pkg -> false).isEmpty());
        assertTrue(FcmAppScanner.findMissingPackages(Collections.emptyList(), pkg -> false).isEmpty());
    }

    @Test
    public void containsAnyDetectsCachedUninstalledEntries() {
        assertTrue(FcmAppScanner.containsAny(
                CACHED_ENTRIES, Collections.singleton("com.example.removed")));
        assertFalse(FcmAppScanner.containsAny(
                CACHED_ENTRIES, Collections.singleton("com.other.removed")));
        assertFalse(FcmAppScanner.containsAny(
                Collections.emptyList(), Collections.singleton("com.example.removed")));
        assertFalse(FcmAppScanner.containsAny(CACHED_ENTRIES, Collections.emptySet()));
    }
}
