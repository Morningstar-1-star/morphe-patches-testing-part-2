/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.playlisttags;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Fast, token-indexed hierarchical categorizer for Watch Later / playlist videos (5,000+ items in ~30ms)
 * and channel-level majority category inference.
 * <p>
 * Organizes granular categories into expandable parent groups (e.g. {@code Trailers -> Game Trailers /
 * Movie & TV Trailers / Anime Trailers / Tech Reveals}, {@code Gaming -> Games / Gameplay / Mobile Gaming /
 * Game Trailers}) so large playlists stay clean and easy to browse.
 * <p>
 * Pure Java (no Android framework dependencies) so it can be unit tested directly on the JVM.
 */
public final class PlaylistCategorizer {

    public static final String CATEGORY_ALL = "All";
    public static final String CATEGORY_OTHER = "Other";
    public static final String GROUP_PREFIX = "group:";
    public static final String GROUP_CUSTOM = "Custom Tags";

    public static final String LANG_ALL = "All";
    public static final String LANG_ENGLISH = "English";
    public static final String LANG_HINDI = "Hindi";
    public static final String LANG_OTHER = "Other";

    // Granular sub-categories
    public static final String CAT_GAME_TRAILERS = "Game Trailers";
    public static final String CAT_MOVIE_TRAILERS = "Movie & TV Trailers";
    public static final String CAT_TV_SERIES_TRAILERS = "TV Series Trailers";
    public static final String CAT_ANIME_TRAILERS = "Anime Trailers";
    public static final String CAT_TECH_REVEALS = "Tech Reveals";

    public static final String CAT_MOBILE_GAMES = "Mobile Gaming";
    public static final String CAT_GAMEPLAY = "Gameplay";
    public static final String CAT_WALKTHROUGHS = "Walkthroughs";
    public static final String CAT_GAME_REVIEWS = "Game Reviews";
    public static final String CAT_GAMES = "Games";

    public static final String CAT_PHONES_GADGETS = "Phones & Gadgets";
    public static final String CAT_OS_UI = "OS & UI Updates";
    public static final String CAT_AI_CODING = "AI & Coding";
    public static final String CAT_TECH = "Tech & Reviews";

    public static final String CAT_FUNNY = "Funny";
    public static final String CAT_REACTIONS = "Reactions";
    public static final String CAT_MOVIES = "Movies & TV";
    public static final String CAT_MOVIES_ACTION = "Action Movies";
    public static final String CAT_MOVIES_HORROR = "Horror & Mystery";
    public static final String CAT_MOVIES_SCIFI = "Sci-Fi & Fantasy";
    public static final String CAT_ANIME = "Anime";
    public static final String CAT_CARTOONS_COMICS = "Cartoons & Comics";
    public static final String CAT_MUSIC = "Music";

    public static final String CAT_GEOPOLITICS = "Geopolitics";
    public static final String CAT_POLITICS = "Politics";
    public static final String CAT_NEWS = "News";
    public static final String CAT_ECONOMY = "Economy & Finance";

    public static final String CAT_SCIENCE = "Science & Space";
    public static final String CAT_EDUCATION = "Education & Guides";
    public static final String CAT_DOCUMENTARY = "Documentaries & Essays";
    public static final String CAT_PODCASTS = "Podcasts & Interviews";

    public static final String CAT_LIFESTYLE = "Vlogs & Lifestyle";
    public static final String CAT_FOOD = "Food & Cooking";
    public static final String CAT_AUTO = "Auto & Vehicles";
    public static final String CAT_FITNESS = "Fitness & Health";
    public static final String CAT_SPORTS = "Sports";
    public static final String CAT_SHORTS = "Shorts Clips";
    public static final String CAT_UNAVAILABLE = "Unavailable";

    public static final class ParentGroup {
        public final String name;
        public final List<String> subCategories;

        ParentGroup(String name, List<String> subCategories) {
            this.name = name;
            this.subCategories = Collections.unmodifiableList(subCategories);
        }

        public String filterKey() {
            return GROUP_PREFIX + name;
        }
    }

    public static final List<ParentGroup> PARENT_GROUPS = Collections.unmodifiableList(Arrays.asList(
            new ParentGroup("Trailers", Arrays.asList(
                    CAT_MOVIE_TRAILERS, CAT_TV_SERIES_TRAILERS, CAT_GAME_TRAILERS,
                    CAT_ANIME_TRAILERS, CAT_TECH_REVEALS)),
            new ParentGroup("Movies", Arrays.asList(
                    CAT_MOVIES, CAT_MOVIES_ACTION, CAT_MOVIES_HORROR, CAT_MOVIES_SCIFI,
                    CAT_CARTOONS_COMICS, CAT_MOVIE_TRAILERS, CAT_TV_SERIES_TRAILERS)),
            new ParentGroup("Gaming", Arrays.asList(
                    CAT_GAMES, CAT_GAMEPLAY, CAT_WALKTHROUGHS, CAT_GAME_REVIEWS,
                    CAT_MOBILE_GAMES, CAT_GAME_TRAILERS)),
            new ParentGroup("Tech", Arrays.asList(
                    CAT_PHONES_GADGETS, CAT_OS_UI, CAT_AI_CODING, CAT_TECH, CAT_TECH_REVEALS)),
            new ParentGroup("Entertainment", Arrays.asList(
                    CAT_FUNNY, CAT_REACTIONS, CAT_MOVIES, CAT_ANIME,
                    CAT_ANIME_TRAILERS, CAT_CARTOONS_COMICS, CAT_MUSIC)),
            new ParentGroup("World & News", Arrays.asList(
                    CAT_GEOPOLITICS, CAT_POLITICS, CAT_NEWS, CAT_ECONOMY)),
            new ParentGroup("Knowledge", Arrays.asList(
                    CAT_SCIENCE, CAT_EDUCATION, CAT_DOCUMENTARY, CAT_PODCASTS)),
            new ParentGroup("Lifestyle & Auto", Arrays.asList(
                    CAT_LIFESTYLE, CAT_FOOD, CAT_AUTO, CAT_FITNESS)),
            new ParentGroup("Sports", Collections.singletonList(CAT_SPORTS)),
            new ParentGroup("Shorts & Status", Arrays.asList(CAT_SHORTS, CAT_UNAVAILABLE))
    ));

