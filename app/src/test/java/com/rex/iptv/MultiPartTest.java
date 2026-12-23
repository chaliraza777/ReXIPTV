package com.rex.iptv;

import static org.junit.Assert.*;
import org.junit.Test;

public class MultiPartTest {
    @Test public void savedRangesJoin(){
        MultiPart.Plan p=new MultiPart.Plan(100);
        p.add(0,10); p.add(20,30); p.add(10,20); p.add(50,60);
        assertEquals("r:0-30,50-60",p.format()); assertEquals(40,p.saved()); assertEquals(30,p.contig());
        MultiPart.Plan q=MultiPart.Plan.parse(100,p.format());
        assertEquals(p.format(),q.format()); assertEquals(30,MultiPart.contigOf(q.format()));
        assertEquals(0,MultiPart.contigOf("r:5-9")); assertEquals(77,MultiPart.contigOf("w:77"));
        p.add(0,100); assertTrue(p.done()); assertEquals(100,p.saved());
    }
    @Test public void takesGapsThenHalfOfTheSlowest(){
        long mb=1024*1024; MultiPart.Plan p=new MultiPart.Plan(10*mb);
        p.add(0,2*mb);
        MultiPart.Work a=p.take(4*mb), b=p.take(4*mb), c=p.take(4*mb);
        assertEquals(2*mb,a.pos); assertEquals(4*mb,a.end); assertEquals(6*mb,b.pos); assertEquals(10*mb,b.end);
        assertEquals(2*mb,c.end-c.pos); // half of a 4 MB piece
        p.give(a); MultiPart.Work d=p.take(4*mb); assertEquals(2*mb,d.pos); // given back: taken again
    }
    @Test public void olderNotesResume(){
        MultiPart.Plan w=Downloads.savedPlan(100,"w:40"); assertEquals("r:0-40",w.format());
        MultiPart.Plan c=Downloads.savedPlan(100,"5,25,0,1"); assertEquals("r:0-5,25-50,75-76",c.format());
        assertNull(Downloads.savedPlan(100,"")); assertNull(Downloads.savedPlan(0,"r:0-5"));
    }
    @Test public void meterIsSteady(){
        MultiPart.Meter m=new MultiPart.Meter();
        for(int i=0;i<60;i++) m.add(i*500,i*500_000L);
        assertEquals(1_000_000,m.speed(),1); assertEquals(1_000_000,m.steady(),1);
        m.add(30_000,0); assertEquals(0,m.speed(),0);
    }
    @Test public void labels(){
        Downloads.Entry e=new Downloads.Entry(); e.status=Downloads.DOWNLOADING; e.fileName="a.mp4";
        e.total=100L*1024*1024; e.downloaded=25L*1024*1024; e.speedBps=1024*1024; e.etaSec=75;
        String s=Downloads.statusLabel(e); assertTrue(s,s.startsWith("25%")); assertTrue(s,s.endsWith("1:15 left"));
        e.total=0; e.estTotal=50L*1024*1024; assertTrue(Downloads.sizeText(e).contains("~"));
        e.stage="Making MP4"; e.stagePct=40; assertEquals("Making MP4 · 40%",Downloads.stateText(e));
        assertEquals("1:01:40",Downloads.clock(3700));
        assertEquals(1024*1024,Downloads.limitOf("1 MB/s")); assertEquals(0,Downloads.limitOf("Off")); assertEquals(256*1024,Downloads.limitOf("256 KB/s"));
        assertEquals(47815065,Downloads.sizeIn("[download]  12.0% of ~  45.60MiB at    2.00MiB/s ETA 00:12","of")); assertEquals(2*1024*1024,Downloads.sizeIn("[download]  12.0% of ~  45.60MiB at    2.00MiB/s ETA 00:12","at"));
        assertEquals(62.5,Downloads.clockIn("frame=1 time=00:01:02.50 bitrate","time="),0.001); assertEquals(-1,Downloads.clockIn("time=N/A 00:00:01.00","time="),0);
    }
}
