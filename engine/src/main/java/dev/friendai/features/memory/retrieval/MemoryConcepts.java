package dev.friendai.features.memory.retrieval;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Bounded, language-independent concept expansion for memory retrieval across common paraphrases. */
final class MemoryConcepts {
    private static final Map<String, String> CONCEPTS = new HashMap<>();

    static {
        add(
                "food",
                "food",
                "foods",
                "meal",
                "meals",
                "eat",
                "eating",
                "edible",
                "provisions",
                "bread",
                "loaf",
                "еда",
                "еду",
                "еды",
                "еде",
                "едой",
                "пища",
                "пищу",
                "пищей",
                "провиант",
                "хлеб",
                "ежа",
                "ежу",
                "еды",
                "їжа",
                "їжу",
                "харчі",
                " Essen",
                "Nahrung",
                "Lebensmittel",
                "comida",
                "alimento",
                "nourriture",
                "manger",
                "comida",
                "alimento",
                "食物",
                "食品");
        add(
                "container",
                "chest",
                "chests",
                "box",
                "boxes",
                "container",
                "containers",
                "storage",
                "store",
                "storeroom",
                "pantry",
                "crate",
                "barrel",
                "сундук",
                "сундуке",
                "сундука",
                "сундуки",
                "сундуков",
                "хранилище",
                "хранилища",
                "хранилище",
                "хранилищ",
                "склад",
                "складе",
                "кладовка",
                "кладовке",
                "ящик",
                "ящике",
                "шкаф",
                "шкафу",
                "контейнер",
                "скриня",
                "скрині",
                "сховище",
                "kiste",
                "truhe",
                "behälter",
                "lager",
                "cofre",
                "caja",
                "contenedor",
                "almacenamiento",
                "coffre",
                "stockage",
                "baú",
                "caixa",
                "armazenamento",
                "箱子",
                "容器",
                "存储");
        add(
                "place",
                "place",
                "places",
                "location",
                "locations",
                "spot",
                "area",
                "место",
                "месте",
                "места",
                "мест",
                "локация",
                "локации",
                "точка",
                "точке",
                "зона",
                "зоне",
                "місце",
                "ort",
                "platz",
                "lugar",
                "sitio",
                "endroit",
                "lieu",
                "local",
                "地方",
                "位置");
        add(
                "home", "home", "house", "hut", "shelter", "дом", "дома", "доме", "хижина", "хижине", "убежище",
                "убежище", "дім", "хата", "haus", "zuhause", "basis", "casa", "maison", "дім", "家");
        add(
                "wood",
                "wood",
                "log",
                "logs",
                "tree",
                "trees",
                "timber",
                "дерево",
                "дерева",
                "деревья",
                "бревно",
                "бревна",
                "брёвна",
                "древесина",
                "лес",
                "деревья",
                "holz",
                "stamm",
                "madera",
                "tronco",
                "bois",
                "madeira",
                "木材",
                "木头",
                "原木");
        add(
                "light",
                "torch",
                "torches",
                "light",
                "lamp",
                "факел",
                "факелы",
                "свет",
                "лампа",
                "світло",
                "fackel",
                "licht",
                "antorcha",
                "luz",
                "torche",
                "tocha",
                "火把",
                "光");
        add(
                "seeds", "seed", "seeds", "wheat", "crop", "crops", "семена", "семян", "пшеница", "пшеницу", "урожай",
                "насіння", "пшениця", "samen", "saatgut", "weizen", "semilla", "trigo", "graine", "blé", "semente",
                "种子", "小麦");
    }

    private MemoryConcepts() {}

    private static void add(String concept, String... words) {
        for (String word : words) {
            if (word == null || word.isBlank()) continue;
            String lower = word.toLowerCase(java.util.Locale.ROOT);
            CONCEPTS.putIfAbsent(lower, concept);
            CONCEPTS.putIfAbsent(TokenNorm.fold(lower), concept);
        }
    }

    /** Canonical concept token for a raw or folded token, or empty when the token has no bounded synonym entry. */
    static String conceptFor(String token) {
        if (token == null || token.isBlank()) return "";
        return CONCEPTS.getOrDefault(token, "");
    }

    static List<String> names() {
        return List.copyOf(new java.util.LinkedHashSet<>(CONCEPTS.values()));
    }
}