    public static final List<String> BUILTIN_CATEGORIES = Collections.unmodifiableList(Arrays.asList(
            CAT_GAME_TRAILERS,
            CAT_MOVIE_TRAILERS,
            CAT_TV_SERIES_TRAILERS,
            CAT_ANIME_TRAILERS,
            CAT_TECH_REVEALS,
            CAT_MOBILE_GAMES,
            CAT_GAMEPLAY,
            CAT_WALKTHROUGHS,
            CAT_GAME_REVIEWS,
            CAT_GAMES,
            CAT_PHONES_GADGETS,
            CAT_OS_UI,
            CAT_AI_CODING,
            CAT_TECH,
            CAT_FUNNY,
            CAT_REACTIONS,
            CAT_MOVIES,
            CAT_MOVIES_ACTION,
            CAT_MOVIES_HORROR,
            CAT_MOVIES_SCIFI,
            CAT_ANIME,
            CAT_CARTOONS_COMICS,
            CAT_MUSIC,
            CAT_GEOPOLITICS,
            CAT_POLITICS,
            CAT_NEWS,
            CAT_ECONOMY,
            CAT_SCIENCE,
            CAT_EDUCATION,
            CAT_DOCUMENTARY,
            CAT_PODCASTS,
            CAT_LIFESTYLE,
            CAT_FOOD,
            CAT_AUTO,
            CAT_FITNESS,
            CAT_SPORTS,
            CAT_SHORTS,
            CAT_UNAVAILABLE,
            CATEGORY_OTHER
    ));

    private static final class WeightedTerm {
        final String category;
        final int weight;
        final boolean inChannelBonus;

        WeightedTerm(String category, int weight, boolean inChannelBonus) {
            this.category = category;
            this.weight = weight;
            this.inChannelBonus = inChannelBonus;
        }
    }

    private static final Map<String, List<WeightedTerm>> UNIGRAM_INDEX = new HashMap<>();
    private static final Map<String, List<WeightedTerm>> NGRAM_INDEX = new HashMap<>();
    private static final Map<String, Integer> CATEGORY_ORDER = new HashMap<>();
    private static final Map<String, Set<String>> GROUP_CHILDREN_MAP = new HashMap<>();

