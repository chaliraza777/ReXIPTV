package com.rex.iptv;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.dnsoverhttps.DnsOverHttps;

/** App DNS: System, or DNS over HTTPS (Cloudflare / Google / Quad9 / AdGuard).
 *  Many IPTV hosts are blocked by the ISP's DNS; a DoH answer gets past that, VPN or not. */
final class Net {
    static final String[] MODES={"Auto","System","Cloudflare","Google","Quad9","AdGuard"};
    static volatile String mode="Auto";
    static volatile Dns dns;
    static volatile OkHttpClient client;
    static final Map<String,String[]> cache=new ConcurrentHashMap<>(); // host → {ip, time}

    static synchronized void setMode(String m){
        if(m==null) m="Auto";
        if(m.equals(mode)&&dns!=null) return;
        mode=m; dns=null; client=null; cache.clear();
    }
    /** Auto: the phone's DNS first (VPN or not), Cloudflare only when it can't answer. */
    static boolean custom(){ return !"System".equals(mode); }
    static boolean auto(){ return "Auto".equals(mode); }

    static synchronized Dns dns(){
        if(dns!=null) return dns;
        if(!custom()){ dns=Dns.SYSTEM; return dns; }
        final boolean systemFirst=auto();
        String url; String[] ips;
        switch(mode){
            case "Google": url="https://dns.google/dns-query"; ips=new String[]{"8.8.8.8","8.8.4.4"}; break;
            case "Quad9": url="https://dns.quad9.net/dns-query"; ips=new String[]{"9.9.9.9","149.112.112.112"}; break;
            case "AdGuard": url="https://dns.adguard-dns.com/dns-query"; ips=new String[]{"94.140.14.14","94.140.15.15"}; break;
            default: url="https://cloudflare-dns.com/dns-query"; ips=new String[]{"1.1.1.1","1.0.0.1"};
        }
        try{
            InetAddress[] boot=new InetAddress[ips.length];
            for(int i=0;i<ips.length;i++) boot[i]=InetAddress.getByName(ips[i]); // literals: no lookup
            OkHttpClient b=new OkHttpClient.Builder().connectTimeout(6,TimeUnit.SECONDS).readTimeout(6,TimeUnit.SECONDS).build();
            final Dns doh=new DnsOverHttps.Builder().client(b).url(HttpUrl.get(url))
                .bootstrapDnsHosts(java.util.Arrays.asList(boot)).includeIPv6(false).build();
            // if the DoH server can't be reached, the phone's own DNS still answers
            dns=host->{
                if(systemFirst){ try{ List<InetAddress> l=Dns.SYSTEM.lookup(host); if(!l.isEmpty()) return l; }catch(Exception ignored){} return doh.lookup(host); }
                try{ List<InetAddress> l=doh.lookup(host); if(!l.isEmpty()) return l; }catch(Exception ignored){} return Dns.SYSTEM.lookup(host); };
        }catch(Exception e){ dns=Dns.SYSTEM; }
        return dns;
    }
    /** For the player: OkHttp with the chosen DNS. */
    static synchronized OkHttpClient client(){
        if(client==null) client=new OkHttpClient.Builder().dns(dns()).followRedirects(true).followSslRedirects(true)
            .connectTimeout(12,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS).retryOnConnectionFailure(true).build();
        return client;
    }
    static boolean isIp(String h){ return h!=null&&(h.matches("\\d{1,3}(\\.\\d{1,3}){3}")||h.contains(":")); }
    /** IPv4 for a host from the chosen DNS (cached 10 minutes), or null to let the system resolve it. */
    static String resolve(String host){
        if(!custom()||host==null||host.isEmpty()||isIp(host)) return null;
        String[] c=cache.get(host);
        if(c!=null&&System.currentTimeMillis()-Long.parseLong(c[1])<10*60*1000) return c[0];
        if(auto()){ try{ InetAddress.getAllByName(host); return null; }catch(Exception e){ /* phone DNS failed: ask DoH */ } }
        try{
            for(InetAddress a:dns().lookup(host)) if(a instanceof java.net.Inet4Address){
                String ip=a.getHostAddress(); cache.put(host,new String[]{ip,String.valueOf(System.currentTimeMillis())}); return ip; }
        }catch(Exception ignored){}
        return null;
    }
}
