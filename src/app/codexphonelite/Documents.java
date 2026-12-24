package app.codexphonelite;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.json.JSONObject;

/** Immutable revisions. The only physical names are hashes and random IDs. */
final class Documents {
    private final File root;
    private static final String ID = "[0-9a-f]{32}";
    private static final int MAX = 65536;
    static String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
    Documents(File parent, String owner, String session) throws Exception {
        if (owner == null || session == null) throw new IOException("NO_CHAT");
        root = new File(parent,hash((owner + "\n" + session).getBytes(StandardCharsets.UTF_8)));
    }
    static void checkName(String name) throws IOException {
        if (!name.matches("[\\p{L}\\p{N}_() -][\\p{L}\\p{N}_.() -]{0,63}\\.(txt|md|csv|xlsx|docx|json)")
                || !name.equals(name.strip()) || name.contains("..")) throw new IOException("BAD_NAME");
    }
    private File file(String id) throws IOException {
        if (!id.matches(ID)) throw new IOException("INVALID_DOCUMENT");
        return new File(root,id+".json");
    }
    void remove(String id)throws Exception { if(!file(id).delete())throw new IOException("DELETE_FAILED"); }
    JSONObject load(String id) throws Exception {
        File f=file(id);
        if (!f.isFile() || f.length()>500000) throw new IOException("DOCUMENT_MISSING");
        JSONObject doc = new JSONObject(J.utf8(java.nio.file.Files.readAllBytes(f.toPath())));
        checkName(doc.getString("name"));
        if (!id.equals(doc.getString("id")) || !hash(bytes(doc)).equals(doc.getString("sha256")))
            throw new IOException("VERIFY_FAILED");
        return doc;
    }
    List<JSONObject> list() throws Exception {
        List<JSONObject> out=new ArrayList<>();
        File[] files=root.listFiles();
        if(files!=null) for(File f:files) if(f.getName().matches(ID+"\\.json")) {
            var doc = new JSONObject(J.utf8(java.nio.file.Files.readAllBytes(f.toPath())));
            doc.remove("content");
            out.add(doc);
        }
        out.sort(Comparator.comparingLong((JSONObject r)->r.optLong("time")).reversed());
        return out;
    }
    JSONObject save(String name,String content,String parent,String group,java.util.function.BooleanSupplier live) throws Exception {
        checkName(name);
        if(!group.matches("[\\p{L}\\p{N}_ -]{1,24}")) throw new IOException("BAD_GROUP");
        if(!parent.isEmpty()) load(parent);
        if(content.isBlank() || content.length()>MAX || content.matches("(?s).*[^\\x09\\x0A\\x0D\\x20-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}].*"))
            throw new IOException("INVALID_CONTENT");
        if(name.endsWith(".json")) {
            var parser=new org.json.JSONTokener(content);
            parser.nextValue();
            if(parser.nextClean()!=0) throw new IOException("INVALID_JSON");
        }
        var docs=list();
        if(docs.size()>=64)throw new IOException("WORKSPACE_FULL");
        var doc=J.obj("id",J.token().substring(0,32),"name",name,"group",group,"time",System.currentTimeMillis(),
                "content",content,"characters",content.length(),"previous",parent);
        byte[] output=bytes(doc);
        J.put(doc,"sha256",hash(output));
        J.put(doc,"bytes",output.length);
        if(!root.isDirectory() && !root.mkdirs()) throw new IOException("SAVE_FAILED");
        File target=file(doc.getString("id"));
        File temp=File.createTempFile("save-", ".tmp",root);
        try {
            try(var stream=new FileOutputStream(temp)){
                stream.write(doc.toString().getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
            if(!live.getAsBoolean())throw new IOException("REVOKED");
            if(target.exists() || !temp.renameTo(target))throw new IOException("SAVE_FAILED");
            var check=load(doc.getString("id"));
            check.remove("content");
            return check;
        } finally { temp.delete(); }
    }
    static String mime(String name) {
        if(name.endsWith(".docx"))return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if(name.endsWith(".xlsx"))return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if(name.endsWith(".csv"))return "text/csv";
        if(name.endsWith(".json"))return "application/json";
        return "text/plain";
    }
    private static String xml(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");}
    private static void entry(ZipOutputStream z,String path,String content)throws Exception {
        var e=new ZipEntry(path);
        e.setTime(new GregorianCalendar(2000,Calendar.JANUARY,1,0,0,0).getTimeInMillis());
        z.putNextEntry(e);
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }
    private static String col(int n) {
        String a="";
        while(n>0){a=(char)('A'+((n-1)%26))+a;n=(n-1)/26;}
        return a;
    }
    private static final String REL="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static String rel(String type,String path) {
        return "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\""+REL+"/"+type+"\" Target=\""+path+"\"/></Relationships>";
    }
    static byte[] bytes(JSONObject doc)throws Exception {
        String name=doc.getString("name"), text=doc.getString("content");
        boolean word=name.endsWith(".docx"), sheet=name.endsWith(".xlsx");
        if(!word && !sheet){
            if(name.endsWith(".csv")){
                var csv=new StringBuilder("\ufeff");
                for(String row:text.split("\\R")){
                    var cells=new StringJoiner(",");
                    for(String cell:row.split("\t",-1)){
                        if(cell.stripLeading().matches("^[=+@-].*")&&!cell.matches("-?[0-9]+(\\.[0-9]+)?"))cell="'"+cell;
                        cells.add("\""+cell.replace("\"","\"\"")+"\"");
                    }
                    csv.append(cells).append("\r\n");
                }
                text=csv.toString();
            }
            return text.getBytes(StandardCharsets.UTF_8);
        }
        var os=new ByteArrayOutputStream();
        try(var z=new ZipOutputStream(os)){
            String path=word?"word/document.xml":"xl/workbook.xml";
            String prefix="application/vnd.openxmlformats-officedocument.";
            entry(z,"[Content_Types].xml","<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/"+path+"\" ContentType=\""+prefix+(word?"wordprocessingml.document.main+xml":"spreadsheetml.sheet.main+xml")+"\"/>"+(word?"":"<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\""+prefix+"spreadsheetml.worksheet+xml\"/>")+"</Types>");
            entry(z,"_rels/.rels",rel("officeDocument",path));
            var b=new StringBuilder();
            if(word){
                b.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
                for(String line:text.split("\\R",-1))b.append("<w:p><w:r><w:t xml:space=\"preserve\">").append(xml(line)).append("</w:t></w:r></w:p>");
                entry(z,path,b.append("<w:sectPr/></w:body></w:document>").toString());
            }else{
                String ns="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
                entry(z,path,"<workbook xmlns=\""+ns+"\" xmlns:r=\""+REL+"\"><sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
                entry(z,"xl/_rels/workbook.xml.rels",rel("worksheet","worksheets/sheet1.xml"));
                b.append("<worksheet xmlns=\"").append(ns).append("\"><sheetData>");
                int r=0;
                for(String row:text.split("\\R")){
                    if(++r>3000)throw new IOException("TABLE_LIMIT");
                    b.append("<row r=\"").append(r).append("\">");
                    int c=0;
                    for(String cell:row.split("\t",-1)){
                        if(++c>128 || cell.length()>32767)throw new IOException("TABLE_LIMIT");
                        b.append("<c r=\"").append(col(c)).append(r).append("\"");
                        if(cell.matches("-?(0|[1-9][0-9]{0,13})(\\.[0-9]{1,10})?"))b.append("><v>").append(cell).append("</v></c>");
                        else b.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(xml(cell)).append("</t></is></c>");
                    }
                    b.append("</row>");
                }
                entry(z,"xl/worksheets/sheet1.xml",b.append("</sheetData></worksheet>").toString());
            }
        }
        return os.toByteArray();
    }
}
