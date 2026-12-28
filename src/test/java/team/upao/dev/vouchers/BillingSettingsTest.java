package team.upao.dev.vouchers;

import org.junit.jupiter.api.Test;
import team.upao.dev.vouchers.config.BillingSettings;
import team.upao.dev.vouchers.enums.IgvPlan;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class BillingSettingsTest {
    private static BillingSettings settings(boolean enabled, String igv, String receipts, String invoices, String start, String url) {
        return new BillingSettings(enabled, igv, receipts, invoices, start, "", url, "abc");
    }

    @Test
    void reducedRateChangesWithTheYear() {
        assertEquals(new BigDecimal("10.50"), IgvPlan.RESTAURANTE_MYPE.rateOn(LocalDate.of(2026, 12, 31)));
        assertEquals(new BigDecimal("15.00"), IgvPlan.RESTAURANTE_MYPE.rateOn(LocalDate.of(2027, 1, 1)));
        assertEquals(new BigDecimal("18.00"), IgvPlan.RESTAURANTE_MYPE.rateOn(LocalDate.of(2028, 1, 1)));
        assertEquals(new BigDecimal("18.00"), IgvPlan.GENERAL.rateOn(LocalDate.of(2026, 12, 31)));
    }

    @Test
    void chargesNoIgvUnlessConfigured() {
        for (String igv : new String[]{"", "NRUS", "EXONERADO", "INAFECTO"}) {
            assertEquals(0, settings(false, igv, "", "", "", "").igvRate().signum(), igv);
        }
        assertEquals(new BigDecimal("18.00"), settings(false, "GENERAL", "", "", "", "").igvRate());
    }

    @Test
    void staysOffUntilEverythingIsConfigured() {
        assertTrue(settings(true, "general", "bbb1", "FFF1", "", "https://x").isEnabled());
        assertFalse(settings(false, "GENERAL", "BBB1", "FFF1", "1", "https://x").isEnabled());
        assertFalse(settings(true, "", "BBB1", "FFF1", "1", "https://x").isEnabled());
        assertFalse(settings(true, "NRUS", "BBB1", "FFF1", "1", "https://x").isEnabled());
        assertFalse(settings(true, "GENERAL", "F001", "FFF1", "1", "https://x").isEnabled());
        assertTrue(settings(true, "EXONERADO", "BBB1", "", "1", "https://x").isEnabled());
        assertFalse(settings(true, "GENERAL", "BBB1", "B001", "1", "https://x").isEnabled());
        assertFalse(settings(true, "GENERAL", "BBB1", "FFF1", "uno", "https://x").isEnabled());
        assertFalse(settings(true, "GENERAL", "BBB1", "FFF1", "1", "").isEnabled());
        assertThrows(IllegalStateException.class, () -> settings(true, "", "", "", "", "").requireEnabled());
    }
}