    static {
        for (int i = 0; i < BUILTIN_CATEGORIES.size(); i++) {
            CATEGORY_ORDER.put(BUILTIN_CATEGORIES.get(i), i);
        }
        for (ParentGroup g : PARENT_GROUPS) {
            GROUP_CHILDREN_MAP.put(g.filterKey(), new LinkedHashSet<>(g.subCategories));
        }

        // Game Trailers (disambiguated cleanly against Movie/Anime/Tech reveals below)
        addTerms(CAT_GAME_TRAILERS, 4, false,
                "game trailer", "gameplay trailer", "reveal trailer", "launch trailer",
                "announcement trailer", "teaser trailer", "story trailer", "character trailer",
                "state of play", "summer game fest", "pc gaming show", "xbox games showcase",
                "nintendo direct", "the game awards", "world premiere", "cgi trailer",
                "cinematic trailer", "release date trailer");

        // Movie & TV Trailers
        addTerms(CAT_MOVIE_TRAILERS, 4, false,
                "movie trailer", "film trailer", "official trailer", "final trailer",
                "official teaser", "teaser poster", "theatrical trailer", "imax trailer");

        // TV Series Trailers
        addTerms(CAT_TV_SERIES_TRAILERS, 5, false,
                "tv series trailer", "series trailer", "web series trailer", "season trailer",
                "season 2 trailer", "season 3 trailer", "tv show trailer", "limited series trailer");

        // Anime Trailers
        addTerms(CAT_ANIME_TRAILERS, 5, false,
                "anime trailer", "anime pv", "teaser pv", "crunchyroll trailer");

        // Tech Reveals / Product Launches
        addTerms(CAT_TECH_REVEALS, 4, false,
                "first look", "hands on", "launch event", "keynote", "unpacked",
                "apple event", "google i o", "wwdc", "ces 2025", "ces 2026");

        // Mobile Gaming (Supercell, BGMI, Free Fire, CODM, Genshin mobile, etc.)
        addTerms(CAT_MOBILE_GAMES, 5, true,
                "clash of clans", "coc", "clash royale", "brawl stars", "supercell",
                "squad busters", "bgmi", "pubg mobile", "free fire", "cod mobile",
                "call of duty mobile", "mobile legends", "havoc gaming", "judo sloth",
                "ken", "oj gaming", "mobile gaming");

        // Gameplay, Walkthroughs & Game Reviews
        addTerms(CAT_GAMEPLAY, 5, true,
                "gameplay", "boss fight", "no damage", "full game", "all bosses", "all endings",
                "lets play", "let's play", "4k 60fps", "60fps gameplay", "ps5 gameplay",
                "pc gameplay", "stealth gameplay", "solo ranked", "full match",
                "no commentary", "gameplay walkthrough");
        addTerms(CAT_WALKTHROUGHS, 5, false,
                "walkthrough", "playthrough", "longplay", "speedrun", "100% walkthrough",
                "how to beat", "all collectibles", "all secrets", "mission guide", "boss guide");
        addTerms(CAT_GAME_REVIEWS, 5, true,
                "game review", "before you buy", "worth it", "ign review", "should you play",
                "review after 100 hours", "honest game review");
        addTerms(CAT_GAMEPLAY, 3, false,
                "mission", "boss", "bosses");

        // PC / Console / Indie Games
        addTerms(CAT_GAMES, 4, true,
                "game", "games", "gaming", "gamer", "esports", "playstation", "ps5", "ps4",
                "xbox", "nintendo", "switch", "switch 2", "steam", "indie game", "pc gaming",
                "gta", "gta 5", "gta 6", "gta vi", "valorant", "minecraft", "fortnite",
                "pubg", "cs2", "counter strike", "elden ring", "hollow knight", "silksong",
                "witcher", "cyberpunk", "red dead", "doom", "zelda", "mario", "sonic",
                "pokemon", "pokémon", "pokedex", "god of war", "call of duty", "warzone",
                "apex legends", "overwatch", "dota", "league of legends", "genshin",
                "wuthering waves", "palworld", "stardew", "terraria", "roblox", "arkham",
                "spider man game", "sekiro", "dark souls", "bloodborne", "baldurs gate",
                "subnautica", "factorio", "rimworld", "skyrim", "fallout", "resident evil",
                "silent hill", "ign", "gamespot", "gameranx", "digital foundry", "devlog",
                "patch notes", "tier list", "outdated features", "cut content", "speedruns",
                "rpg", "mmorpg", "fps", "soulslike", "roguelike", "mod", "mods", "modded");

        // Phones & Consumer Gadgets
        addTerms(CAT_PHONES_GADGETS, 4, true,
                "iphone", "samsung", "galaxy", "s25", "s26", "s24", "pixel", "oneplus",
                "oppo", "vivo", "realme", "xiaomi", "redmi", "poco", "nothing phone",
                "iqoo", "motorola", "ipad", "macbook", "laptop", "dell", "thinkpad",
                "asus", "rog", "lenovo", "hp spectre", "oled", "amoled", "ltpo",
                "thunderbolt", "rtx", "gpu", "cpu", "nvidia", "amd", "ryzen", "intel",
                "snapdragon", "dimensity", "exynos", "tensor", "camera test",
                "battery test", "durability test", "unboxing", "smartphone", "earbuds",
                "headphones", "smartwatch", "pro max", "ultra", "specs",
                "whatsapp", "instagram", "microsoft", "outage", "server down", "ठप", "डाउन", "टेक", "मोबाइल", "लैपटॉप",
                "mkbhd", "marques brownlee", "dave2d", "mrwhosetheboss", "trakin tech",
                "tech burner", "geekyranjit", "gyan therapy", "beebom", "jerryrigeverything");

        // OS, Software UI & Customizations
        addTerms(CAT_OS_UI, 4, true,
                "one ui", "oneui", "ios", "ipados", "macos", "android", "hyperos",
                "oxygenos", "coloros", "originos", "lineageos", "grapheneos",
                "windows 11", "windows 12", "linux", "ubuntu", "arch linux",
                "kde", "gnome", "kde plasma", "morphe", "revanced", "launcher",
                "widgets", "home screen", "lock screen", "customization");

        // AI & Coding
        addTerms(CAT_AI_CODING, 4, true,
                "ai", "artificial intelligence", "llm", "llms", "chatgpt", "openai",
                "anthropic", "claude", "gemini", "copilot", "cursor", "agentic",
                "machine learning", "deep learning", "neural", "coding", "programming",
                "software", "developer", "python", "java", "kotlin", "javascript",
                "typescript", "rust", "golang", "cpp", "c++", "react", "nextjs",
                "flutter", "docker", "kubernetes", "git", "github", "cybersecurity",
                "hacker", "pentesting", "homelab", "self hosted", "self-hosted",
                "fireship", "networkchuck", "theprimeagen", "3blue1brown", "karpathy");

        // General Tech & Benchmarks
        addTerms(CAT_TECH, 4, true,
                "tech", "technology", "benchmark", "benchmarks", "gadget", "gadgets",
                "linus tech tips", "ltt", "hardware", "networking", "router",
                "server", "nas", "ssd", "monitor", "120hz", "240hz", "4k", "8k",
                "overclock", "teardown", "repair", "right to repair");
        addTerms(CAT_TECH, 2, false, "review", "vs");

        // Funny / Comedy / Memes
        addTerms(CAT_FUNNY, 4, true,
                "funny", "comedy", "meme", "memes", "roast", "skit", "parody", "standup",
                "stand up", "stand-up", "blooper", "bloopers", "fails", "fail compilation",
                "try not to laugh", "prank", "pranks", "satire", "shitpost", "ylyl",
                "improv", "spoof", "comic", "hilarious", "laughing", "hasya", "masti",
                "carryminati", "samay raina", "zakir khan", "tanmay bhat", "biswa",
                "anubhav bassi", "abhishek upmanyu", "harsh gujral", "akash gupta",
                "key and peele", "snl", "latent", "indias got latent", "slayy point",
                "ashish chanchlani", "bhuvan bam", "harsh beniwal");

        // Movies, TV Serials & Drama
        addTerms(CAT_MOVIES, 4, true,
                "movie", "movies", "film", "cinema", "web series", "box office",
                "ramayana", "मूवी", "फिल्म", "बॉलीवुड", "ट्रेलर", "टीज़र",
                "ending explained", "movie recap", "netflix", "prime video",
                "hotstar", "jiohotstar", "hbo", "imdb", "bollywood", "hollywood",
                "tollywood", "mcu", "christopher nolan", "tarantino", "scorsese",
                "oscar", "screenrant", "honest trailers", "filmi indian", "bnftv",
                "comicverse", "pj explained", "mohitverse", "flik verse", "men of culture", "deleted scenes",
                "stranger things", "breaking bad", "game of thrones", "video essay",
                "full movie", "taarak mehta", "tmkoc", "ooltah chashmah", "jethalal",
                "gokuldham", "sunderlal", "bhide", "popatlal", "sony sab", "sab tv",
                "colors tv", "zee tv", "star plus", "kapil sharma", "cid", "crime patrol",
                "webseries", "episode", "ep", "scene", "best scene", "comedy scene",
                "drama", "sitcom", "natak", "telefilm", "hindi dubbed", "south movie",
                "dubbed movie", "hd movie");
        addTerms(CAT_MOVIES, 3, false,
                "part 1", "part 2", "villains", "storyline", "climax", "plot");

        addTerms(CAT_MOVIES_ACTION, 5, true,
                "action movie", "action scene", "fight scene", "stunt breakdown",
                "john wick", "mission impossible", "fast and furious", "james bond",
                "marvel action", "martial arts movie", "superhero fight");

        addTerms(CAT_MOVIES_HORROR, 5, true,
                "horror", "horror villains", "horror movie", "horror story", "scary",
                "haunted", "ghost", "conjuring", "annabelle", "insidious", "exorcist",
                "true crime", "creepy", "paranormal", "supernatural", "slasher",
                "michael myers", "freddy krueger", "jason voorhees", "art the clown",
                "blade", "movie critics club", "resident evil village", "dimitrescu",
                "bhoot", "daravna", "mystery", "thriller");

        addTerms(CAT_MOVIES_SCIFI, 5, true,
                "sci-fi", "science fiction", "sci fi", "dune", "interstellar",
                "star wars", "star trek", "blade runner", "matrix", "cyberpunk lore",
                "multiverse", "time travel", "alien", "extraterrestrial", "fantasy movie");

        addTerms(CAT_REACTIONS, 5, true,
                "reaction", "reacts", "reacting", "first time watching", "watch along",
                "react to", "reactions", "blind reaction");

        // Anime & Manga
        addTerms(CAT_ANIME, 5, true,
                "anime", "manga", "manhwa", "otaku", "crunchyroll", "shonen", "seinen",
                "amv", "one piece", "naruto", "shippuden", "bleach", "jujutsu kaisen",
                "jjk", "demon slayer", "kimetsu", "attack on titan", "aot", "chainsaw man",
                "solo leveling", "dragon ball", "goku", "luffy", "frieren", "studio ghibli",
                "vinland saga", "dandadan", "sakamoto days", "isekai", "waifu",
                "opening", "ed", "arc explained");

        // Cartoons, Animated Shows & Comics
        addTerms(CAT_CARTOONS_COMICS, 4, true,
                "cartoon", "cartoons", "ben 10", "omnitrix", "omniverse", "ultimate alien",
                "alien force", "pixar", "disney", "dreamworks", "nickelodeon",
                "cartoon network", "animated", "animation", "comics", "comic", "marvel",
                "dc comics", "batman", "superman", "spiderman", "spider-man", "x-men",
                "justice league", "avengers", "invincible", "teen titans", "scooby",
                "phineas", "gravity falls", "avatar the last airbender", "shinchan",
                "doraemon", "tom and jerry", "looney tunes", "transformers", "lore",
                "explained", "iceberg");

        // Music
        addTerms(CAT_MUSIC, 4, true,
                "music", "song", "songs", "official music video", "music video", "official audio",
                "lyric video", "lyrics", "acoustic", "remix", "lofi", "lo-fi", "chill beats",
                "album", "concert", "live session", "soundtrack", "ost", "bgm", "synthwave",
                "playlist mix", "unplugged", "coke studio", "arijit singh", "ar rahman",
                "hip hop", "rap", "instrumental", "cover", "mashup");

        // Geopolitics
        addTerms(CAT_GEOPOLITICS, 5, true,
                "geopolitics", "geopolitical", "world affairs", "foreign policy", "diplomacy",
                "sanctions", "nato", "brics", "unsc", "indo pacific", "south china sea",
                "middle east", "taiwan strait", "russia ukraine", "israel iran", "israel gaza",
                "red sea", "strait of hormuz", "silk road", "belt and road", "g7", "g20",
                "quad", "border clash", "lac", "loc", "cia", "mossad", "pentagon",
                "palki sharma", "gravitas", "firstpost", "caspianreport", "reallifelore",
                "johnny harris", "wendover", "studyiq", "study iq", "prashant dhawan",
                "apni pathshala", "ankit awasthi", "ankit avasthi", "ankit bolt",
                "do tok", "kiran naz", "world order", "qamar cheema", "najam sethi",
                "trade deal", "historic trade", "eu india", "india canada", "trump modi",
                "भारत", "ट्रंप", "मोदी", "डील", "रूस", "चीन", "पाकिस्तान", "अमेरिका",
                "यूक्रेन", "इजरायल", "गाजा", "ईरान", "कनाडा", "जी20", "ब्रिक्स",
                "worldview", "khan sir", "career247");
        addTerms(CAT_GEOPOLITICS, 3, true,
                "geo", "ukraine", "russia", "china", "taiwan", "israel", "iran", "gaza",
                "modi", "trump", "putin", "xi jinping", "jaishankar", "canada",
                "military", "missile", "defense", "defence", "treaty", "sovereignty");

        // Politics
        addTerms(CAT_POLITICS, 5, true,
                "politics", "political", "election", "elections", "parliament", "lok sabha",
                "rajya sabha", "vidhan sabha", "bjp", "congress", "aap", "senate",
                "white house", "capitol", "prime minister", "president", "chief minister",
                "supreme court", "manifesto", "legislation", "referendum", "coalition",
                "opposition", "constituency", "dhruv rathee", "ravish kumar", "nitish rajput",
                "mohak mangal", "soch by mohak", "deshbhakt", "akash banerjee");
        addTerms(CAT_POLITICS, 3, false,
                "policy", "bill", "government", "minister", "voters", "debate",
                "campaign", "protest");

        // News & Current Affairs
        addTerms(CAT_NEWS, 4, true,
                "news", "breaking news", "breaking", "headlines", "bulletin", "journalist",
                "press conference", "live update", "current affairs", "special report",
                "bbc news", "reuters", "al jazeera", "wion", "ndtv", "aaj tak", "abp news",
                "the hindu", "indian express", "lallantop", "newslaundry", "dw news",
                "france 24", "cnn", "fox news", "sky news", "ground report", "investigates");
        addTerms(CAT_NEWS, 2, false,
                "report", "update", "briefing");

        // Economy & Finance
        addTerms(CAT_ECONOMY, 4, true,
                "finance", "economy", "economics", "stock market", "stocks", "nifty", "sensex",
                "crypto", "bitcoin", "ethereum", "investing", "investment", "mutual fund",
                "sip", "startup", "startups", "business", "gdp", "inflation", "rbi", "sebi",
                "federal reserve", "recession", "tariff", "tariffs", "budget", "billionaire",
                "finshots", "zero1", "akshat shrivastava", "pranjal kamra",
                "patrick boyle", "the plain bagel", "wall street", "valuation", "ipo");

        // Science & Space
        addTerms(CAT_SCIENCE, 4, true,
                "science", "physics", "quantum", "space", "nasa", "isro", "spacex",
                "starship", "rocket", "astronomy", "astrophysics", "black hole", "cosmology",
                "biology", "chemistry", "neuroscience", "genetics", "evolution", "math",
                "mathematics", "calculus", "veritasium", "kurzgesagt",
                "vsauce", "nilered", "mark rober", "smartereveryday", "minute physics",
                "pbsspacetime", "sabine hossenfelder", "antariksh tv", "gareeb scientist");

        // Documentaries & Long-Form Essays
        addTerms(CAT_DOCUMENTARY, 5, true,
                "documentary", "full documentary", "history of", "ancient history",
                "how cia", "untold story", "mini documentary", "deep dive", "iceberg explained",
                "investigation", "dark history", "biography", "historical");

        // Education & Deep Guides
        addTerms(CAT_EDUCATION, 3, true,
                "tutorial", "course", "full course", "crash course", "lecture", "roadmap",
                "how to", "beginners guide", "for beginners", "step by step",
                "philosophy", "psychology", "study", "masterclass", "guide", "breakdown",
                "top 10", "top 5", "explained", "lessons");

        // Lifestyle, Vlogs, Food, Auto, Fitness
        addTerms(CAT_LIFESTYLE, 4, false,
                "daily vlog", "day in my life", "travel vlog", "travel guide", "road trip",
                "solo travel", "packing", "house tour", "room tour", "apartment tour",
                "desk setup", "minimalist", "routine");
        addTerms(CAT_FOOD, 5, true,
                "recipe", "cooking", "street food", "biryani", "paneer", "kitchen",
                "chef", "mukbang", "restaurant", "baking", "food review", "dhaba",
                "tasting", "masala");
        addTerms(CAT_AUTO, 5, true,
                "car review", "supercar", "hypercar", "motorcycle", "bike review",
                "test drive", "top speed", "horsepower", "ev", "tesla", "porsche",
                "bmw", "mercedes", "lamborghini", "ferrari", "offroad", "mileage test");
        addTerms(CAT_FITNESS, 5, true,
                "workout", "gym", "muscle", "fat loss", "calisthenics", "cardio",
                "protein", "hypertrophy", "fitness", "abs workout", "mobility", "running");

        // Podcasts & Long-Form Interviews
        addTerms(CAT_PODCASTS, 4, true,
                "podcast", "podcasts", "interview", "roundtable", "joe rogan", "lex fridman",
                "nikhil kamath", "raj shamani", "ranveer allahbadia", "trs", "wtf is",
                "unfiltered", "q&a", "ask me anything", "full episode");

        // Sports
        addTerms(CAT_SPORTS, 4, true,
                "cricket", "ipl", "test match", "t20", "odi", "bcci", "icc", "virat kohli",
                "rohit sharma", "dhoni", "bumrah", "football", "soccer", "premier league",
                "champions league", "la liga", "fifa", "messi", "ronaldo", "f1", "formula 1",
                "ufc", "mma", "nba", "basketball", "tennis", "match highlights", "highlights",
                "goals", "wicket", "innings", "sports", "badminton", "olympics");
    }

