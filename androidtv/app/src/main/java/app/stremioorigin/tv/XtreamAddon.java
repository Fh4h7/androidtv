package app.stremioorigin.tv;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/* Local Stremio addon for Xtream: live TV, movies and series. */
final class XtreamAddon {
    static final String ID = "org.iptv.xtream", PREFIX = "xt:";
    static final int MAX_CATS = 60, MAX_CH = 1000;
    static final long CACHE_MS = 10 * 60 * 1000L;
    static final class Cat { final String id, name; Cat(String id, String name) { this.id=id; this.name=name; } }
    static final class Ch { final String id,name,logo,catId; Ch(String id,String name,String logo,String catId){this.id=id;this.name=name;this.logo=logo;this.catId=catId;} }
    static final class Vod { final String id,name,logo,catId,ext,plot,year; Vod(String id,String name,String logo,String catId,String ext,String plot,String year){this.id=id;this.name=name;this.logo=logo;this.catId=catId;this.ext=ext;this.plot=plot;this.year=year;} }
    static final class Episode { final String id,title,ext,season,number; Episode(String id,String title,String ext,String season,String number){this.id=id;this.title=title;this.ext=ext;this.season=season;this.number=number;} }
    interface Source {
        List<Cat> categories() throws Exception;
        List<Ch> channels(String categoryId) throws Exception;
        String url(String streamId,String ext); String ext();
        List<Cat> movieCategories() throws Exception; List<Cat> seriesCategories() throws Exception;
        List<Vod> movies(String categoryId) throws Exception; List<Vod> series(String categoryId) throws Exception;
        List<Episode> episodes(String seriesId) throws Exception;
        String movieUrl(String streamId,String ext); String episodeUrl(String episodeId,String ext);
    }
    private final Source src; private final boolean hideAdult;
    private ServerSocket server; private volatile boolean running;
    private List<Cat> liveCats,movieCats,seriesCats; private long liveAt,movieAt,seriesAt;
    private final Map<String,List<?>> cache=new HashMap<>(); private final Map<String,Long> cacheAt=new HashMap<>();
    XtreamAddon(Source src,boolean hideAdult){this.src=src;this.hideAdult=hideAdult;}
    synchronized int start(int preferred){if(running)return server.getLocalPort();try{try{server=new ServerSocket(preferred,16,InetAddress.getByName("127.0.0.1"));}catch(IOException busy){server=new ServerSocket(0,16,InetAddress.getByName("127.0.0.1"));}}catch(IOException e){return 0;}running=true;Thread t=new Thread(()->{while(running){try{final Socket s=server.accept();Thread w=new Thread(()->serve(s),"xtream-conn");w.setDaemon(true);w.start();}catch(IOException e){if(!running)break;}}},"xtream-accept");t.setDaemon(true);t.start();return server.getLocalPort();}
    synchronized void stop(){running=false;try{if(server!=null)server.close();}catch(IOException ignored){}server=null;}
    int port(){return running&&server!=null?server.getLocalPort():0;}
    synchronized void refresh(){liveCats=movieCats=seriesCats=null;cache.clear();cacheAt.clear();}
    private static final java.util.regex.Pattern ADULT=java.util.regex.Pattern.compile("(?i)\\b(xxx|adult|porn|18\\s*\\+|erotic|sex)\\b");
    private List<Cat> filter(List<Cat> in){List<Cat> out=new ArrayList<>();for(Cat c:in)if(!(hideAdult&&ADULT.matcher(c.name).find()))out.add(c);return out;}
    private synchronized List<Cat> cats(String type)throws Exception{long now=System.currentTimeMillis();if("tv".equals(type)){if(liveCats==null||now-liveAt>CACHE_MS){liveCats=filter(src.categories());liveAt=now;}return liveCats;}if("movie".equals(type)){if(movieCats==null||now-movieAt>CACHE_MS){movieCats=filter(src.movieCategories());movieAt=now;}return movieCats;}if(seriesCats==null||now-seriesAt>CACHE_MS){seriesCats=filter(src.seriesCategories());seriesAt=now;}return seriesCats;}
    @SuppressWarnings("unchecked") private synchronized <T> List<T> cached(String key,Loader<T> loader)throws Exception{Long at=cacheAt.get(key);if(at!=null&&System.currentTimeMillis()-at<CACHE_MS)return(List<T>)cache.get(key);List<T> v=loader.load();cache.put(key,v);cacheAt.put(key,System.currentTimeMillis());return v;}
    interface Loader<T>{List<T> load()throws Exception;}
    private String catalogId(String type,String id){return "iptv_"+type+"_"+id;}
    private String typeForCatalog(String id){if(id.startsWith("iptv_tv_"))return"tv";if(id.startsWith("iptv_movie_"))return"movie";if(id.startsWith("iptv_series_"))return"series";return null;}
    private String categoryForCatalog(String id){int p=id.indexOf('_',5);return p<0?"":id.substring(p+1);}
    private static String esc(String s){StringBuilder b=new StringBuilder();if(s!=null)for(int i=0;i<s.length();i++){char c=s.charAt(i);switch(c){case'"':b.append("\\\"");break;case'\\':b.append("\\\\");break;case'\n':b.append("\\n");break;case'\r':b.append("\\r");break;case'\t':b.append("\\t");break;default:if(c<32)b.append(String.format("\\u%04x",(int)c));else b.append(c);}}return b.toString();}
    private static String meta(Ch c){return"{\"id\":\"xt:"+esc(c.id)+"\",\"type\":\"tv\",\"name\":\""+esc(c.name)+"\",\"poster\":\""+esc(c.logo)+"\",\"logo\":\""+esc(c.logo)+"\"}";}
    private static String vodMeta(Vod v,String type){return"{\"id\":\"xt"+("movie".equals(type)?"m":"s")+":"+esc(v.id)+"\",\"type\":\""+type+"\",\"name\":\""+esc(v.name)+"\",\"poster\":\""+esc(v.logo)+"\",\"description\":\""+esc(v.plot)+"\",\"releaseInfo\":\""+esc(v.year)+"\"}";}
    String manifest()throws Exception{StringBuilder b=new StringBuilder("{\"id\":\""+ID+"\",\"version\":\"1.1.0\",\"name\":\"IPTV\",\"description\":\"Live TV, movies and series from your Xtream subscription\",\"resources\":[\"catalog\",\"meta\",\"stream\"],\"types\":[\"tv\",\"movie\",\"series\"],\"idPrefixes\":[\"xt:\",\"xtm:\",\"xts:\"],\"catalogs\":[");boolean comma=false;for(String type:new String[]{"tv","movie","series"}){for(Cat c:cats(type)){if(comma)b.append(',');comma=true;b.append("{\"type\":\"").append(type).append("\",\"id\":\"").append(catalogId(type,c.id)).append("\",\"name\":\"").append(esc(c.name)).append("\"}");}}return b.append("]}").toString();}
    private String catalog(String type,String id)throws Exception{String cid=categoryForCatalog(id);StringBuilder b=new StringBuilder("{\"metas\":[");if("tv".equals(type)){List<Ch> l=cached("tv:"+cid,()->src.channels(cid));for(int i=0;i<Math.min(MAX_CH,l.size());i++){if(i>0)b.append(',');b.append(meta(l.get(i)));}}else{List<Vod> l=cached(type+":"+cid,()->"movie".equals(type)?src.movies(cid):src.series(cid));for(int i=0;i<Math.min(MAX_CH,l.size());i++){if(i>0)b.append(',');b.append(vodMeta(l.get(i),type));}}return b.append("],\"cacheMaxAge\":300}").toString();}
    private String stream(String type,String id)throws Exception{if("tv".equals(type)){String f=src.ext(),other=f.equals("ts")?"m3u8":"ts";return"{\"streams\":[{\"url\":\""+esc(src.url(id,f))+"\",\"name\":\"IPTV\"},{\"url\":\""+esc(src.url(id,other))+"\",\"name\":\"IPTV ("+other+")\"}]}";}if("movie".equals(type)){String f="mp4";return"{\"streams\":[{\"url\":\""+esc(src.movieUrl(id,f))+"\",\"name\":\"IPTV movie\"}]}";}String[] a=id.split(":",3);if(a.length<2)return null;return"{\"streams\":[{\"url\":\""+esc(src.episodeUrl(a[1],a.length>2?a[2]:"mp4"))+"\",\"name\":\"IPTV episode\"}]}";}
    private String seriesMeta(String seriesId)throws Exception{List<Vod> all=cached("series:*",()->src.series(null));Vod found=null;for(Vod v:all)if(v.id.equals(seriesId)){found=v;break;}if(found==null)return null;List<Episode> eps=src.episodes(seriesId);StringBuilder b=new StringBuilder("{\"meta\":").append(vodMeta(found,"series").replace("}", ",\"videos\":["));for(int i=0;i<eps.size();i++){Episode e=eps.get(i);if(i>0)b.append(',');b.append("{\"id\":\"xts:").append(esc(seriesId)).append(':').append(esc(e.id)).append(':').append(esc(e.ext)).append("\",\"title\":\"").append(esc(e.title)).append("\",\"season\":").append(e.season.isEmpty()?1:e.season).append(",\"episode\":").append(e.number.isEmpty()?i+1:e.number).append('}');}return b.append("]}}").toString();}
    String route(String path)throws Exception{if(path.equals("/manifest.json"))return manifest();String[] p=path.split("/");if(p.length<4||!p[0].isEmpty())return null;String type=p[2],id=dec(p[3]);if(id.endsWith(".json"))id=id.substring(0,id.length()-5);switch(p[1]){case"catalog":return catalog(type,id);case"stream":if(id.startsWith("xt:"))return stream("tv",id.substring(3));if(id.startsWith("xtm:"))return stream("movie",id.substring(4));if(id.startsWith("xts:"))return stream("series",id.substring(4));return null;case"meta":if(id.startsWith("xts:"))return seriesMeta(id.substring(4));if(id.startsWith("xtm:")){String sid=id.substring(4);List<Vod> all=cached("movie:*",()->src.movies(null));for(Vod v:all)if(v.id.equals(sid))return "{\"meta\":"+vodMeta(v,"movie")+"}";return null;}if(id.startsWith("xt:")){String sid=id.substring(3);List<Ch> all=cached("tv:*",()->src.channels(null));for(Ch c:all)if(c.id.equals(sid))return "{\"meta\":"+meta(c)+"}";return null;}return null;default:return null;}}
    private void serve(Socket s){try{s.setSoTimeout(15000);BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.ISO_8859_1));String req=in.readLine();if(req==null)return;for(String h;(h=in.readLine())!=null&&!h.isEmpty();){}String[] p=req.split(" ");String path=p.length>1?p[1]:"/";int q=path.indexOf('?');if(q>=0)path=path.substring(0,q);int code=200;String body;try{body=route(path);if(body==null){code=404;body="{\"err\":\"not found\"}";}}catch(Exception e){code=502;body="{\"err\":\"the server did not answer\"}";}byte[] bb=body.getBytes(StandardCharsets.UTF_8);OutputStream out=s.getOutputStream();out.write(("HTTP/1.1 "+code+(code==200?" OK":" Error")+"\r\nContent-Type: application/json; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: "+bb.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));out.write(bb);out.flush();}catch(IOException ignored){}finally{try{s.close();}catch(IOException ignored){}}}
    private static String dec(String s){try{return URLDecoder.decode(s.replace("+","%2B"),"UTF-8");}catch(Exception e){return s;}}
}
