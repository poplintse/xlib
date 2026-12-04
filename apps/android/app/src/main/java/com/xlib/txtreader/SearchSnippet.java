package com.xlib.txtreader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A result preview and the source range it covers for subsequent matches. */
final class SearchSnippet {
    static final int CONTEXT_CHARS = 20;

    final String text;
    final int firstMatch;
    final int matchedThrough;

    private SearchSnippet(String text, int firstMatch, int matchedThrough) {
        this.text = text;
        this.firstMatch = firstMatch;
        this.matchedThrough = matchedThrough;
    }

    static SearchSnippet around(String text, Pattern pattern, int start, int end,
                                int lowerBound, int upperBound) {
        int left = Math.max(lowerBound, ReaderTextSelection.boundary(text, start - CONTEXT_CHARS));
        int right = Math.min(upperBound,
                ReaderTextSelection.boundary(text, end + Math.min(CONTEXT_CHARS, text.length() - end)));
        right = Math.max(end, right);
        Matcher nearby = pattern.matcher(text).region(end, right);
        int matchedThrough = end;
        while (nearby.find()) matchedThrough = nearby.end();
        return new SearchSnippet(text.substring(left, right), start - left, matchedThrough);
    }
}
