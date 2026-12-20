package com.rex.iptv;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;
public class CoreTest {
    @Test public void parseM3uBasic(){
        String m="#EXTM3U\n#EXTINF:-1 tvg-logo=\"http://x/logo.png\" group-title=\"Sports\",Cricket HD\nhttp://s/live/1.m3u8\n"
            +"#EXTINF:-1 group-title=\"Movies\",Film One\nhttp://s/movie/2.mp4\n"
            +"#EXTINF:-1 group-title=\"Series\",Drama S01E01\nhttp://s/series/3.mp4\n";
        List<Core.Item> items=Core.parseM3u(m);
        assertEquals(3,items.size());
        assertEquals("live",items.get(0).kind);
        assertEquals("Sports",items.get(0).category);
        assertEquals("http://x/logo.png",items.get(0).logo);
        assertEquals("movie",items.get(1).kind);
        assertEquals("series",items.get(2).kind);
    }
    @Test public void getPhpAutoFill(){
        Core.Playlist p=Core.playlistFromM3uUrl("http://example.com:8080/get.php?username=u1&password=p1&type=m3u_plus");
        assertNotNull(p);
        assertEquals("http://example.com:8080",p.server);
        assertEquals("u1",p.user); assertEquals("p1",p.pass);
        assertNull(Core.playlistFromM3uUrl("https://example.com/list.m3u"));
    }
    @Test public void m3uXtreamLinkBecomesXtream(){
        Core.Playlist p=new Core.Playlist(); p.type="m3u";
        p.m3u="http://geo.example:80/get.php?username=ali&password=x1&type=m3u_plus&output=m3u8";
        assertTrue(Core.adoptXtreamLink(p));
        assertEquals("xtream",p.type); assertEquals("http://geo.example:80",p.server);
        assertEquals("ali",p.user); assertEquals("x1",p.pass); assertEquals("m3u8",p.streamType);
        assertTrue(p.m3u.contains("get.php")); // the link stays to show on top
        Core.Playlist plain=new Core.Playlist(); plain.type="m3u"; plain.m3u="https://example.com/list.m3u";
        assertFalse(Core.adoptXtreamLink(plain)); assertEquals("m3u",plain.type);
        Core.Playlist file=new Core.Playlist(); file.type="m3u"; file.m3u=p.m3u; file.m3uFile="/x.m3u";
        assertFalse(Core.adoptXtreamLink(file));
    }
    @Test public void parseM3uLargeStreaming() throws Exception {
        // 80k entries: purani 60MB cap wali soch se aage, stream parse fail na ho
        StringBuilder sb=new StringBuilder("#EXTM3U\n");
        for(int i=0;i<80000;i++)
            sb.append("#EXTINF:-1 group-title=\"Cat ").append(i%50).append("\",Channel ").append(i)
              .append("\nhttp://s/live/").append(i).append(".m3u8\n");
        List<Core.Item> items=Core.parseM3u(new java.io.BufferedReader(new java.io.StringReader(sb.toString())));
        assertEquals(80000,items.size());
        assertEquals("Channel 79999",items.get(79999).name);
    }
    @Test public void streamUrlsTsDefaultAndHls(){
        assertEquals("http://h:8080/live/u/p/123.ts",
            Core.streamUrl("h:8080","u","p","live","123","","ts"));
        assertEquals("http://h:8080/live/u/p/123.m3u8",
            Core.streamUrl("http://h:8080","u","p","live","123","","m3u8"));
        assertEquals("http://h/movie/u/p/9.mkv",
            Core.streamUrl("http://h","u","p","movie","9","mkv","ts"));
        assertEquals("http://h/series/u/p/9.mp4",
            Core.streamUrl("http://h","u","p","episode","9","mp4","ts"));
        assertEquals("http://h/live/u/p/1.m3u8",Core.alternateUrl("http://h/live/u/p/1.ts"));
        assertEquals("http://h/live/u/p/1.ts",Core.alternateUrl("http://h/live/u/p/1.m3u8"));
        assertNull(Core.alternateUrl("http://h/movie/u/p/1.mp4"));
    }
    @Test public void playlistOptionsRoundTrip() throws Exception {
        Core.Playlist p=new Core.Playlist();
        p.name="Test"; p.streamType="m3u8"; p.enableMovies=false; p.updateFreq="Every week";
        Core.Playlist q=Core.Playlist.fromJson(p.toJson());
        assertEquals("m3u8",q.streamType); assertFalse(q.enableMovies);
        assertTrue(q.enableChannels); assertEquals("Every week",q.updateFreq);
        assertFalse(q.loadEpg); // program guide default off assertTrue(q.defaultUa);
    }
    @Test public void normServerAddsScheme(){
        assertEquals("http://example.com:8080",Core.normServer("example.com:8080/"));
        assertEquals("https://example.com",Core.normServer("https://example.com/"));
    }