    private PlaylistCategorizer() {
    }

    private static void addTerms(String category, int weight, boolean channelBonus, String... phrases) {
        WeightedTerm entry = new WeightedTerm(category, weight, channelBonus);
        for (String phrase : phrases) {
            List<String> tokens = tokenizeAscii(phrase);
            if (tokens.isEmpty()) continue;
            if (tokens.size() == 1) {
                UNIGRAM_INDEX.computeIfAbsent(tokens.get(0), k -> new ArrayList<>(2)).add(entry);
            } else {
                String joined = String.join(" ", tokens);
                NGRAM_INDEX.computeIfAbsent(joined, k -> new ArrayList<>(2)).add(entry);
            }
        }
    }

    /**
     * Classifies a single playlist video based on title + channel name in O(tokens).
     */
    public static String categorizeVideo(String title, String channelName) {
        return categorizeVideo(title, channelName, 0L, "");
    }

    /**
     * Multi-signal classifier incorporating title, channel name, duration, and video metadata.
     * Assigns a category only when concrete textual/channel/duration evidence reaches threshold.
     */
    public static String categorizeVideo(String title, String channelName, long lengthSeconds, String videoInfo) {
        String safeTitle = title == null ? "" : title.trim();
        String lowerTitle = safeTitle.toLowerCase(Locale.ROOT);
        if (lowerTitle.equals("[private video]") || lowerTitle.equals("[deleted video]")
                || lowerTitle.equals("[unavailable video]")) {
            return CAT_UNAVAILABLE;
        }

        List<String> titleTokens = tokenizeAscii(safeTitle);
        List<String> channelTokens = tokenizeAscii(channelName);

        if (titleTokens.isEmpty() && channelTokens.isEmpty()) {
            return CATEGORY_OTHER;
        }

        Map<String, Integer> scores = new HashMap<>(12);

        scoreTokens(titleTokens, false, scores);
        scoreTokens(channelTokens, true, scores);
        if (videoInfo != null && !videoInfo.isEmpty()) {
            // Live / Upcoming markers help disambiguate News & Streams.
            String infoLower = videoInfo.toLowerCase(Locale.ROOT);
            if (infoLower.contains("watching now") || infoLower.contains("streamed live")) {
                if (scoreOf(scores, CAT_NEWS) >= 2) {
                    scores.put(CAT_NEWS, scoreOf(scores, CAT_NEWS) + 2);
                }
            }
        }

        // Disambiguate trailers, teasers, and reveals across Games / Movies / TV Series / Anime / Tech.
        int gameTrailerRaw = scoreOf(scores, CAT_GAME_TRAILERS);
        int movieTrailerRaw = scoreOf(scores, CAT_MOVIE_TRAILERS);
        int tvTrailerRaw = scoreOf(scores, CAT_TV_SERIES_TRAILERS);
        int animeTrailerRaw = scoreOf(scores, CAT_ANIME_TRAILERS);
        int techRevealRaw = scoreOf(scores, CAT_TECH_REVEALS);

        int gamingTotal = scoreOf(scores, CAT_GAMES) + scoreOf(scores, CAT_GAMEPLAY)
                + scoreOf(scores, CAT_WALKTHROUGHS) + scoreOf(scores, CAT_MOBILE_GAMES);
        int moviesScore = scoreOf(scores, CAT_MOVIES) + scoreOf(scores, CAT_MOVIES_ACTION)
                + scoreOf(scores, CAT_MOVIES_HORROR) + scoreOf(scores, CAT_MOVIES_SCIFI)
                + scoreOf(scores, CAT_CARTOONS_COMICS);
        int animeScore = scoreOf(scores, CAT_ANIME);
        int techTotal = scoreOf(scores, CAT_PHONES_GADGETS) + scoreOf(scores, CAT_OS_UI)
                + scoreOf(scores, CAT_AI_CODING) + scoreOf(scores, CAT_TECH);

        boolean hasTrailerWord = containsToken(titleTokens, "trailer")
                || containsToken(titleTokens, "teaser")
                || containsToken(titleTokens, "reveal")
                || containsToken(titleTokens, "announcement")
                || containsToken(titleTokens, "showcase");

        if (hasTrailerWord) {
            if (tvTrailerRaw >= 5) {
                scores.put(CAT_TV_SERIES_TRAILERS, tvTrailerRaw + 5);
            } else if (gamingTotal >= 3 || gameTrailerRaw >= 4) {
                scores.put(CAT_GAME_TRAILERS, Math.max(gameTrailerRaw, gamingTotal) + 5);
            } else if (animeScore >= 3 || animeTrailerRaw >= 4) {
                scores.put(CAT_ANIME_TRAILERS, Math.max(animeTrailerRaw, animeScore) + 5);
            } else if (techTotal >= 3 || techRevealRaw >= 4) {
                scores.put(CAT_TECH_REVEALS, Math.max(techRevealRaw, techTotal) + 5);
            } else {
                scores.put(CAT_MOVIE_TRAILERS, Math.max(movieTrailerRaw, moviesScore) + 4);
            }
        }

        // Disambiguate walkthroughs, reviews, and gameplay vs generic Games.
        if (scoreOf(scores, CAT_WALKTHROUGHS) >= 5 && !hasTrailerWord) {
            scores.put(CAT_WALKTHROUGHS, Math.max(scoreOf(scores, CAT_WALKTHROUGHS), scoreOf(scores, CAT_GAMES)) + 4);
        } else if (scoreOf(scores, CAT_GAMEPLAY) >= 4 && !hasTrailerWord) {
            scores.put(CAT_GAMEPLAY, Math.max(scoreOf(scores, CAT_GAMEPLAY), scoreOf(scores, CAT_GAMES)) + 3);
        }
        if (scoreOf(scores, CAT_GAME_REVIEWS) >= 5 && !hasTrailerWord) {
            scores.put(CAT_GAME_REVIEWS, Math.max(scoreOf(scores, CAT_GAME_REVIEWS), scoreOf(scores, CAT_GAMES)) + 3);
        }
        if (scoreOf(scores, CAT_MOBILE_GAMES) >= 4 && !hasTrailerWord) {
            scores.put(CAT_MOBILE_GAMES, Math.max(scoreOf(scores, CAT_MOBILE_GAMES), scoreOf(scores, CAT_GAMES)) + 2);
        }

        // Only treat Shorts as a fallback when no stronger topic matched, or when explicitly tagged #shorts.
        boolean explicitShorts = containsToken(titleTokens, "shorts");
        if (explicitShorts) {
            scores.put(CAT_SHORTS, scoreOf(scores, CAT_SHORTS) + 3);
        }

        String bestCategory = CATEGORY_OTHER;
        int bestScore = 0;
        int bestOrder = Integer.MAX_VALUE;

        for (Map.Entry<String, Integer> entry : scores.entrySet()) {
            int s = entry.getValue();
            if (s < 3) continue;
            int order = CATEGORY_ORDER.getOrDefault(entry.getKey(), Integer.MAX_VALUE);
            if (s > bestScore || (s == bestScore && order < bestOrder)) {
                bestScore = s;
                bestCategory = entry.getKey();
                bestOrder = order;
            }
        }

        if (CATEGORY_OTHER.equals(bestCategory) && lengthSeconds > 0L && lengthSeconds <= 61L) {
            return CAT_SHORTS;
        }

        return bestCategory;
    }

