package com.rex.iptv;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;
import java.util.*;

public class BackupTest {
    @Test public void valuesKeepTheirType() throws Exception {
        Map<String,Object> m=new HashMap<>(); m.put("sites","[{\"n\":\"A\"}]"); m.put("hide_short",false); m.put("n",7); m.put("big",5_000_000_000L); m.put("f",1.5f);
        m.put("set",new HashSet<>(Arrays.asList("a","b"))); m.put("finder",81); m.put("ytdlp_update",9L);
        Map<String,Object> b=Backup.untyped(new JSONObject(Backup.typed(m).toString()));
        m.remove("finder"); m.remove("ytdlp_update"); assertEquals(m,b);
    }
    @Test public void backupWinsOthersStay(){
        Core.Playlist a=new Core.Playlist(), b=new Core.Playlist(), a2=new Core.Playlist(); a.id="1"; a.name="old"; b.id="2"; a2.id="1"; a2.name="new";
        List<Core.Playlist> r=Backup.merge(Arrays.asList(a,b),Arrays.asList(a2));
        assertEquals(2,r.size()); assertEquals("new",r.get(0).name); assertEquals("2",r.get(1).id);
    }
    @Test public void onlyRealBackups(){
        assertTrue(Backup.looksRight("{\"playlists\":[]}")); assertTrue(Backup.looksRight("[]"));
        assertFalse(Backup.looksRight("{}")); assertFalse(Backup.looksRight("hello")); assertFalse(Backup.looksRight("<html>"));
    }
}