    @Test public void dailyRefreshDueSameTimeNextDay(){
        long day=24L*3600*1000;
        long refreshedAt=1_700_000_000_000L; // maan lo aaj 5 baje
        assertFalse(Core.refreshDue(refreshedAt,"Everyday",refreshedAt+day-1));
        assertTrue(Core.refreshDue(refreshedAt,"Everyday",refreshedAt+day)); // kal 5 baje due
        assertTrue(Core.refreshDue(refreshedAt,"Everyday",refreshedAt+day+3600_000)); // restart der se ho tab bhi due
        assertFalse(Core.refreshDue(refreshedAt,"Never",refreshedAt+30*day));
        assertFalse(Core.refreshDue(refreshedAt,"Every week",refreshedAt+6*day));
        assertTrue(Core.refreshDue(refreshedAt,"Every week",refreshedAt+7*day));
        assertTrue(Core.refreshDue(0,"Everyday",refreshedAt)); // kabhi refresh nahi hua
        assertFalse(Core.refreshDue(refreshedAt,"Every 6 hours",refreshedAt+6*3600_000L-1));
        assertTrue(Core.refreshDue(refreshedAt,"Every 6 hours",refreshedAt+6*3600_000L));
        assertTrue(Core.refreshDue(refreshedAt,"Every 12 hours",refreshedAt+12*3600_000L));
    }
    @Test public void cacheRoundTrip() throws Exception {
        java.util.Map<String,java.util.List<Core.Category>> cats=new java.util.HashMap<>();
        cats.put("live",java.util.Arrays.asList(new Core.Category("1","Sports")));
        java.util.Map<String,java.util.List<Core.Item>> data=new java.util.HashMap<>();
        Core.Item it=new Core.Item("9","Cricket HD","http://x/l.png","Sports","1","http://s/live/9.ts","live");
        it.epgId="cric.tv";
        data.put("live",java.util.Arrays.asList(it));
        String json=Core.cacheToJson(cats,data,new java.util.HashSet<>(java.util.Arrays.asList("live")));
        java.util.Map<String,java.util.List<Core.Category>> c2=new java.util.HashMap<>();
        java.util.Map<String,java.util.List<Core.Item>> d2=new java.util.HashMap<>();
        java.util.Set<String> ld=new java.util.HashSet<>();
        assertTrue(Core.cacheFromJson(json,c2,d2,ld));
        assertEquals("Sports",c2.get("live").get(0).name);
        assertEquals("Cricket HD",d2.get("live").get(0).name);
        assertEquals("http://s/live/9.ts",d2.get("live").get(0).url);
        assertEquals("cric.tv",d2.get("live").get(0).epgId);
        assertTrue(ld.contains("live"));
        assertFalse(Core.cacheFromJson("garbage",c2,d2,ld));
    }
    @Test public void crashSanitizeHidesSecrets(){
        String out=Core.Store.sanitizeCrash("Fail http://srv.example/live/u/p/1.ts password=abc123 user=xyz");
        assertFalse(out.contains("srv.example"));
        assertFalse(out.contains("abc123"));
        assertTrue(out.contains("[link]"));
    }
    @Test public void sortingModes(){
        java.util.List<Core.Item> items=new java.util.ArrayList<>(java.util.Arrays.asList(
            new Core.Item("1","beta","","C","1","http://s/1.ts","live"),
            new Core.Item("2","Alpha","","C","1","http://s/2.ts","live"),
            new Core.Item("3","gamma","","C","1","http://s/3.ts","live")));
        Core.sortItems(items,"name_asc");
        assertEquals("Alpha",items.get(0).name); assertEquals("gamma",items.get(2).name);
        Core.sortItems(items,"name_desc");
        assertEquals("gamma",items.get(0).name);
        Core.sortItems(items,"original"); // original = jaisa hai waisa
        assertEquals("gamma",items.get(0).name);
        java.util.List<String[]> rows=new java.util.ArrayList<>(java.util.Arrays.asList(
            new String[]{"ALL","All channels","30"},
            new String[]{"RECENT","Recently watched",""},
            new String[]{"FAV","Favorites",""},
            new String[]{"1","Sports","5"},
            new String[]{"2","Movies","20"},
            new String[]{"3","Kids","5"}));
        Core.sortCategoryRows(rows,"count_desc",3);
        assertEquals("ALL",rows.get(0)[0]); // pinned pehle hi rehta hai
        assertEquals("Movies",rows.get(3)[1]);
        assertEquals("Kids",rows.get(4)[1]); // barabar count par name order
        Core.sortCategoryRows(rows,"name_asc",3);
        assertEquals("Kids",rows.get(3)[1]); assertEquals("Sports",rows.get(5)[1]);
    }