    /**
     * Checks whether a video or channel matches a filter key.
     * Supports {@code "All"}, parent group filters ({@code "group:Trailers"}, {@code "group:Custom Tags"}),
     * specific sub-categories ({@code "Game Trailers"}), or custom user tags.
     */
    public static boolean matchesFilter(String selectedFilter,
                                        String effectiveCategory,
                                        List<String> customTags,
                                        Set<String> allCustomTagNames) {
        if (selectedFilter == null || selectedFilter.isEmpty() || CATEGORY_ALL.equals(selectedFilter)) {
            return true;
        }
        if (selectedFilter.startsWith(GROUP_PREFIX)) {
            if ((GROUP_PREFIX + GROUP_CUSTOM).equals(selectedFilter)) {
                return customTags != null && !customTags.isEmpty();
            }
            Set<String> members = GROUP_CHILDREN_MAP.get(selectedFilter);
            if (members == null) return false;
            if (members.contains(effectiveCategory)) return true;
            if (customTags != null) {
                for (String t : customTags) {
                    if (members.contains(t)) return true;
                }
            }
            return false;
        }
        if (selectedFilter.equalsIgnoreCase(effectiveCategory)) {
            return true;
        }
        if (customTags != null) {
            for (String tag : customTags) {
                if (tag.equalsIgnoreCase(selectedFilter)) return true;
            }
        }
        return false;
    }

