package com.xlib.txtreader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.rendering.PDFRenderer;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Worker-owned PDF session. Decrypted content and rendered pages stay in memory. */
final class PdfDocument implements AutoCloseable {
    static final long MAX_FILE_BYTES = 256L * 1024 * 1024;
    private final PDDocument document;
    final int pageCount;
    final boolean mayExtract;

    PdfDocument(Context context, File file, String password) throws IOException {
        if (file.length() > MAX_FILE_BYTES) throw new IOException("PDF 超过 256 MiB，请选择较小的文件");
        PDFBoxResourceLoader.init(context.getApplicationContext());
        document = PDDocument.load(file, password == null ? "" : password,
                MemoryUsageSetting.setupMainMemoryOnly(96L * 1024 * 1024));
        pageCount = document.getNumberOfPages();
        if (pageCount < 1 || pageCount > 100_000) { document.close(); throw new IOException("PDF 页数无效或超过支持范围"); }
        mayExtract = document.getCurrentAccessPermission().canExtractContent();
    }

    static void validate(Context context, File file) throws IOException {
        try (PdfDocument ignored = new PdfDocument(context, file, null)) { }
        catch (InvalidPasswordException needsPassword) {
            // A successfully parsed encrypted document is retained for the opening-password flow.
        }
    }

    synchronized Page render(int index, int width) throws IOException {
        if (index < 0 || index >= pageCount) throw new IOException("页码超出文档范围");
        PDPage page = document.getPage(index);
        checkImageCodecs(page.getResources(),new java.util.HashSet<>());
        boolean rotated = Math.floorMod(page.getRotation(), 180) != 0;
        float pointsWide = rotated ? page.getCropBox().getHeight() : page.getCropBox().getWidth();
        float pointsHigh = rotated ? page.getCropBox().getWidth() : page.getCropBox().getHeight();
        float scale = Math.min(Math.max(400, Math.min(width, 1600)) / Math.max(1, pointsWide),
                (float) Math.sqrt(4_000_000d / Math.max(1d, pointsWide * pointsHigh)));
        PDFRenderer renderer = new PDFRenderer(document);
        renderer.setSubsamplingAllowed(true);
        Bitmap bitmap = renderer.renderImage(index, scale);
        Text text;
        try { text=text(index); } catch(IOException extractionFailure){text=new Text("",new ArrayList<>());}
        return new Page(bitmap, text.value, text.boxes, pointsWide, pointsHigh);
    }

    private static void checkImageCodecs(com.tom_roush.pdfbox.pdmodel.PDResources resources,java.util.Set<com.tom_roush.pdfbox.cos.COSBase> visited)throws IOException {
        if(resources==null||!visited.add(resources.getCOSObject()))return;
        for(com.tom_roush.pdfbox.cos.COSName name:resources.getXObjectNames()){
            com.tom_roush.pdfbox.pdmodel.graphics.PDXObject object=resources.getXObject(name);
            if(object instanceof com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject){
                com.tom_roush.pdfbox.cos.COSBase filters=object.getCOSObject().getDictionaryObject(com.tom_roush.pdfbox.cos.COSName.FILTER);
                String value=String.valueOf(filters);
                if(value.contains("JPXDecode")||value.contains("JBIG2Decode"))throw new IOException("此 PDF 包含暂不支持的 JPEG2000/JBIG2 图片编码");
            }else if(object instanceof com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject)checkImageCodecs(((com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject)object).getResources(),visited);
        }
    }

    synchronized Text text(int index) throws IOException {
        if (!mayExtract) return new Text("", new ArrayList<>());
        Collector collector = new Collector(document.getPage(index));
        collector.setSortByPosition(true);
        collector.setStartPage(index + 1); collector.setEndPage(index + 1);
        collector.getText(document);
        return new Text(collector.text.toString(), collector.boxes);
    }

    synchronized float pageHeight(int index) {
        PDPage page = document.getPage(index);
        return Math.floorMod(page.getRotation(), 180) == 0 ? page.getCropBox().getHeight() : page.getCropBox().getWidth();
    }

    @Override public synchronized void close() throws IOException { document.close(); }

    static final class Text {
        final String value;
        final List<RectF> boxes;
        Text(String value, List<RectF> boxes) { this.value = value; this.boxes = boxes; }
    }
    static final class Page {
        final Bitmap bitmap;
        final String text;
        final List<RectF> boxes;
        final float width, height;
        Page(Bitmap bitmap, String text, List<RectF> boxes, float width, float height) {
            this.bitmap = bitmap; this.text = text; this.boxes = boxes; this.width = width; this.height = height;
        }
    }
    private static final class Collector extends PDFTextStripper {
        final StringBuilder text = new StringBuilder();
        final List<RectF> boxes = new ArrayList<>();
        final PDPage page;
        Collector(PDPage page) throws IOException { this.page=page; }
        private RectF geometry(TextPosition p) {
            float x=p.getTextMatrix().getTranslateX(), y=p.getTextMatrix().getTranslateY();
            double angle=Math.toRadians(p.getDir());
            float ax=(float)Math.cos(angle), ay=(float)Math.sin(angle);
            float w=p.getWidthDirAdj(), h=p.getHeightDir();
            float width=page.getCropBox().getWidth(), height=page.getCropBox().getHeight();
            RectF result=new RectF(Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY);
            int rotation=Math.floorMod(page.getRotation(),360);
            for(int a=0;a<2;a++)for(int b=0;b<2;b++){
                float px=x+a*ax*w-b*ay*h, py=y+a*ay*w+b*ax*h;
                float tx=px,ty=height-py;
                if(rotation==90){tx=py;ty=px;}
                else if(rotation==180){tx=width-px;ty=py;}
                else if(rotation==270){tx=height-py;ty=width-px;}
                result.left=Math.min(result.left,tx);result.right=Math.max(result.right,tx);
                result.top=Math.min(result.top,ty);result.bottom=Math.max(result.bottom,ty);
            }
            return result;
        }
        private void separator(String value) { text.append(value); for (int i = 0; i < value.length(); i++) boxes.add(new RectF()); }
        @Override protected void writeString(String value, List<TextPosition> positions) {
            for (TextPosition position : positions) {
                String unicode = position.getUnicode();
                if (unicode == null) continue;
                text.append(unicode);
                RectF box=geometry(position);
                for (int i = 0; i < unicode.length(); i++) boxes.add(new RectF(box));
            }
        }
        @Override protected void writeWordSeparator() { separator(" "); }
        @Override protected void writeLineSeparator() { separator("\n"); }
        @Override protected void writeParagraphSeparator() { separator("\n"); }
    }
}