    @Test public void additionalSettingsHelpers(){
        assertEquals(8000,Core.bufferMillis("Small"));
        assertEquals(20000,Core.bufferMillis("Default"));
        assertEquals(90000,Core.bufferMillis("Very large"));
        assertEquals(0,Core.sleepMinutes("Off"));
        assertEquals(45,Core.sleepMinutes("45 minutes"));
        assertEquals(30,Core.rewindSeconds("30 seconds"));
        assertEquals(0,Core.infoPanelSeconds("Always"));
        assertEquals(5,Core.infoPanelSeconds("5 seconds"));
        assertEquals(0.9f,Core.textScale("Small"),0.001f);
        assertEquals(1.1f,Core.screenScale("110%"),0.001f);
        assertEquals("https://x/logo.png",Core.normalizeLogoUrl("//x/logo.png"));
        assertEquals("",Core.normalizeLogoUrl(null));
    }
    @Test public void resumeAndEpisodeChoice(){
        assertEquals(0.5,Core.resumeFraction(30000,60000),0.001);
        assertEquals(0,Core.resumeFraction(30000,0),0.001);
        assertTrue(Core.resumeWorthwhile(30000,60000));
        assertFalse(Core.resumeWorthwhile(59000,60000)); // finished
        assertFalse(Core.resumeWorthwhile(3000,60000)); // barely started
        assertEquals("12:34",Core.formatClock(754000));
        assertEquals("1:02:03",Core.formatClock(3723000));
        assertEquals("S1 E3",Core.episodeLabel(1,3));
        int[] se=Core.parseSeasonEpisode("EN: Show (2026) S01E03");
        assertEquals(1,se[0]); assertEquals(3,se[1]);
        java.util.List<Core.Item> eps=java.util.Arrays.asList(
            new Core.Item("10","S1 E1","","Season 1","1","http://s/10.mp4","episode"),
            new Core.Item("11","S1 E2","","Season 1","1","http://s/11.mp4","episode"),
            new Core.Item("12","S1 E3","","Season 1","1","http://s/12.mp4","episode"));
        // nothing watched -> S1E1
        assertEquals(0,Core.chooseEpisodeIndex(eps,"",e->0,e->0));
        // last watched episode wins (resume)
        assertEquals(2,Core.chooseEpisodeIndex(eps,"12",e->0,e->0));
        // partly watched episode resumes when no last marker
        assertEquals(1,Core.chooseEpisodeIndex(eps,"",
            e->e.id.equals("11")?300000:0,e->600000));
        assertEquals("12",Core.seriesLastEpisodeId("12|1|3|300000|600000"));
        assertEquals("",Core.seriesLastEpisodeId(""));
    }
    @Test public void fileSizeAndProcessing(){
        assertEquals("512 B",Core.formatFileSize(512));
        assertEquals("8.2 kB",Core.formatFileSize(8397));
        assertEquals("1.5 MB",Core.formatFileSize(1572864));
        assertEquals("Auto",Core.normalizeProcessing(null));
        assertEquals("Auto",Core.normalizeProcessing("Auto"));
        assertEquals("Auto",Core.normalizeProcessing("Subtitles off"));
        assertEquals("Only software",Core.normalizeProcessing("Only software"));
        assertEquals("Prefer hardware",Core.normalizeProcessing("Prefer hardware"));
        assertEquals(5,Core.PROCESSING_OPTIONS.length);
    }