    /**
     * Returns the parent group name (e.g. {@code "Gaming"}) for a built-in category, or {@code null}.
     */
    public static String parentGroupNameFor(String category) {
        if (category == null) return null;
        for (ParentGroup g : PARENT_GROUPS) {
            if (g.subCategories.contains(category)) {
                return g.name;
            }
        }
        return null;
    }

    private static void scoreTokens(List<String> tokens, boolean isChannel, Map<String, Integer> scores) {
        int n = tokens.size();
        for (int i = 0; i < n; i++) {
            String t1 = tokens.get(i);
            applyHits(UNIGRAM_INDEX.get(t1), isChannel, scores);

            if (i + 1 < n) {
                String t2 = tokens.get(i + 1);
                applyHits(NGRAM_INDEX.get(t1 + " " + t2), isChannel, scores);

                if (i + 2 < n) {
                    String t3 = tokens.get(i + 2);
                    applyHits(NGRAM_INDEX.get(t1 + " " + t2 + " " + t3), isChannel, scores);
                }
            }
        }
    }

    private static void applyHits(List<WeightedTerm> hits, boolean isChannel, Map<String, Integer> scores) {
        if (hits == null) return;
        for (int i = 0, len = hits.size(); i < len; i++) {
            WeightedTerm term = hits.get(i);
            if (isChannel && !term.inChannelBonus) continue;
            // Ensure strong domain channel names (e.g. "HaVoC Gaming", "BBC News") reach the threshold (>= 3)
            int bonus = isChannel
                    ? (term.weight >= 4 ? Math.max(3, term.weight - 1) : 2)
                    : term.weight;
            scores.put(term.category, scoreOf(scores, term.category) + bonus);
        }
    }

