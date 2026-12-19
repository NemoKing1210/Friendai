package dev.friendai.agent.turn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells whether a line repeats something the companion just said, even when the words differ.
 *
 * <p>Lexical, not semantic: it compares content words after dropping filler and stripping inflections, so
 * "I'm giving you three cutlets, I'll keep three" and "Here, three cutlets are yours" count as one
 * statement while a line about fuel running out does not. Background turns use it to stay quiet instead of
 * announcing the same result twice, which is why it errs on the side of short replies: a repeated line is
 * worth less than a missed confirmation.
 */
final class SpeechRepeat {
    /** Below two shared words, a match is coincidence rather than a repeat. */
    private static final int MIN_SHARED_WORDS = 2;
    /** Stripping shorter words leaves fragments that collide by accident. */
    private static final int MIN_STEM_LENGTH = 3;

    /**
     * Number words in the languages the companion speaks, mapped to a canonical token so "three cutlets",
     * "3 cutlets" and "три котлеты" compare their count instead of an ordinary stem. Tens and the common
     * small counts cover ordinary item counts; an unmapped compound is simply not collapsed.
     */
    private static final Map<String, String> NUMBER_WORDS = Map.ofEntries(
            Map.entry("zero", "#0"),
            Map.entry("one", "#1"),
            Map.entry("two", "#2"),
            Map.entry("three", "#3"),
            Map.entry("four", "#4"),
            Map.entry("five", "#5"),
            Map.entry("six", "#6"),
            Map.entry("seven", "#7"),
            Map.entry("eight", "#8"),
            Map.entry("nine", "#9"),
            Map.entry("ten", "#10"),
            Map.entry("eleven", "#11"),
            Map.entry("twelve", "#12"),
            Map.entry("thirteen", "#13"),
            Map.entry("fourteen", "#14"),
            Map.entry("fifteen", "#15"),
            Map.entry("sixteen", "#16"),
            Map.entry("seventeen", "#17"),
            Map.entry("eighteen", "#18"),
            Map.entry("nineteen", "#19"),
            Map.entry("twenty", "#20"),
            Map.entry("thirty", "#30"),
            Map.entry("forty", "#40"),
            Map.entry("fifty", "#50"),
            Map.entry("sixty", "#60"),
            Map.entry("seventy", "#70"),
            Map.entry("eighty", "#80"),
            Map.entry("ninety", "#90"),
            Map.entry("ноль", "#0"),
            Map.entry("один", "#1"),
            Map.entry("одна", "#1"),
            Map.entry("одно", "#1"),
            Map.entry("два", "#2"),
            Map.entry("две", "#2"),
            Map.entry("три", "#3"),
            Map.entry("четыре", "#4"),
            Map.entry("пять", "#5"),
            Map.entry("шесть", "#6"),
            Map.entry("семь", "#7"),
            Map.entry("восемь", "#8"),
            Map.entry("девять", "#9"),
            Map.entry("десять", "#10"),
            Map.entry("одиннадцать", "#11"),
            Map.entry("двенадцать", "#12"),
            Map.entry("тринадцать", "#13"),
            Map.entry("четырнадцать", "#14"),
            Map.entry("пятнадцать", "#15"),
            Map.entry("шестнадцать", "#16"),
            Map.entry("семнадцать", "#17"),
            Map.entry("восемнадцать", "#18"),
            Map.entry("девятнадцать", "#19"),
            Map.entry("двадцать", "#20"),
            Map.entry("тридцать", "#30"),
            Map.entry("сорок", "#40"),
            Map.entry("пятьдесят", "#50"),
            Map.entry("шестьдесят", "#60"),
            Map.entry("семьдесят", "#70"),
            Map.entry("восемьдесят", "#80"),
            Map.entry("девяносто", "#90"),
            Map.entry("сто", "#100"));

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    /** "Not found" and "found" are different statements, whatever else they share. */
    private static final Pattern NEGATION =
            Pattern.compile("(?iu)(?<![\\p{L}])(?:not|no|never|none|nobody|nothing|don'?t|doesn'?t|didn'?t|isn'?t"
                    + "|aren'?t|wasn'?t|won'?t|can'?t|cannot"
                    + "|не|ни|нет|никогда|ничего|никто|нельзя)(?![\\p{L}])");