    @Test public void castAndRemainingHelpers(){
        // Chromecast default receiver: live TS casts as HLS twin
        assertEquals("http://h/live/u/p/1.m3u8",Core.castUrl("http://h/live/u/p/1.ts"));
        assertEquals("http://h/live/u/p/1.m3u8?token=<redacted>",Core.castUrl("http://h/live/u/p/1.ts?token=<redacted>"));
        assertEquals("http://h/movie/9.mp4",Core.castUrl("http://h/movie/9.mp4"));
        assertEquals("",Core.castUrl(null));
        assertEquals("application/x-mpegURL",Core.castContentType("http://h/1.m3u8"));
        assertEquals("video/mp4",Core.castContentType("http://h/9.mp4"));
        assertEquals("video/x-matroska",Core.castContentType("http://h/9.mkv?x=1"));
        assertEquals("video/mp2t",Core.castContentType("http://h/1.ts"));
        assertEquals("-12:34",Core.formatRemaining(60000,814000));
        assertEquals("-0:00",Core.formatRemaining(900000,814000));
        assertEquals("",Core.formatRemaining(1000,0));
    }
    @Test public void crashScanNullSafety(){
        // v0.1.9 full scan: nulls from restored backups / odd servers must not crash
        assertEquals("",Core.normServer(null).replace("http://",""));
        assertEquals("http://h",Core.normServer(" h/ "));
        Core.Playlist p=new Core.Playlist();
        p.userAgent=null; p.name=null; p.server=null;
        assertEquals("ReX IPTV/0.2",p.ua());
        assertTrue(p.kindEnabled(null));
        p.normalize(); assertEquals("",p.name); assertEquals("ts",p.streamType);
        assertNotNull(Core.Playlist.fromJson(null));
        assertEquals("http://h/live/u/p/1.m3u8?token=x",
            Core.alternateUrl("http://h/live/u/p/1.ts?token=x"));
        assertEquals("http://h/live/u/p/1.ts#frag",
            Core.alternateUrl("http://h/live/u/p/1.m3u8#frag"));
        assertNull(Core.alternateUrl(null));
        assertFalse(Core.cacheFromJson(null,new java.util.HashMap<>(),
            new java.util.HashMap<>(),new java.util.HashSet<>()));
        java.util.List<String[]> rows=new java.util.ArrayList<>(java.util.Arrays.asList(
            new String[]{"ALL","All","3"},new String[]{"RECENT","Recent",""},
            new String[]{"FAV","Favorites",""},new String[]{"1",null,"5"},
            new String[]{"2"},null));
        Core.sortCategoryRows(rows,"count_desc",3); // must not throw
        Core.sortItems(null,"name_asc");
        assertEquals(0,Core.chooseEpisodeIndex(null,"x",e->0,e->0));
        assertEquals("0 B",Core.formatFileSize(-5));
        String out=Core.Store.sanitizeCrash("GET /live/someuser/somepass/9.ts failed");
        assertFalse(out.contains("someuser"));
        assertFalse(out.contains("somepass"));
    }

