package app.codexphonelite;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import org.json.JSONObject;

public class WorkshopChecks {
    interface Throwing {void call() throws Exception;}
    static void rejects(Throwing fn)throws Exception{
        try{fn.call();throw new AssertionError("not rejected");}catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory(Path.of("build"),"qa-").toFile();
        var a=new Documents(root,"alice","1");
        var b=new Documents(root,"bob","1");
        var c=new Documents(root,"alice","2");
        String body="项目\t数量\t单价\n计划 & 审核\t4\t12.5\n=1+1\t7\t2";
        var sheet=a.save("订单.xlsx",body,"","示例",()->true);
        var id=sheet.getString("id");
        rejects(()->b.load(id));rejects(()->c.load(id));rejects(()->a.load("../x"));
        rejects(()->a.save("../../a.txt","x","","group",()->true));
        rejects(()->a.save("wrong.txt","x","","group",()->false));
        var revised=a.save("新订单.xlsx",body+"\n合计\t11\t64",id,"财务",()->true);
        assert a.list().size()==2;
        assert a.load(id).getString("content").equals(body);
        assert a.load(revised.getString("id")).getString("previous").equals(id);
        assert b.list().size()==0;
        var word=a.save("说明.docx","示例 <计划> & 审核\n第二段","","示例",()->true);
        Files.write(Path.of("build/check.docx"),Documents.bytes(a.load(word.getString("id"))));
        Files.write(Path.of("build/check.xlsx"),Documents.bytes(a.load(id)));
        assert J.utf8(Documents.bytes(J.obj("name","x.csv","content","a\t=1+1"))).contains("'=1+1");
        Files.writeString(root.toPath().resolve(Documents.hash("alice\n1".getBytes())).resolve(id+".json"),
            a.load(id).put("content","edited").toString());
        rejects(()->a.load(id));
        System.out.println("PASS names, versioning, chat/account isolation, cancellation, corruption, CSV formula protection");
        for (String url:new String[]{"http://example.org","https://127.0.0.1:123/","https://[::1]/","https://foo.local","https://example.org?token=test","https://user@example.org"})
            rejects(()->PublicWeb.checked(url));
        for (String addr:new String[]{"127.0.0.1","10.2.3.4","192.168.1.1","169.254.169.254","100.64.10.2","::1","fe80::20"})
            assert !PublicWeb.publicAddress(InetAddress.getByName(addr));
        var web=new PublicWeb("read this");
        rejects(()->web.read("https://example.org",()->true));
        rejects(()->web.search("unrequested",()->true));
        System.out.println("PASS web scheme, scope, credentials and reserved address rejection");
    }
}
