package com.xlib.txtreader;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class DocumentFormats {
    private DocumentFormats() { }
    static String detect(File file, String name) throws IOException {
        byte[] head = new byte[1024];
        int count;
        try (FileInputStream input = new FileInputStream(file)) { count = input.read(head); }
        if (count <= 0) throw new IOException("文件为空");
        String header = new String(head, 0, count, StandardCharsets.ISO_8859_1);
        if (header.startsWith("%PDF-")) return "pdf";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) throw new IOException("文件内容不是有效 PDF");
        if (count > 3 && head[0] == 'P' && head[1] == 'K') return "epub";
        if (lower.endsWith(".epub")) throw new IOException("文件内容不是有效 EPUB");
        return "txt";
    }
    static void validate(Context context, File file, String format) throws Exception {
        if ("pdf".equals(format)) PdfDocument.validate(context, file);
        else if ("epub".equals(format)) try (EpubDocument ignored = new EpubDocument(context, file)) { }
    }
}
