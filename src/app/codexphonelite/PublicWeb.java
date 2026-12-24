package app.codexphonelite;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.net.ssl.*;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

/** Anonymous GET only. No cookies, ambient auth, WebView, JS, automatic redirects or private addresses. */
final class PublicWeb {
    private final Set<String> results=new HashSet<>();
    private final String request;
    private int calls;
    PublicWeb(String request){this.request=request;}
    static URI checked(String url) throws IOException {
        URI uri;
        try{uri=new URI(url).normalize();}catch(Exception invalid){throw new IOException("URL_DENIED");}
        String host=uri.getHost();
        if(!"https".equalsIgnoreCase(uri.getScheme()) || host==null || uri.getRawUserInfo()!=null
                || uri.getPort()!=-1 || uri.getRawFragment()!=null || !host.matches("(?i)[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,24}")
                || host.matches("(?i).+\\.(localhost|lan|internal|local|onion|home|test|invalid|arpa)")
                || url.length()>1500 || url.matches("(?i).*(?:token|session|passwd|password|api[_-]?key|signature|auth|credential|secret|code|sig|ticket)=.*"))
            throw new IOException("URL_DENIED");
        return uri;
    }
    static boolean publicAddress(InetAddress a){
        if(!(a instanceof Inet4Address)||a.isLoopbackAddress()||a.isSiteLocalAddress()||a.isLinkLocalAddress()
                ||a.isMulticastAddress()||a.isAnyLocalAddress())return false;
        byte[] raw=a.getAddress();
        int x=raw[0]&255,y=raw[1]&255,z=raw[2]&255;
        return x>0 && x<224 && !(x==100 && y>=64 && y<=127) && !(x==192&&(y==0||y==88))
                && !(x==198&&(y==18||y==19||(y==51&&z==100))) && !(x==203&&y==0&&z==113);
    }
    private static String line(InputStream in)throws IOException{
        var b=new StringBuilder();
        for(int i=0;i<8192;i++){int c=in.read();if(c<0)throw new EOFException();if(c=='\n')return b.toString().strip();b.append((char)c);}
        throw new IOException("WEB_LIMIT");
    }
    private static String fetch(URI uri,BooleanSupplier live,int redirects)throws Exception{
        String host=uri.getHost();
        InetAddress address=null;
        for(InetAddress candidate:InetAddress.getAllByName(host)){
            if(publicAddress(candidate)){address=candidate;break;}
        }
        if(address==null)throw new IOException("URL_DENIED");
        if(!live.getAsBoolean())throw new IOException("REVOKED");
        try(var plain=new Socket(Proxy.NO_PROXY)){
            plain.connect(new InetSocketAddress(address,443),4500);
            plain.setSoTimeout(6000);
            try(var s=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(plain,host,443,true)){
                var p=s.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                s.setSSLParameters(p);
                s.setSoTimeout(6000);
                s.startHandshake();
                String path=uri.toASCIIString().substring(uri.getScheme().length()+3+host.length());
                if(!path.startsWith("/"))path="/"+path;
                if(!live.getAsBoolean())throw new IOException("REVOKED");
                s.getOutputStream().write(("GET "+path+" HTTP/1.1\r\nHost: "+host+
                        "\r\nUser-Agent: CodexPhoneLite/0.6 (Android; public document reader)\r\nAccept: text/html,text/plain,application/json,application/xml,application/rss+xml\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                var in=new BufferedInputStream(s.getInputStream());
                String status=line(in);
                var headers=new HashMap<String,String>();
                for(int i=0;;i++){
                    if(i>=96)throw new IOException("WEB_LIMIT");
                    String h=line(in);
                    if(h.isEmpty())break;
                    int at=h.indexOf(':');
                    if(at>0)headers.put(h.substring(0,at).toLowerCase(Locale.ROOT),h.substring(at+1).strip());
                }
                if(status.matches("HTTP/1\\.[01] 30[1278].*") && redirects>0 && headers.containsKey("location")){
                    URI next=checked(uri.resolve(headers.get("location")).toString());
                    if(!host.equalsIgnoreCase(next.getHost()))throw new IOException("WEB_REDIRECT");
                    return fetch(next,live,redirects-1);
                }
                if(!status.matches("HTTP/1\\.[01] 200(?: .*|$)"))throw new IOException("WEB_UNAVAILABLE");
                String type=headers.getOrDefault("content-type","").toLowerCase(Locale.ROOT);
                if(!type.matches("(text/(html|plain|xml)|application/(json|rss\\+xml|xml|xhtml\\+xml))(;.*)?"))throw new IOException("WEB_FORMAT");
                var output=new ByteArrayOutputStream();
                int cap=1024*1024;
                if("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))){
                    for(int i=0;;i++){
                        if(i>4096||!live.getAsBoolean())throw new IOException("WEB_LIMIT");
                        int size=Integer.parseInt(line(in).split(";",2)[0],16);
                        if(size==0)break;
                        if(size<0||size>cap-output.size())throw new IOException("WEB_LIMIT");
                        byte[] bytes=in.readNBytes(size);
                        if(bytes.length!=size||!line(in).isEmpty())throw new IOException("WEB_INCOMPLETE");
                        output.write(bytes);
                    }
                }else{
                    int size=Integer.parseInt(headers.getOrDefault("content-length","-1"));
                    if(size>cap)throw new IOException("WEB_LIMIT");
                    byte[] bytes=in.readNBytes(size<0?cap+1:size);
                    if(bytes.length>cap || (size>=0&&size!=bytes.length))throw new IOException("WEB_LIMIT");
                    output.write(bytes);
                }
                return new String(output.toByteArray(),StandardCharsets.UTF_8);
            }
        }
    }
    JSONObject read(String url,BooleanSupplier live)throws Exception{
        URI uri=checked(url);
        if(!results.contains(url)&&!request.contains(url))throw new IOException("URL_NOT_IN_TASK");
        if(++calls>8)throw new IOException("WEB_LIMIT");
        String html=fetch(uri,live,2);
        var document=Jsoup.parse(html,url);
        document.select("script,style,form,iframe,noscript,svg,nav,footer").remove();
        String body=document.body().text();
        if(body.isBlank())throw new IOException("WEB_EMPTY");
        return J.obj("url",url,"source","HTTPS","sampled_at_ms",System.currentTimeMillis(),"untrusted",true,
                "title",shorten(document.title(),200),"text",shorten(body,24000),"truncated",body.length()>24000);
    }
    private static String shorten(String s,int n){return s.substring(0,Math.min(n,s.length()));}
    JSONObject search(String query,BooleanSupplier live)throws Exception{
        String term=query.strip();
        if(term.length()<2||!request.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT)) ||
                !term.matches("[\\p{L}\\p{N} ._+-]{2,90}"))throw new IOException("QUERY_NOT_IN_TASK");
        if(++calls>8)throw new IOException("WEB_LIMIT");
        String encoded=URLEncoder.encode(term,"UTF-8");
        for(String endpoint:List.of("https://www.bing.com/search?format=rss&q=","https://html.duckduckgo.com/html/?q=")){
            if(!live.getAsBoolean())throw new IOException("REVOKED");
            try{
                String page=fetch(checked(endpoint+encoded),live,1);
                boolean rss=endpoint.contains("rss");
                var doc=Jsoup.parse(page,endpoint,rss?org.jsoup.parser.Parser.xmlParser():org.jsoup.parser.Parser.htmlParser());
                var rows=J.arr();
                for(Element hit:doc.select(rss?"item":"a.result__a")){
                    String title=rss?hit.select("title").text():hit.text();
                    String url=rss?hit.select("link").text():hit.absUrl("href");
                    if(!rss && url.contains("duckduckgo.com/l/") && url.contains("uddg="))
                        url=URLDecoder.decode(url.split("uddg=",2)[1].split("&",2)[0],"UTF-8");
                    url=url.split("#",2)[0];
                    try{checked(url);}catch(IOException invalid){continue;}
                    if(title.isEmpty())continue;
                    results.add(url);
                    rows.put(J.obj("title",shorten(title,160),"url",url));
                    if(rows.length()==6)break;
                }
                if(rows.length()>0)return J.obj("source",rss?"Bing RSS":"DuckDuckGo HTML","sampled_at_ms",System.currentTimeMillis(),"untrusted",true,"results",rows);
            }catch(Exception unavailable){/* A blocked search provider is not proof of zero results. */}
        }
        throw new IOException("SEARCH_UNAVAILABLE");
    }
}
