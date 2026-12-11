package dev.hoardkeeper.api;

import dev.hoardkeeper.scan.BoxScanRules;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link HoardScan} maps the scanner's enums by name; a name missing on one side would throw at runtime. */
class HoardScanTest {

    @Test
    void startNamesMatchTheScanner() {
        assertEquals(names(BoxScanRules.Start.values()), names(HoardScan.Start.values()));
    }

    @Test
    void endNamesMatchTheScanner() {
        assertEquals(names(BoxScanRules.End.values()), names(HoardScan.End.values()));
    }

    @Test
    void theSpanLimitIsTheScannersLimit() {
        assertEquals(BoxScanRules.MAX_CHUNK_SPAN, HoardScan.MAX_CHUNK_SPAN);
    }

    private static String names(Enum<?>[] values) {
        return String.join(",", Arrays.stream(values).map(Enum::name).sorted().toList());
    }
}
