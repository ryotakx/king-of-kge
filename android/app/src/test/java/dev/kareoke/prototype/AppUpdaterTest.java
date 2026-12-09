package dev.kareoke.prototype;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AppUpdaterTest {
    @Test
    public void isNewerVersionComparesSemanticParts() {
        assertTrue(AppUpdater.isNewerVersion("v1.4.0", "1.3.0"));
        assertTrue(AppUpdater.isNewerVersion("1.4.1", "1.4.0"));
        assertFalse(AppUpdater.isNewerVersion("v1.4.0", "1.4.0"));
        assertFalse(AppUpdater.isNewerVersion("1.3.9", "1.4.0"));
    }

    @Test
    public void parseSha256SumExtractsExpectedHex() {
        String digestA = "a".repeat(64);
        String digestB = "b".repeat(64);
        String content = digestA + "  KingOfKge-1.4.0-android.apk\n"
                + digestB + " *KingOfKge-1.4.0-macos-arm64.dmg\n";
        assertEquals(digestA, AppUpdater.parseSha256Sum(content, "KingOfKge-1.4.0-android.apk"));
        assertEquals(digestB, AppUpdater.parseSha256Sum(content, "KingOfKge-1.4.0-macos-arm64.dmg"));
        assertNull(AppUpdater.parseSha256Sum(content, "missing.apk"));
    }

    @Test
    public void isTrustedGithubUrlAllowsOnlyGithubHttpsHosts() {
        assertTrue(AppUpdater.isTrustedGithubUrl("https://api.github.com/repos/ryotakx/king-of-kge/releases/latest"));
        assertTrue(AppUpdater.isTrustedGithubUrl("https://github.com/ryotakx/king-of-kge/releases/download/v1.5.0/app.apk"));
        assertTrue(AppUpdater.isTrustedGithubUrl("https://objects.githubusercontent.com/github-production-release-asset/123"));
        assertFalse(AppUpdater.isTrustedGithubUrl("http://github.com/ryotakx/king-of-kge"));
        assertFalse(AppUpdater.isTrustedGithubUrl("https://evil.com/app.apk"));
        assertFalse(AppUpdater.isTrustedGithubUrl("https://notgithub.com/app.apk"));
        assertFalse(AppUpdater.isTrustedGithubUrl("https://github.com.evil.com/app.apk"));
        assertFalse(AppUpdater.isTrustedGithubUrl(null));
    }
}
