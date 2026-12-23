/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One file over several connections. Pieces are taken from the start of the file (so a video can be watched
 * while it saves); when nothing is left to take, a free connection takes over half of the slowest piece.
 * Every saved byte range is remembered, so a resume loses nothing. No Android in here: it runs in tests.
 */
class MultiPart {
    /** Opens a connection for [from, to) of the file; the answer's code is checked here. */
    interface Opener { HttpURLConnection open(long from,long to) throws Exception; void close(HttpURLConnection c,boolean reuse); }
    interface Stop { boolean now(); }
    interface Limit { void take(int bytes) throws InterruptedException; }

    /** A piece being read now: from pos up to end (end moves when another connection takes over a part). */
    static final class Work { long pos; long end; }

    /** What is saved and what is being read. */
    static final class Plan {
        final long total;
        private final TreeMap<Long,Long> have=new TreeMap<>();
        private final List<Work> active=new ArrayList<>();
        private long saved;
        Plan(long total){ this.total=total; }

        synchronized void add(long from,long to){
            from=Math.max(0,from); to=Math.min(total,to); if(from>=to) return;
            Map.Entry<Long,Long> b=have.floorEntry(from);
            if(b!=null&&b.getValue()>=from){ from=b.getKey(); to=Math.max(to,b.getValue()); }
            for(Map.Entry<Long,Long> n=have.ceilingEntry(from); n!=null&&n.getKey()<=to; n=have.ceilingEntry(from)){
                to=Math.max(to,n.getValue()); saved-=n.getValue()-n.getKey(); have.remove(n.getKey()); }
            have.put(from,to); saved+=to-from;
        }
        synchronized long saved(){ return saved; }
        synchronized boolean done(){ return saved>=total; }
        /** Bytes saved from the start with no gap. */
        synchronized long contig(){ Long e=have.get(0L); return e==null?0:e; }
        synchronized int running(){ return active.size(); }
        /** The next piece: the first gap nobody reads, else half of the biggest rest another connection still has. */
        synchronized Work take(long chunk){
            long at=0;
            while(at<total){
                Map.Entry<Long,Long> h=have.floorEntry(at);
                if(h!=null&&h.getValue()>at){ at=h.getValue(); continue; }
                Work in=null; for(Work w:active) if(w.pos<=at&&w.end>at){ in=w; break; }
                if(in!=null){ at=in.end; continue; }
                long end=Math.min(total,at+chunk);
                Long nh=have.higherKey(at); if(nh!=null) end=Math.min(end,nh);
                for(Work w:active) if(w.pos>at) end=Math.min(end,w.pos);
                Work n=new Work(); n.pos=at; n.end=end; active.add(n); return n;
            }
            Work big=null; for(Work w:active) if(big==null||w.end-w.pos>big.end-big.pos) big=w;
            if(big==null||big.end-big.pos<SPLIT_MIN) return null;
            Work n=new Work(); n.pos=big.pos+(big.end-big.pos)/2; n.end=big.end; big.end=n.pos; active.add(n); return n;
        }
        synchronized long room(Work w){ return w.end-w.pos; }
        synchronized void got(Work w,long n){ add(w.pos,w.pos+n); w.pos+=n; }
        synchronized void give(Work w){ active.remove(w); }

        /** "r:0-100,200-300": the saved ranges, for a resume. */
        synchronized String format(){
            StringBuilder b=new StringBuilder("r:");
            for(Map.Entry<Long,Long> e:have.entrySet()){ if(b.length()>2) b.append(','); b.append(e.getKey()).append('-').append(e.getValue()); }
            return b.toString();
        }
        static Plan parse(long total,String s){
            Plan p=new Plan(total);
            if(s!=null&&s.startsWith("r:")) for(String x:s.substring(2).split(",")){
                int i=x.indexOf('-'); if(i<=0) continue;
                try{ p.add(Long.parseLong(x.substring(0,i).trim()),Long.parseLong(x.substring(i+1).trim())); }catch(NumberFormatException ignored){}
            }
            return p;
        }
    }
    static final long SPLIT_MIN=512*1024;
    /** Saved from the start with no gap, by the text a download keeps ("w:123" of older versions too). */
    static long contigOf(String s){
        if(s==null) return 0;
        try{
            if(s.startsWith("w:")) return Long.parseLong(s.substring(2).trim());
            if(s.startsWith("r:0-")){ int c=s.indexOf(','); return Long.parseLong((c<0?s.substring(4):s.substring(4,c)).trim()); }
        }catch(NumberFormatException ignored){}
        return 0;
    }
    /** Pieces of 4 MB, larger for big files (fewer requests). */
    static long chunkFor(long total){ return total>=4L<<30?16L<<20:total>=1L<<30?8L<<20:total>=64L<<20?4L<<20:Math.max(1L<<20,total/16); }

    /** The server does not give parts of this file at all. */
    static final class RefusedException extends IOException { RefusedException(String m){ super(m); } }