    private static int scoreOf(Map<String, Integer> scores, String category) {
        Integer v = scores.get(category);
        return v == null ? 0 : v;
    }

    private static boolean containsToken(List<String> tokens, String needle) {
        for (int i = 0, len = tokens.size(); i < len; i++) {
            if (needle.equals(tokens.get(i))) return true;
        }
        return false;
    }

    public static String normalizeChannelKey(String channelId, String channelName) {
        if (channelId != null) {
            String cid = channelId.trim();
            if (!cid.isEmpty()) return cid;
        }
        if (channelName != null) {
            String name = channelName.trim().toLowerCase(Locale.ROOT);
            if (!name.isEmpty()) return "name:" + name;
        }
        return "";
    }

    public static Map<String, String> inferChannelCategories(Map<String, Map<String, Integer>> categoryCountsByChannel) {
        if (categoryCountsByChannel == null || categoryCountsByChannel.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Integer>> chEntry : categoryCountsByChannel.entrySet()) {
            String channelKey = chEntry.getKey();
            Map<String, Integer> counts = chEntry.getValue();
            if (channelKey == null || channelKey.isEmpty() || counts == null || counts.isEmpty()) {
                continue;
            }
            String topCat = null;
            int topCount = 0;
            int knownTotal = 0;
            for (Map.Entry<String, Integer> catEntry : counts.entrySet()) {
                String cat = catEntry.getKey();
                int count = catEntry.getValue() == null ? 0 : catEntry.getValue();
                if (count <= 0 || CATEGORY_OTHER.equals(cat)) continue;
                knownTotal += count;
                if (count > topCount) {
                    topCount = count;
                    topCat = cat;
                }
            }
            if (topCat != null && (knownTotal == 1 || (topCount >= 2 && topCount * 5 >= knownTotal * 2))) {
                result.put(channelKey, topCat);
            }
        }
        return result;
    }

