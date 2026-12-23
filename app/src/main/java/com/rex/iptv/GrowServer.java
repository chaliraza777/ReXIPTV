package com.rex.iptv;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/** Plays a video while it is still downloading, from the file itself (no extra data), watch while it downloads:
 *  a tiny local server hands the player the bytes that are already saved and waits for the rest. */
final class GrowServer {
    private static GrowServer inst;
    private final Context ctx; private ServerSocket ss; private int port;

    static synchronized GrowServer get(Context c){
        if(inst==null) inst=new GrowServer(c.getApplicationContext());
        return inst;
    }
    private GrowServer(Context c){ ctx=c; }

    /** Address the player opens for this download. */
    synchronized String urlFor(Downloads.Entry e){
        try{
            if(ss==null||ss.isClosed()){
                ss=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1")); port=ss.getLocalPort();
                Thread t=new Thread(this::loop,"rex-grow"); t.setDaemon(true); t.start();
            }
            String n=e.fileName==null?"video.mp4":e.fileName;
            return "http://127.0.0.1:"+port+"/"+Uri.encode(e.id)+"/"+Uri.encode(n);
        }catch(Exception x){ return null; }
    }

    /** The player's address of a download in parts. */
    synchronized String partsUrl(Downloads.Entry e){ return urlFor(e)==null?null:"http://127.0.0.1:"+port+"/"+Uri.encode(e.id)+"/hls/index.m3u8"; }