    /** Saves all of the plan's missing bytes; returns when done or stopped, throws when no connection can go on. */
    static void run(Plan plan,FileChannel out,Opener op,int threads,Stop stop,Limit limit,int pauseMs) throws Exception {
        final long chunk=chunkFor(plan.total);
        final Throwable[] last={null};
        final int[] alive={threads};
        final boolean[] gone={false}; final long[] good={0}; // when bytes last came in
        List<Thread> ts=new ArrayList<>();
        for(int i=0;i<threads;i++){
            Thread t=new Thread(()->{
                byte[] buf=new byte[128*1024]; int fails=0;
                try{
                    while(!stop.now()&&!gone[0]&&!plan.done()){
                        Work w=plan.take(chunk);
                        if(w==null){ // nothing to take or split: wait, a failing piece may come back
                            if(plan.running()==0) break;
                            Thread.sleep(150); continue; }
                        HttpURLConnection c=null; boolean clean=false; long got=0;
                        try{
                            long from=w.pos, to; synchronized(plan){ to=w.end; }
                            c=op.open(from,to);
                            int code=c.getResponseCode();
                            if(code!=206){
                                if(code==200) throw new RefusedException("HTTP 200 — the server gives this file in one piece only");
                                throw new IOException("HTTP "+code+" — the server did not respond"); }
                            try(InputStream in=c.getInputStream()){
                                while(!stop.now()){
                                    long room=plan.room(w); if(room<=0) break;
                                    int n=in.read(buf,0,(int)Math.min(buf.length,room));
                                    if(n<0) break;
                                    room=plan.room(w); if(n>room) n=(int)Math.max(0,room); // a part of it was taken over meanwhile
                                    if(n==0) break;
                                    ByteBuffer bb=ByteBuffer.wrap(buf,0,n); long p=w.pos;
                                    while(bb.hasRemaining()) p+=out.write(bb,p);
                                    plan.got(w,n); got+=n; good[0]=System.nanoTime();
                                    if(limit!=null) limit.take(n);
                                }
                                clean=w.pos>=to&&in.read()<0; // read to its end: the connection can serve the next piece
                            }
                            if(!stop.now()&&plan.room(w)>0) throw new IOException("Connection closed early — resume to continue");
                            fails=0;
                        }catch(Throwable t2){
                            if(stop.now()) break;
                            synchronized(last){ last[0]=t2; }
                            if(got>256*1024) fails=0; // it did move: a drop, not a refusal
                            fails++;
                            // an expired link stops all; a server that wants fewer connections loses this one after 4 tries
                            if(t2.getMessage()!=null&&t2.getMessage().matches("(?s)HTTP (401|403|404|410)\\b.*")&&fails>=2){
                                if(good[0]!=0&&System.nanoTime()-good[0]<4_000_000_000L&&plan.running()>1){ plan.give(w); break; } // the others still load: one connection too many
                                gone[0]=true; }
                            if(t2 instanceof RefusedException){ gone[0]=true; }
                        }finally{
                            plan.give(w); if(c!=null) op.close(c,clean);
                        }
                        if(fails>0){ if(fails>=4) break; Thread.sleep((long)pauseMs*fails); }
                    }
                }catch(InterruptedException ignored){}
                catch(Throwable t2){ synchronized(last){ last[0]=t2; } }
                finally{ synchronized(alive){ alive[0]--; } }
            },"rex-part-"+i);
            t.setDaemon(true); t.start(); ts.add(t);
        }
        for(Thread t:ts) t.join();
        if(plan.done()||stop.now()) return;
        Throwable t=last[0];
        throw t instanceof Exception?(Exception)t:new IOException(t==null?"Connection closed early — resume to continue":String.valueOf(t));
    }

    /** Speed over the last seconds, steady enough to read: short window for the speed, long one for the time left. */
    static final class Meter {
        private final long[] t=new long[32], b=new long[32]; private int n;
        synchronized void add(long now,long bytes){
            if(n>0&&bytes<b[(n-1)&31]) n=0; // started again
            t[n&31]=now; b[n&31]=bytes; n++;
        }
        synchronized void reset(){ n=0; }
        synchronized double over(long ms){
            if(n<2) return 0;
            int last=n-1, k=last;
            while(k>0&&last-k<30&&t[last&31]-t[(k-1)&31]<=ms) k--;
            if(k==last) k=last-1;
            long dt=t[last&31]-t[k&31]; return dt<=0?0:(b[last&31]-b[k&31])*1000.0/dt;
        }
        double speed(){ return over(3000); }
        double steady(){ return over(15000); }
    }

    /** One speed limit shared by all downloads (0 = none). */
    static final class Bucket implements Limit {
        volatile long perSec; private double free; private long at=System.nanoTime();
        @Override public void take(int bytes) throws InterruptedException {
            long lim=perSec; if(lim<=0) return;
            long wait;
            synchronized(this){
                long now=System.nanoTime(); free=Math.min(lim/2.0,free+(now-at)*lim/1e9); at=now; free-=bytes;
                wait=free<0?(long)(-free*1000/lim):0;
            }
            if(wait>0) Thread.sleep(Math.min(wait,3000));
        }
    }
}
