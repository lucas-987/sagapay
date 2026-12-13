package dev.treyer.sagapay.buildrules.naming;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** The words a Java name is made of: an abbreviation counts as one word. */
final class Words {

    private static final Pattern WORD = Pattern.compile("[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\\d+");

    private Words() {}

    static List<String> split(String name) {
        return WORD.matcher(name).results().map(MatchResult::group).toList();
    }
}