    /** Lists and parts of an unfinished download: saved ones from the phone, others read now. */
    private void serveParts(Downloads dm,Downloads.Entry e,String name,long from,OutputStream out) throws Exception {
        byte[] text=null; java.io.File f=null; int code=404;
        String n=name.startsWith("a")?"a":"v";
        try{
            if(name.equals("index.m3u8")&&dm.savedList(e,"a")!=null)
                text=("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Sound\",DEFAULT=YES,AUTOSELECT=YES,URI=\"a.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"a\"\nv.m3u8\n").getBytes(StandardCharsets.UTF_8);
            else if(name.endsWith(".m3u8")){ String[] l=dm.savedList(e,n); if(l!=null) text=com.rex.iptv.web.core.Hls.INSTANCE.localList(l[1],l[0],n).getBytes(StandardCharsets.UTF_8); }
            else { String x=name.substring(2,name.lastIndexOf('.')); boolean init=x.startsWith("i"); f=dm.partFor(e,n,init,Integer.parseInt(init?x.substring(1):x)); }
        }
        catch(com.rex.iptv.web.core.Hls.ExpiredException x){ code=403; }
        catch(com.rex.iptv.web.core.Hls.RefusedException x){ code=x.getCode(); }
        long len=text!=null?text.length:f!=null?f.length():-1;
        if(len<0||from>=len){ out.write(("HTTP/1.1 "+(len<0?code:416)+" No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); out.flush(); return; }
        String type=text!=null?"application/vnd.apple.mpegurl":name.endsWith(".ts")?"video/mp2t":"application/octet-stream";
        out.write(((from>0?"HTTP/1.1 206 Partial Content\r\nContent-Range: bytes "+from+"-"+(len-1)+"/"+len:"HTTP/1.1 200 OK")+"\r\nContent-Type: "+type+"\r\nContent-Length: "+(len-from)+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        if(text!=null) out.write(text,(int)from,(int)(len-from));
        else try(FileInputStream in=new FileInputStream(f)){ in.getChannel().position(from); byte[] b=new byte[65536]; int q; while((q=in.read(b))!=-1) out.write(b,0,q); }
        out.flush();
    }

    private void loop(){
        while(true){
            try{ Socket s=ss.accept(); new Thread(()->serve(s),"rex-grow-c").start(); }
            catch(Exception x){ return; }
        }
    }

    private void serve(Socket s){
        try(Socket sock=s){
            sock.setSoTimeout(30000);
            InputStream in=sock.getInputStream();
            StringBuilder head=new StringBuilder(); int c, nl=0;
            while((c=in.read())!=-1&&head.length()<8192){ head.append((char)c); if(c=='\n'){ if(++nl>=2) break; } else if(c!='\r') nl=0; }
            String[] lines=head.toString().split("\r?\n");
            if(lines.length==0||!lines[0].startsWith("GET ")) return;
            String path=lines[0].split(" ")[1];
            String id=Uri.decode(path.split("/")[1]);
            long from=0, to=-1;
            for(String l:lines) if(l.toLowerCase(java.util.Locale.ROOT).startsWith("range:")){
                String r=l.substring(l.indexOf('=')+1).trim(); String[] p=r.split("-",-1);
                try{ from=Long.parseLong(p[0].trim()); }catch(Exception ignored){}
                try{ if(p.length>1&&!p[1].trim().isEmpty()) to=Long.parseLong(p[1].trim()); }catch(Exception ignored){}
            }
            Downloads dm=Downloads.get(ctx);
            Downloads.Entry e=dm.byId(id);
            OutputStream out=sock.getOutputStream();
            if(e==null){ out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); return; }
            String[] way=path.split("/"); if(way.length==4&&way[2].equals("hls")){ serveParts(dm,e,way[3],from,out); return; }
            long total=e.total>0&&!Downloads.isHls(e.url)?e.total:-1;   // HLS: one growing .ts, length not known yet
            String mime=Downloads.mimeOf(e.fileName);
            StringBuilder h=new StringBuilder();
            if(total>0){
                long end=to>=0?Math.min(to,total-1):total-1;
                h.append(from>0||to>=0?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n")
                 .append("Content-Type: ").append(mime).append("\r\nAccept-Ranges: bytes\r\n")
                 .append("Content-Length: ").append(end-from+1).append("\r\n");
                if(from>0||to>=0) h.append("Content-Range: bytes ").append(from).append('-').append(end).append('/').append(total).append("\r\n");
                to=end;
            } else h.append("HTTP/1.1 200 OK\r\nContent-Type: ").append(mime).append("\r\n");
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(StandardCharsets.US_ASCII));
            long pos=from; byte[] buf=new byte[256*1024]; int idle=0;
            while(to<0||pos<=to){
                long have=e.contig>=0?e.contig:(e.partProgress!=null&&!e.partProgress.isEmpty()?MultiPart.contigOf(e.partProgress):dm.fileLength(e));
                if(have>pos){
                    long want=Math.min(buf.length,have-pos); if(to>=0) want=Math.min(want,to-pos+1);
                    int n=read(e,pos,buf,(int)want);
                    if(n<=0){ Thread.sleep(300); continue; }
                    out.write(buf,0,n); pos+=n; idle=0;
                } else {
                    // not saved yet: wait for the download (it stopped? then end here)
                    if(total>0&&(!e.active()||pos-have>2*1024*1024)){ // paused, or a jump far ahead: this comes from the net
                        java.net.HttpURLConnection hc=dm.openFrom(e,pos,to); if(hc==null) break;
                        try(InputStream net=hc.getInputStream()){ int n; while(pos<=to&&(n=net.read(buf,0,(int)Math.min(buf.length,to-pos+1)))!=-1){ out.write(buf,0,n); pos+=n; } }
                        finally { dm.doneWith(e,hc); }
                        break;
                    }
                    if(!e.active()) break;
                    if(++idle>600) break;      // about 3 minutes with nothing new
                    Thread.sleep(300);
                }
            }
            out.flush();
        }catch(Exception ignored){}
    }

    private int read(Downloads.Entry e,long pos,byte[] buf,int len){
        try{
            if(e.uri!=null&&e.uri.startsWith("content://")){
                try(ParcelFileDescriptor pfd=ctx.getContentResolver().openFileDescriptor(Uri.parse(e.uri),"r");
                    FileInputStream fis=new FileInputStream(pfd.getFileDescriptor())){
                    FileChannel ch=fis.getChannel(); ch.position(pos);
                    return ch.read(java.nio.ByteBuffer.wrap(buf,0,len));
                }
            }
            try(java.io.RandomAccessFile f=new java.io.RandomAccessFile(e.path,"r")){ f.seek(pos); return f.read(buf,0,len); }
        }catch(Exception x){ return -1; }
    }
}
