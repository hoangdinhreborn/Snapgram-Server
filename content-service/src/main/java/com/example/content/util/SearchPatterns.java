package com.example.content.util;

import java.util.Locale;

public final class SearchPatterns {

    private SearchPatterns() {}

    public static String escapeLike(String value) {
        return value.toLowerCase(Locale.ROOT)
                .replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