    @Test public void downloadHelpers(){
        assertEquals("My Movie 2026",Downloads.sanitizeFileName("My: Movie/2026?"));
        assertEquals("Video",Downloads.sanitizeFileName("  "));
        assertEquals("Video",Downloads.sanitizeFileName(null));
        assertEquals("mp4",Downloads.extensionOf("http://h/movie/u/p/9.mp4"));
        assertEquals("mkv",Downloads.extensionOf("http://h/9.mkv?token=x"));
        assertEquals("ts",Downloads.extensionOf("http://h/9.m3u8"));
        assertEquals("mp4",Downloads.extensionOf("http://h/stream"));
        assertTrue(Downloads.isHls("http://h/9.m3u8?x=1"));
        assertFalse(Downloads.isHls("http://h/9.mp4"));
        String master="#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n"
            +"#EXT-X-STREAM-INF:BANDWIDTH=5000000\nhi.m3u8\n";
        assertEquals("hi.m3u8",Downloads.bestVariant(master));
        assertEquals("http://h/a/b/seg1.ts",Downloads.resolve("http://h/a/b/list.m3u8","seg1.ts"));
        assertEquals("http://h/x/seg.ts",Downloads.resolve("http://h/a/list.m3u8","/x/seg.ts"));
        assertEquals("",Downloads.formatSpeed(0));
        assertEquals("1.5 MB/s",Downloads.formatSpeed(1572864));
        Downloads.Entry e=new Downloads.Entry();
        e.total=200; e.downloaded=50; e.status=Downloads.DOWNLOADING;
        assertEquals(25,e.percent());
        e.status=Downloads.DONE; assertEquals(100,e.percent());
        assertEquals("Downloading",Downloads.statusLabel(
            new Downloads.Entry(){{status=Downloads.DOWNLOADING;}}));
    }

