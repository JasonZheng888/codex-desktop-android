package com.ai.codex.install;
import static org.junit.Assert.*;
import java.nio.file.*;
import java.security.MessageDigest;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

public class StockAptCacheTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    private JSONObject row(String p,byte[] bytes)throws Exception{
        StringBuilder h=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))h.append(String.format("%02x",b&255));
        return new JSONObject().put("path",p).put("bytes",bytes.length).put("sha256",h.toString());
    }
    @Test public void onlyRemoveStockContentWithoutFollowingLinks()throws Exception{
        Path r=temp.getRoot().toPath().toRealPath(),cache=Files.createDirectories(r.resolve("var/cache/apt"));
        Path lists=Files.createDirectories(r.resolve("var/lib/apt/lists"));
        byte[] b={1,2};Files.write(cache.resolve("pkgcache.bin"),b);
        Files.write(cache.resolve("srcpkgcache.bin"),new byte[]{8,9});
        Path real=Files.write(lists.resolve("keep"),b);Files.createSymbolicLink(lists.resolve("mirror_Packages"),real);
        JSONArray entries=new JSONArray().put(row("var/cache/apt/pkgcache.bin",b)).put(row("var/cache/apt/srcpkgcache.bin",b)).put(row("var/lib/apt/lists/mirror_Packages",b));
        StockAptCache.removeMatching(r,entries);StockAptCache.removeMatching(r,entries);
        assertFalse(Files.exists(cache.resolve("pkgcache.bin")));assertTrue(Files.exists(cache.resolve("srcpkgcache.bin")));
        assertTrue(Files.isSymbolicLink(lists.resolve("mirror_Packages")));assertArrayEquals(b,Files.readAllBytes(real));
    }
}
