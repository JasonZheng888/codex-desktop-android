package com.ai.codex.termux;

import static org.junit.Assert.*;
import org.junit.Test;

public class TermuxCliUpdateTest {
    @Test public void onlyCodexRecordChangesEvenWithSimilarlyNamedPackage() throws Exception {
        String a="Package: personal-tool\nVersion: 99\nDescription: mine\n more\n\n";
        String b="Package: codex-addon\nVersion: 5\n";
        String original="Package: codex\nVersion: 0.174.0\nStatus: install ok installed";
        String replacement=original.replace("174","175");
        String result=TermuxCliUpdate.mergeStatus(a+original+"\n\n"+b,replacement+"\n\nPackage: other\n");
        assertEquals(a+replacement+"\n\n"+b,result);
        assertEquals(result,TermuxCliUpdate.mergeStatus(result,replacement+"\n\nPackage: other\n"));
    }
}