    /** Words that carry no information on their own. Negations stay out: "not done" is not "done". */
    private static final Set<String> FILLER = Set.copyOf(List.of(
            // English
            "the",
            "a",
            "an",
            "and",
            "or",
            "but",
            "if",
            "then",
            "than",
            "is",
            "are",
            "was",
            "were",
            "be",
            "been",
            "being",
            "am",
            "i",
            "you",
            "he",
            "she",
            "it",
            "we",
            "they",
            "me",
            "my",
            "your",
            "our",
            "their",
            "us",
            "them",
            "his",
            "her",
            "its",
            "to",
            "of",
            "in",
            "on",
            "at",
            "for",
            "with",
            "from",
            "by",
            "as",
            "that",
            "this",
            "these",
            "those",
            "do",
            "does",
            "did",
            "will",
            "would",
            "can",
            "could",
            "should",
            "shall",
            "may",
            "might",
            "must",
            "have",
            "has",
            "had",
            "just",
            "now",
            "so",
            "also",
            "too",
            "up",
            "out",
            "about",
            "here",
            "there",
            "very",
            "all",
            "any",
            "some",
            "ok",
            "okay",
            "yeah",
            "well",
            "still",
            "already",
            "yet",
            "please",
            "let",
            "lets",
            "one",
            // Russian
            "и",
            "а",
            "но",
            "или",
            "я",
            "ты",
            "он",
            "она",
            "оно",
            "мы",
            "вы",
            "они",
            "меня",
            "мне",
            "тебя",
            "тебе",
            "его",
            "ему",
            "ей",
            "нас",
            "нам",
            "вас",
            "вам",
            "их",
            "им",
            "себя",
            "себе",
            "мой",
            "моя",
            "мое",
            "мои",
            "твой",
            "твоя",
            "твое",
            "твои",
            "свой",
            "своя",
            "свое",
            "свои",
            "наш",
            "наша",
            "наши",
            "ваш",
            "ваша",
            "ваши",
            "это",
            "этот",
            "эта",
            "эти",
            "то",
            "тот",
            "та",
            "те",
            "так",
            "как",
            "что",
            "чтобы",
            "же",
            "ли",
            "бы",
            "уже",
            "еще",
            "сейчас",
            "тут",
            "там",
            "вот",
            "только",
            "очень",
            "все",
            "весь",
            "вся",
            "есть",
            "был",
            "была",
            "было",
            "были",
            "будет",
            "буду",
            "будут",
            "в",
            "во",
            "на",
            "с",
            "со",
            "к",
            "ко",
            "о",
            "об",
            "обо",
            "от",
            "ото",
            "до",
            "по",
            "за",
            "из",
            "изо",
            "для",
            "при",
            "про",
            "без",
            "через",
            "над",
            "под",
            "между",
            "если",
            "потом",
            "да",
            "нет"));

    /** Endings worth stripping, longest first so "жареные" loses "ые" and not "е". */
    private static final List<String> ENDINGS = List.of(
            "tion", "иями", "ями", "ами", "ыми", "ого", "его", "ому", "ему", "ing", "ах", "ях", "ам", "ям", "ов", "ев",
            "ий", "ый", "ая", "ое", "ые", "ие", "ую", "юю", "ой", "ей", "ом", "ем", "ых", "их", "es", "ed", "ly");

    private SpeechRepeat() {}

    /** True when {@code candidate} says the same as any of the {@code earlier} lines. */
    static boolean repeatsAny(String candidate, List<String> earlier) {
        if (candidate == null || earlier == null || earlier.isEmpty()) {
            return false;
        }
        for (String line : earlier) {
            if (repeats(candidate, line)) {
                return true;
            }
        }
        return false;
    }

