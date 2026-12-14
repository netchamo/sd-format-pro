package com.netchamo.sdformat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes mixed Hebrew / English text read correctly: every Latin run (words, numbers, model names such
 * as "X-LIVE" or "32KB") is wrapped in a left-to-right isolate, so it never drags neighbouring
 * punctuation or Hebrew words out of place in a right-to-left line.
 */
final class Bidi {
    private Bidi() {}

    private static final Pattern RUN = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9\\-./:+_%()]*(?:[ ][A-Za-z0-9][A-Za-z0-9\\-./:+_%()]*)*");
    private static final String TRAIL = ".,:;()- ";

    static String fix(CharSequence in) {
        if (in == null) return "";
        String s = in.toString();
        Matcher m = RUN.matcher(s);
        StringBuilder out = new StringBuilder(s.length() + 16);
        int last = 0;
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            while (end > start + 1 && TRAIL.indexOf(s.charAt(end - 1)) >= 0) end--;
            // keep "(" ... ")" balanced inside the run
            String run = s.substring(start, end);
            if (count(run, '(') != count(run, ')')) {
                int cut = run.indexOf(count(run, '(') > count(run, ')') ? '(' : ')');
                if (cut > 0) {
                    end = start + cut;
                    while (end > start + 1 && TRAIL.indexOf(s.charAt(end - 1)) >= 0) end--;
                }
            }
            out.append(s, last, start).append('⁦').append(s, start, end).append('⁩');
            last = end;
        }
        out.append(s, last, s.length());
        return out.toString();
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }
}