    @Test public void logoUrlNormalization(){
        // Relative / messy panel logo URLs resolve against the playlist base
        assertEquals("http://srv.example/images/a.png",
            Core.normalizeLogoUrl("/images/a.png","http://srv.example"));
        assertEquals("http://srv.example/images/a.png",
            Core.normalizeLogoUrl("images/a.png","http://srv.example"));
        assertEquals("http://srv.example/dir/images/a.png",
            Core.normalizeLogoUrl("images/a.png","http://srv.example/dir/list.m3u"));
        assertEquals("http://cdn.example.com/a.png",
            Core.normalizeLogoUrl("//cdn.example.com/a.png","http://srv.example"));
        assertEquals("https://cdn.example.com/a.png",
            Core.normalizeLogoUrl("//cdn.example.com/a.png",null));
        assertEquals("http://cdn.example.com/a.png",
            Core.normalizeLogoUrl("cdn.example.com/a.png",null));
        assertEquals("http://x/a.png?b=1&c=2",
            Core.normalizeLogoUrl(" http://x/a.png?b=1&amp;c=2 ",null));
        assertEquals("http://x/my%20logo.png",
            Core.normalizeLogoUrl("http://x/my logo.png",null));
        assertEquals("",Core.normalizeLogoUrl("null",null));
        assertEquals("",Core.normalizeLogoUrl("  ",null));
        assertEquals("",Core.normalizeLogoUrl(null,null));
        assertEquals("http://x/a.png?b=1&c=2",
            Core.normalizeLogoUrl("http:\\/\\/x\\/a.png?b=1\\u0026c=2",null));
        assertEquals("http://x/a.png",Core.normalizeLogoUrl("<http://x/a.png>",null));
        Core.Playlist p=new Core.Playlist(); p.server="srv.example:8080";
        assertEquals("http://srv.example:8080",Core.logoBase(p));
    }
    @Test public void m3uLogoVariants(){
        String m="#EXTM3U\n"
            +"#EXTINF:-1 tvg-logo='http://x/one.png' group-title=\"Sports, Live\",Chan One\nhttp://s/1.ts\n"
            +"#EXTINF:-1 logo=http://x/two.png group-title=\"News\",Chan Two\nhttp://s/2.ts\n"
            +"#EXTINF:-1 cover=\"http://x/three.jpg\" group-title=\"Movies\",Film\nhttp://s/3.mp4\n";
        List<Core.Item> items=Core.parseM3u(m);
        assertEquals(3,items.size());
        assertEquals("http://x/one.png",items.get(0).logo);
        assertEquals("Chan One",items.get(0).name);
        assertEquals("Sports, Live",items.get(0).category);
        assertEquals("http://x/two.png",items.get(1).logo);
        assertEquals("http://x/three.jpg",items.get(2).logo);
        String m2="#EXTM3U\n#EXTINF:-1 thumb=\"http://x/four.jpg\" group-title=\"News\",Chan Four\nhttp://s/4.ts\n";
        assertEquals("http://x/four.jpg",Core.parseM3u(m2).get(0).logo);
    }
    @Test public void parallelDownloadHelpers(){
        long[][] r=Downloads.partRanges(100,4);
        assertEquals(0,r[0][0]); assertEquals(25,r[0][1]);
        assertEquals(75,r[3][0]); assertEquals(100,r[3][1]);
        long[][] r2=Downloads.partRanges(101,4);
        assertEquals(101,r2[3][1]);
        assertArrayEquals(new long[]{1,2,3},Downloads.parseParts("1,2,3"));
        assertEquals("1,2,3",Downloads.formatParts(new long[]{1,2,3}));
        assertNull(Downloads.parseParts(""));
        assertNull(Downloads.parseParts("x,y"));
        assertEquals(12345,Downloads.parseContentRangeTotal("bytes 0-0/12345"));
        assertEquals(-1,Downloads.parseContentRangeTotal("bytes 0-0/*"));
        assertEquals(-1,Downloads.parseContentRangeTotal(null));
        assertEquals("video/mp4",Downloads.mimeOf("Movie.MP4"));
        assertEquals("video/mp2t",Downloads.mimeOf("Episode.ts"));
        assertEquals("video/x-matroska",Downloads.mimeOf("Film.mkv"));
    }
    @Test public void downloadSizeLabel(){
        assertEquals("",Downloads.formatSizeLabel(-1,false));
        assertEquals("",Downloads.formatSizeLabel(0,false));
        assertEquals("850 MB",Downloads.formatSizeLabel(850L*1024*1024,false));
        assertEquals("~850 MB",Downloads.formatSizeLabel(850L*1024*1024,true));
        assertEquals("45.0 MB",Downloads.formatSizeLabel(45L*1024*1024,false));
        assertEquals("1.40 GB",Downloads.formatSizeLabel(1434L*1024*1024,false));
        assertEquals(1000L*100,
            Downloads.estimateFromSegments(new long[]{900,1100,-1},100));
        assertEquals(-1,Downloads.estimateFromSegments(new long[]{-1,-1},10));
        assertEquals(-1,Downloads.estimateFromSegments(null,10));
        assertEquals(-1,Downloads.estimateFromSegments(new long[]{5},0));
    }

    @org.junit.Test public void backupPasswordRoundTrip() throws Exception {
        String plain="{\"playlists\":[{\"pass\":\"secret\"}]}";
        String enc=Core.encryptBackup(plain,"pw123");
        org.junit.Assert.assertTrue(Core.isEncryptedBackup(enc));
        org.junit.Assert.assertFalse(enc.contains("secret"));
        org.junit.Assert.assertEquals(plain,Core.decryptBackup(enc,"pw123"));
        org.junit.Assert.assertNull(Core.decryptBackup(enc,"wrong"));
        org.junit.Assert.assertFalse(Core.isEncryptedBackup(plain));
    }
    @org.junit.Test public void timeshiftHelpers(){
        org.junit.Assert.assertEquals("2026-12-17:10-05",Core.timeshiftStart("2026-12-17 10:05:00"));
        org.junit.Assert.assertNull(Core.timeshiftStart("x"));
        org.junit.Assert.assertEquals("http://h:80/timeshift/u/p/60/2026-12-17:10-05/7.ts",
            Core.timeshiftUrl("h:80","u","p","7","2026-12-17:10-05",60));
    }

}
