package com.f300.aiptt.piperstream.probe;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Harness-only Java port of the compact production PiperEnglishFrontend tokenizer.
 * It lets the isolated prototype APK exercise the same lexicon/token tables without
 * modifying or embedding the production app. The native JNI boundary accepts IDs.
 */
public final class FrontendTokens {
    private final Map<String, Integer> vocabulary = new HashMap<>();
    private final Map<String, String> lexicon = new HashMap<>();

    public FrontendTokens(File tokensFile, File lexiconFile) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(tokensFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) continue;
                int split = line.lastIndexOf(' ');
                vocabulary.put(line.substring(0, split), Integer.parseInt(line.substring(split + 1)));
            }
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(lexiconFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int separator = line.indexOf('\t');
                if (separator > 0 && separator < line.length() - 1) {
                    lexicon.put(line.substring(0, separator), line.substring(separator + 1));
                }
            }
        }
    }

    public List<String> tokenize(String text) {
        final List<String> result = new ArrayList<>();
        final StringBuilder word = new StringBuilder();
        for (char character : text.trim().toCharArray()) {
            if (Character.isLetterOrDigit(character) || character == '\'' || character == '-') {
                word.append(character);
            } else {
                flushWord(word, result);
                final String token = String.valueOf(character);
                if (vocabulary.containsKey(token)) result.add(token);
            }
        }
        flushWord(word, result);
        while (!result.isEmpty() && " ".equals(result.get(result.size() - 1))) result.remove(result.size() - 1);
        return result;
    }

    public int[] toPhonemeIds(List<String> tokens) {
        final List<Integer> ids = new ArrayList<>();
        ids.add(vocabulary.get("^"));
        ids.add(vocabulary.get("_"));
        for (String token : tokens) {
            Integer id = vocabulary.get(token);
            if (id == null) throw new IllegalArgumentException("token missing from vocabulary: " + token);
            ids.add(id);
            ids.add(vocabulary.get("_"));
        }
        ids.add(vocabulary.get("$"));
        int[] result = new int[ids.size()];
        for (int i = 0; i < result.length; i++) result[i] = ids.get(i);
        return result;
    }

    private void flushWord(StringBuilder word, List<String> result) {
        if (word.length() == 0) return;
        if (!result.isEmpty() && !" ".equals(result.get(result.size() - 1))) result.add(" ");
        appendWord(word.toString().toLowerCase(Locale.US), result, 0);
        word.setLength(0);
    }

    private void appendWord(String word, List<String> out, int depth) {
        if (word.isEmpty() || depth > 4) return;
        final String phones = lexicon.get(word);
        if (phones != null) {
            for (int i = 0; i < phones.length(); i++) out.add(String.valueOf(phones.charAt(i)));
            return;
        }
        if (word.contains("-")) {
            final String[] parts = word.split("-");
            int emitted = 0;
            for (String part : parts) {
                if (part.isEmpty()) continue;
                if (emitted++ > 0) out.add(" ");
                appendWord(part, out, depth + 1);
            }
            return;
        }
        final StringBuilder letters = new StringBuilder();
        final StringBuilder digits = new StringBuilder();
        for (char c : word.toCharArray()) {
            if (c >= 'a' && c <= 'z') letters.append(c);
            if (c >= '0' && c <= '9') digits.append(c);
        }
        if (digits.length() > 0) {
            for (int i = 0; i < letters.length(); i++) appendWord(String.valueOf(letters.charAt(i)), out, depth + 1);
            try {
                appendWord(numberToWords(Long.parseLong(digits.toString())), out, depth + 1);
            } catch (NumberFormatException overflow) {
                for (int i = 0; i < digits.length(); i++) appendWord(String.valueOf(digits.charAt(i)), out, depth + 1);
            }
        } else {
            for (int i = 0; i < letters.length(); i++) appendWord(String.valueOf(letters.charAt(i)), out, depth + 1);
        }
    }

    private static String numberToWords(long value) {
        if (value == 0L) return "zero";
        final String[] ones = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
                "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
        final String[] tens = {"", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"};
        final long[] scales = {1_000_000_000L, 1_000_000L, 1_000L};
        final String[] names = {"billion", "million", "thousand"};
        final List<String> parts = new ArrayList<>();
        long remaining = value;
        for (int i = 0; i < scales.length; i++) {
            if (remaining >= scales[i]) {
                parts.add(underThousand((int) (remaining / scales[i]), ones, tens) + " " + names[i]);
                remaining %= scales[i];
            }
        }
        if (remaining > 0) parts.add(underThousand((int) remaining, ones, tens));
        final StringBuilder joined = new StringBuilder();
        for (String part : parts) {
            if (joined.length() > 0) joined.append(' ');
            joined.append(part);
        }
        return joined.toString();
    }

    private static String underThousand(int n, String[] ones, String[] tens) {
        if (n < 20) return ones[n];
        if (n < 100) return tens[n / 10] + (n % 10 != 0 ? " " + ones[n % 10] : "");
        return ones[n / 100] + " hundred" + (n % 100 != 0 ? " " + underThousand(n % 100, ones, tens) : "");
    }
}