    public static List<String> tokenizeAscii(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> tokens = new ArrayList<>(12);
        StringBuilder current = new StringBuilder(16);
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            int type = Character.getType(c);
            if (Character.isLetterOrDigit(c)
                    || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK) {
                current.append(Character.toLowerCase(c));
            } else if (c == '\'' && current.length() > 0 && i + 1 < len && Character.isLetter(text.charAt(i + 1))) {
                // Keep contractions joined cleanly ("let's" -> "lets").
            } else if (current.length() > 0) {
                tokens.add(current.toString());
                current.setLength(0);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    private static final Set<String> HINGLISH_MARKERS = new LinkedHashSet<>(Arrays.asList(
            "kya", "kaise", "kyu", "kyon", "nahi", "hain", "hai", "mein", "aur", "bhi",
            "gaya", "gya", "bhai", "yaar", "duniya", "bharat", "desh", "sarkar", "kaun",
            "kaisa", "wala", "wali", "wale", "dekho", "suno", "karo", "hoga", "hogaya",
            "samjho", "sach", "jhoot", "aaj", "abhi", "gazab", "gazabb", "behtareen", "khatarnak"
    ));

    /**
     * Detects video language ({@link #LANG_HINDI}, {@link #LANG_ENGLISH}, or {@link #LANG_OTHER})
     * from Unicode scripts and Hinglish markers.
     */
    public static String detectLanguage(String title, String channelName) {
        String combined = (title == null ? "" : title) + " " + (channelName == null ? "" : channelName);
        boolean hasOtherScript = false;
        for (int i = 0, len = combined.length(); i < len; i++) {
            char c = combined.charAt(i);
            if (c >= '\u0900' && c <= '\u097F') {
                return LANG_HINDI;
            }
            if ((c >= '\u0600' && c <= '\u06FF')
                    || (c >= '\u4E00' && c <= '\u9FFF')
                    || (c >= '\u3040' && c <= '\u30FF')
                    || (c >= '\uAC00' && c <= '\uD7AF')
                    || (c >= '\u0400' && c <= '\u04FF')) {
                hasOtherScript = true;
            }
        }
        if (hasOtherScript) {
            return LANG_OTHER;
        }
        List<String> tokens = tokenizeAscii(combined);
        int hinglishHits = 0;
        for (int i = 0, n = tokens.size(); i < n; i++) {
            if (HINGLISH_MARKERS.contains(tokens.get(i))) {
                hinglishHits++;
                if (hinglishHits >= 2) {
                    return LANG_HINDI;
                }
            }
        }
        return LANG_ENGLISH;
    }
}
