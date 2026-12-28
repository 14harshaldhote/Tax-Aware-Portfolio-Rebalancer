package com.taxaware.rebalancer.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every number in a written answer must come from the data it was given. A number in the answer
 * counts as found when some number in the data, shown the way people write it (as is, as a
 * percentage, in thousands or millions, without its sign), rounds to it. Anything else is
 * reported, and the caller shows the template instead of the answer.
 *
 * <p>Small whole numbers (0 to 10) and years are not checked: "two trades" and "in 2026" are words,
 * not figures someone could act on.
 */
public final class NumberCheck {

    private static final Pattern NUMBER = Pattern.compile("(?<![A-Za-z0-9_.])-?\\$?(\\d{1,3}(,\\d{3})+|\\d+)(\\.\\d+)?");

    private final Set<Double> known = new HashSet<>();

    public NumberCheck add(JsonNode data) {
        if (data == null) {
            return this;
        }
        if (data.isNumber()) {
            known.add(data.asDouble());
        } else if (data.isTextual()) {
            addText(data.asText());
        } else {
            data.elements().forEachRemaining(this::add);
        }
        return this;
    }

    /** Numbers written in text the model was given (the question, a ticker list) count as known too. */
    public NumberCheck addText(String text) {
        for (Found f : find(text)) {
            known.add(f.value());
        }
        return this;
    }

    /** The numbers in {@code answer} that are not in the data, in order of appearance. */
    public List<String> unknown(String answer) {
        Set<String> out = new LinkedHashSet<>();
        for (Found f : find(answer)) {
            double v = Math.abs(f.value());
            if ((v <= 10 && v == Math.rint(v)) || (v >= 1900 && v <= 2100 && v == Math.rint(v) && f.decimals() == 0)) {
                continue;
            }
            if (!matches(f)) {
                out.add(f.text());
            }
        }
        return new ArrayList<>(out);
    }

    private boolean matches(Found f) {
        double step = Math.pow(10, -f.decimals());
        double target = Math.abs(f.value());
        for (double d : known) {
            double a = Math.abs(d);
            for (double shown : new double[] {a, a * 100, a / 1_000, a / 1_000_000, a / 1_000_000_000, a * 10_000}) {
                if (Math.abs(shown - target) <= step / 2 + 1e-9) {
                    return true;
                }
            }
        }
        return false;
    }

    record Found(String text, double value, int decimals) {
    }

    static List<Found> find(String text) {
        List<Found> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            String raw = m.group();
            String digits = raw.replace("$", "").replace(",", "");
            int dot = digits.indexOf('.');
            int decimals = dot < 0 ? 0 : digits.length() - dot - 1;
            out.add(new Found(raw.replace("-", ""), new BigDecimal(digits).doubleValue(), decimals));
        }
        return out;
    }
}
