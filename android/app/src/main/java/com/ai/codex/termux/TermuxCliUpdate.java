package com.ai.codex.termux;

import java.io.IOException;
import java.util.regex.*;

/** The signed 0.174 -> 0.175 inventories differ in exactly three entries. */
final class TermuxCliUpdate {
    static final String STATUS="usr/var/lib/dpkg/status";
    static boolean supports(String from,String to){
        return from.equals("5597a4fe1ffaeb412f7887a16bb148c6d25f1a149b0219883ce744639b7437f8")
            &&to.equals("2797cdd37ac152bc09e29ae793b274fb4917a9cfb364552f93f7499f5f0aa718");
    }
    static boolean changed(String name){return STATUS.equals(name)||"usr/bin/codex".equals(name)||"usr/bin/codex-code-mode-host".equals(name);}
    private static final Pattern RECORD=Pattern.compile("(?m)^Package: codex\r?$[^\\u0000]*?(?=\n\r?\n|\\z)");
    static String mergeStatus(String installed,String stock)throws IOException{
        Matcher old=RECORD.matcher(installed),fresh=RECORD.matcher(stock);
        if(!fresh.find())throw new IOException("Missing new codex package status");
        String next=fresh.group();if(fresh.find())throw new IOException("Duplicate new codex status");
        if(!old.find())return installed.stripTrailing()+"\n\n"+next+"\n";
        int start=old.start(),end=old.end();if(old.find())throw new IOException("Duplicate installed codex status");
        return installed.substring(0,start)+next+installed.substring(end);
    }
}
