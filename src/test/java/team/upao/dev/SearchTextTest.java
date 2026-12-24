package team.upao.dev;

import org.junit.jupiter.api.Test;
import team.upao.dev.common.utils.SearchText;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SearchTextTest {
    @Test
    void ignoresAccentsCaseAndRepeatedSpaces() {
        assertEquals("%jose nunez%", SearchText.contains("  JOSÉ   Núñez "));
        assertEquals("%", SearchText.contains("  "));
        assertEquals("%", SearchText.contains(null));
        assertEquals("%50!%!_!!%", SearchText.contains("50%_!"));
    }

    @Test
    void shortNumbersAreIdentifiersNotDocuments() {
        assertEquals("", SearchText.containsUnlessShortNumber("6"));
        assertEquals("%1234%", SearchText.containsUnlessShortNumber("1234"));
        assertEquals("%", SearchText.containsUnlessShortNumber(""));
        assertEquals(6, SearchText.id(" 6 "));
        assertEquals(-1, SearchText.id("ana"));
        assertEquals(-1, SearchText.id("9".repeat(30)));
    }
}
