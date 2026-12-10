package com.ai.codex.install;

import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.Locale;
import org.json.*;

/** Reclaim only the untouched APT files shipped in the old image, once per installation. */
public final class StockAptCache {
    private StockAptCache() {}
    public static void migrate(Context c, File guest) {
        var prefs=c.getSharedPreferences("image-maintenance",Context.MODE_PRIVATE);
        if(prefs.getBoolean("apt-v4",false))return;
        try (var in=c.getAssets().open("stock-apt-v4.json")) {
            var rows=new JSONArray(new String(com.ai.codex.InputStreams.readAllBytes(in),java.nio.charset.StandardCharsets.UTF_8));
            removeMatching(guest.toPath().toRealPath(),rows);
            prefs.edit().putBoolean("apt-v4",true).apply();
        }catch(Exception e){android.util.Log.w("Codex","旧版 APT 缓存清理未完成",e);}
    }
    static void removeMatching(Path root, JSONArray rows) throws Exception {
        byte[] buf=new byte[131072];
        for(int i=0;i<rows.length();i++){
            var row=rows.getJSONObject(i);String name=row.getString("path");
            if(!(name.equals("var/cache/apt/pkgcache.bin")||name.equals("var/cache/apt/srcpkgcache.bin")
                 ||name.matches("var/lib/apt/lists/[A-Za-z0-9._-]+_(InRelease|Packages|Translation-en)")))
                throw new IOException("Invalid stock APT path");
            Path file=root.resolve(name);
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || !file.getParent().toRealPath().equals(file.getParent())
                    || Files.size(file)!=row.getLong("bytes"))continue;
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            try(InputStream in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){
                int n;while((n=in.read(buf))!=-1)sha.update(buf,0,n);
            }
            StringBuilder hex=new StringBuilder();for(byte b:sha.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
            if(hex.toString().equals(row.getString("sha256")))Files.deleteIfExists(file);
        }
    }
}
