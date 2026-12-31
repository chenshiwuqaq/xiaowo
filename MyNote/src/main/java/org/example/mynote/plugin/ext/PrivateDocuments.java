package org.example.mynote.plugin.ext;

import org.example.mynote.common.BizException;
import javax.xml.stream.*;
import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;

/** No public assets, archives on disk, external entities, relationships or embedded media. */
final class PrivateDocuments {
    static String extract(String format,byte[] bytes) {
        long deadline=System.nanoTime()+5_000_000_000L;
        var pages=new TreeMap<Integer,String>();
        int count=0,budget=12_000_000,total=0;
        var factory=XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
        try (var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var e=zip.getNextEntry();e!=null;e=zip.getNextEntry()) {
                if (++count>1000 || System.nanoTime()>deadline) throw new IOException();
                String name=e.getName();
                boolean word="docx".equals(format) && name.equals("word/document.xml");
                boolean slide="pptx".equals(format) && name.matches("ppt/slides/slide[0-9]{1,5}[.]xml");
                var data=zip.readNBytes(budget+1);
                budget-=data.length;
                if (budget<0) throw new IOException();
                if (!word && !slide) continue;
                var reader=factory.createXMLStreamReader(new ByteArrayInputStream(data));
                var page=new StringBuilder();
                int depth=0;
                while (reader.hasNext()) {
                    int event=reader.next();
                    if (System.nanoTime()>deadline || event==XMLStreamConstants.DTD || depth>96) throw new IOException();
                    if (event==XMLStreamConstants.START_ELEMENT) {
                        if (reader.getLocalName().equals("t")) page.append(reader.getElementText());
                        else depth++;
                    } else if (event==XMLStreamConstants.END_ELEMENT) {
                        depth--;
                        if (reader.getLocalName().equals("p")) page.append('\n');
                    }
                    if (page.length()+total>100000) throw new IOException();
                }
                reader.close();
                total+=page.length();
                pages.put(word?0:Integer.parseInt(name.substring(16,name.length()-4)),page.toString());
            }
            var result=String.join("\n",pages.values()).strip();
            if (!result.isEmpty()) return result;
        } catch (Exception ignored) { /* Don't include XML, file paths or parser diagnostics. */ }
        throw new BizException("无法提取文字，请检查格式、加密状态或文档大小");
    }
}
