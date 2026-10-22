package com.xlib.txtreader;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/** Fixed-origin, non-overlapping, resumable search. The provider owns source coordinates. */
final class DocumentSearch {
    interface Source {
        int units();
        String text(int unit) throws Exception;
        DocumentLocator locator(int unit, int offset) throws Exception;
    }
    static final class Hit {
        final DocumentLocator locator;
        final String snippet;
        final int start,end;
        Hit(DocumentLocator locator, String snippet, int start, int end) { this.locator = locator; this.snippet = snippet; this.start=start; this.end=end; }
    }
    private volatile boolean cancelled;
    void cancel(){cancelled=true;}
    final String query;
    final int originUnit, originOffset;
    int unit, offset;
    boolean wrapped, needsWrap, complete;
    DocumentSearch(String input, int originUnit, int originOffset) {
        query = SearchTextRules.normalize(input);
        int count = SearchTextRules.characterCount(query);
        if (count < 2 || count > 32) throw new IllegalArgumentException("请输入 2–32 个字符");
        this.originUnit = unit = originUnit; this.originOffset = offset = originOffset;
    }
    boolean wrap() {
        if (!needsWrap) return false;
        needsWrap = false; wrapped = true; unit = offset = 0; return true;
    }
    List<Hit> next(Source source) throws Exception {
        List<Hit> result = new ArrayList<>();
        if (complete || needsWrap) return result;
        while (unit < source.units()) {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (wrapped && unit > originUnit) { complete = true; return result; }
            String text = source.text(unit);
            int boundary = wrapped && unit == originUnit ? Math.min(originOffset, text.length()) : text.length();
            Matcher matcher = SearchTextRules.pattern(query).matcher(text);
            matcher.region(Math.min(offset, boundary), boundary);
            while (matcher.find()) {
                int start = matcher.start(), end = matcher.end();
                result.add(new Hit(source.locator(unit, start), text.substring(ReaderTextSelection.boundary(text,Math.max(0,start-30)), ReaderTextSelection.nextBoundary(text,Math.min(text.length(),end+30))),start,end));
                offset = end;
                if (result.size() == 200) return result;
            }
            if (wrapped && unit == originUnit) { complete = true; return result; }
            unit++; offset = 0;
        }
        if (wrapped || (originUnit == 0 && originOffset == 0)) complete = true;
        else needsWrap = true;
        return result;
    }
}
