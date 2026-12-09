package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;

import java.util.List;
import org.junit.Test;

public final class LrcParserTest {
    @Test public void parsesStandardAndMultipleTimestamps() {
        List<LrcParser.Line> lines = LrcParser.parse(
                "[00:01.20]first\n[00:02.345][00:03.5]repeat\n");
        assertEquals(3, lines.size());
        assertEquals(1200, lines.get(0).timeMs);
        assertEquals("repeat", lines.get(1).text);
        assertEquals(2345, lines.get(1).timeMs);
        assertEquals(3500, lines.get(2).timeMs);
    }

    @Test public void appliesFileOffsetAndIgnoresNeteaseJson() {
        List<LrcParser.Line> lines = LrcParser.parse(
                "{\"t\":0,\"c\":[]}\n[offset:-250]\n[00:01.00]line");
        assertEquals(1, lines.size());
        assertEquals(750, lines.get(0).timeMs);
    }

    @Test public void preservesTextBeforeTrailingAndInlineTags() {
        List<LrcParser.Line> lines = LrcParser.parse(
                "[00:01.50]Hello [00:02.00]<00:02.50>world [00:03.00]\n");
        assertEquals(1, lines.size());
        assertEquals(1500, lines.get(0).timeMs);
        assertEquals("Hello world", lines.get(0).text);
    }

    @Test public void appliesManualOffsetWithoutChangingText() {
        List<LrcParser.Line> shifted =
                LrcParser.shift(LrcParser.parse("[00:01.00]line"), 100);
        assertEquals(1100, shifted.get(0).timeMs);
        assertEquals("line", shifted.get(0).text);
    }

    @Test public void normalizesNamesAndExtensionsForMatching() {
        assertEquals("ヨルシカ - あぶく",
                LrcParser.normalizedMatchName("ヨルシカ - あぶく.lrc"));
        assertEquals("vaundy - 融解sink",
                LrcParser.normalizedMatchName("ＶＡＵＮＤＹ - 融解SINK.flac"));
    }
}