    /** True when the two lines carry the same statement, whatever their wording. */
    static boolean repeats(String candidate, String earlier) {
        if (candidate == null || earlier == null) {
            return false;
        }
        List<String> nowTokens = tokens(candidate);
        List<String> beforeTokens = tokens(earlier);
        String nowFlat = String.join(" ", nowTokens);
        if (!nowFlat.isEmpty() && nowFlat.equals(String.join(" ", beforeTokens))) {
            return true;
        }
        if (negated(candidate) != negated(earlier)) {
            return false;
        }
        Set<String> now = words(nowTokens);
        Set<String> before = words(beforeTokens);
        if (now.isEmpty() || before.isEmpty()) {
            return false;
        }
        // A different count is new information even when every other word matches: "12 stone" is not "64 stone".
        if (!numbers(now).equals(numbers(before))) {
            return false;
        }
        // A number counts the object right after it: "three cutlets" is not "three apples".
        Map<String, Set<String>> nowCounted = countedObjects(nowTokens);
        Map<String, Set<String>> beforeCounted = countedObjects(beforeTokens);
        boolean countedObjectMatch = false;
        for (Map.Entry<String, Set<String>> entry : nowCounted.entrySet()) {
            Set<String> earlierObjects = beforeCounted.get(entry.getKey());
            if (earlierObjects == null
                    || earlierObjects.isEmpty()
                    || entry.getValue().isEmpty()) {
                continue;
            }
            boolean sharedObject = false;
            for (String object : entry.getValue()) {
                if (earlierObjects.contains(object)) {
                    sharedObject = true;
                    break;
                }
            }
            if (!sharedObject) {
                return false;
            }
            countedObjectMatch = true;
        }
        int shared = 0;
        for (String word : now) {
            if (before.contains(word)) {
                shared++;
            }
        }
        if (shared < MIN_SHARED_WORDS) {
            // A one-word line ("Done.") is only a repeat of the same one word.
            return now.size() == 1 && shared == 1;
        }
        if (shared == now.size()) {
            // Every content word of the candidate (and its numbers) is in the earlier line.
            return true;
        }
        // A restatement covers at least half of the candidate's content. It may be shorter than the earlier
        // line (leaving substantial earlier content out), or the same size when the shared count and the
        // object it counts confirm the same result; an equal-size substitution is new information.
        return 2 * shared >= now.size()
                && (2 * shared <= before.size() || (now.size() == before.size() && countedObjectMatch));
    }

    /** True when the line says something is not the case. */
    private static boolean negated(String text) {
        return NEGATION.matcher(text).find();
    }

    /** The content words of a line, lowercased and stemmed; number words and digits become canonical tokens. */
    private static Set<String> words(List<String> tokens) {
        Set<String> words = new LinkedHashSet<>();
        for (String token : tokens) {
            String number = canonicalNumber(token);
            if (number != null) {
                words.add(number);
                continue;
            }
            if (!isContentToken(token)) {
                continue;
            }
            words.add(stem(token));
        }
        return words;
    }

    private static boolean isContentToken(String token) {
        return !FILLER.contains(token) && (token.length() != 1 || Character.isDigit(token.charAt(0)));
    }

    /**
     * For each number in the line, the next up to two content words it counts, for example the object in
     * "three fried cutlets" or "12 stone". The second word lets a modifier stand between a number and its object.
     */
    private static Map<String, Set<String>> countedObjects(List<String> tokens) {
        Map<String, Set<String>> counted = new LinkedHashMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            String number = canonicalNumber(tokens.get(i));
            if (number == null) {
                continue;
            }
            Set<String> objects = counted.computeIfAbsent(number, ignored -> new LinkedHashSet<>());
            int collected = 0;
            for (int j = i + 1; j < tokens.size() && collected < 2; j++) {
                String token = tokens.get(j);
                if (canonicalNumber(token) != null) {
                    break;
                }
                if (!isContentToken(token)) {
                    continue;
                }
                objects.add(stem(token));
                collected++;
            }
        }
        return counted;
    }

    /** The canonical "#n" token for a digit run or a mapped number word, or null for any other token. */
    private static String canonicalNumber(String token) {
        if (!token.isEmpty()) {
            boolean digits = true;
            for (int i = 0; i < token.length(); i++) {
                char c = token.charAt(i);
                if (c < '0' || c > '9') {
                    digits = false;
                    break;
                }
            }
            if (digits) {
                int start = 0;
                while (start < token.length() - 1 && token.charAt(start) == '0') {
                    start++;
                }
                return "#" + token.substring(start);
            }
        }
        return NUMBER_WORDS.get(token);
    }

    private static Set<String> numbers(Set<String> words) {
        Set<String> numbers = new LinkedHashSet<>();
        for (String word : words) {
            if (!word.isEmpty() && word.charAt(0) == '#') {
                numbers.add(word);
            }
        }
        return numbers;
    }

    private static List<String> tokens(String text) {
        List<String> tokens = new ArrayList<>();
        Matcher matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private static String stem(String word) {
        if (word.length() <= MIN_STEM_LENGTH) {
            return word;
        }
        for (String ending : ENDINGS) {
            if (word.endsWith(ending) && word.length() - ending.length() >= MIN_STEM_LENGTH) {
                return word.substring(0, word.length() - ending.length());
            }
        }
        int end = word.length();
        while (end > MIN_STEM_LENGTH && isWeakTail(word.charAt(end - 1))) {
            end--;
        }
        return word.substring(0, end);
    }

    /** Vowels, soft signs and the plural "s" inflect words without changing their meaning. */
    private static boolean isWeakTail(char c) {
        return "аеёиоуыэюяйьъaeiouys".indexOf(Character.toLowerCase(c)) >= 0;
    }
}
