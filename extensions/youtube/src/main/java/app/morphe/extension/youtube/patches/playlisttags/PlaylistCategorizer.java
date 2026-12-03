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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fast, token-indexed categorizer for Watch Later / playlist videos (5,000+ items in ~25-40ms)
 * and channel-level majority category inference.
 * <p>
 * Pure Java (no Android framework dependencies) so it can be unit tested directly on the JVM.
 */
public final class PlaylistCategorizer {

    public static final String CATEGORY_ALL = "All";
    public static final String CATEGORY_OTHER = "Other";

    public static final String CAT_GAME_TRAILERS = "Game Trailers";
    public static final String CAT_GAMEPLAY = "Gameplay";
    public static final String CAT_GAMES = "Games";
    public static final String CAT_FUNNY = "Funny";
    public static final String CAT_GEOPOLITICS = "Geopolitics";
    public static final String CAT_POLITICS = "Politics";
    public static final String CAT_NEWS = "News";
    public static final String CAT_TECH = "Tech";
    public static final String CAT_MOVIES = "Movies & TV";
    public static final String CAT_ANIME = "Anime";
    public static final String CAT_SCIENCE = "Science & Space";
    public static final String CAT_ECONOMY = "Economy & Finance";
    public static final String CAT_MUSIC = "Music";
    public static final String CAT_SPORTS = "Sports";
    public static final String CAT_EDUCATION = "Education";

    public static final List<String> BUILTIN_CATEGORIES = Collections.unmodifiableList(Arrays.asList(
            CAT_GAME_TRAILERS,
            CAT_GAMEPLAY,
            CAT_GAMES,
            CAT_FUNNY,
            CAT_GEOPOLITICS,
            CAT_POLITICS,
            CAT_NEWS,
            CAT_TECH,
            CAT_MOVIES,
            CAT_ANIME,
            CAT_SCIENCE,
            CAT_ECONOMY,
            CAT_MUSIC,
            CAT_SPORTS,
            CAT_EDUCATION,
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

    static {
        for (int i = 0; i < BUILTIN_CATEGORIES.size(); i++) {
            CATEGORY_ORDER.put(BUILTIN_CATEGORIES.get(i), i);
        }

        // Game Trailers (disambiguated cleanly against Movies using gaming signals below)
        addTerms(CAT_GAME_TRAILERS, 4, false,
                "game trailer", "gameplay trailer", "reveal trailer", "launch trailer",
                "announcement trailer", "teaser trailer", "story trailer", "character trailer",
                "state of play", "summer game fest", "pc gaming show", "xbox games showcase",
                "nintendo direct", "the game awards", "world premiere", "cgi trailer",
                "cinematic trailer", "release date trailer");
        addTerms(CAT_GAME_TRAILERS, 2, false,
                "trailer", "teaser", "showcase");

        // Gameplay & Walkthroughs
        addTerms(CAT_GAMEPLAY, 5, false,
                "gameplay", "walkthrough", "playthrough", "longplay", "speedrun",
                "boss fight", "no damage", "full game", "all bosses", "all endings",
                "lets play", "let's play", "4k 60fps", "60fps gameplay", "ps5 gameplay",
                "pc gameplay", "stealth gameplay", "solo ranked", "full match");
        addTerms(CAT_GAMEPLAY, 2, false,
                "part 1", "mission", "commentary");

        // Games & Esports
        addTerms(CAT_GAMES, 4, true,
                "game", "games", "gaming", "gamer", "esports", "playstation", "ps5", "ps4",
                "xbox", "nintendo", "switch 2", "steam", "indie game", "pc gaming",
                "gta", "gta 5", "gta 6", "gta vi", "valorant", "minecraft", "fortnite",
                "bgmi", "pubg", "cs2", "counter strike", "elden ring", "hollow knight",
                "silksong", "witcher", "cyberpunk", "red dead", "doom", "zelda", "mario",
                "god of war", "spider man game", "call of duty", "warzone", "apex legends",
                "overwatch", "dota", "league of legends", "genshin", "wuthering waves",
                "palworld", "stardew", "terraria", "ign", "gamespot", "gameranx",
                "digital foundry", "devlog", "patch notes", "tier list", "rpg", "mmorpg",
                "fps", "soulslike", "roguelike", "mod", "mods", "boss");

        // Funny / Comedy / Memes
        addTerms(CAT_FUNNY, 4, true,
                "funny", "comedy", "meme", "memes", "roast", "skit", "parody", "standup",
                "stand up", "stand-up", "blooper", "bloopers", "fails", "fail compilation",
                "try not to laugh", "prank", "pranks", "satire", "shitpost", "ylyl",
                "improv", "spoof", "comic", "hilarious", "laughing", "hasya", "masti",
                "carryminati", "samay raina", "zakir khan", "tanmay bhat", "biswa",
                "anubhav bassi", "abhishek upmanyu", "harsh gujral", "akash gupta",
                "key and peele", "snl", "latent", "indias got latent");

        // Geopolitics ("geo")
        addTerms(CAT_GEOPOLITICS, 5, true,
                "geopolitics", "geopolitical", "world affairs", "foreign policy", "diplomacy",
                "sanctions", "nato", "brics", "unsc", "indo pacific", "south china sea",
                "middle east", "taiwan strait", "russia ukraine", "israel iran", "israel gaza",
                "red sea", "strait of hormuz", "silk road", "belt and road", "g7", "g20",
                "quad", "border clash", "lac", "loc", "cia", "mossad", "pentagon",
                "palki sharma", "gravitas", "firstpost", "caspianreport", "reallifelore",
                "johnny harris", "wendover", "studyiq", "study iq", "prashant dhawan",
                "worldview", "khan sir", "career247");
        addTerms(CAT_GEOPOLITICS, 2, true,
                "geo", "ukraine", "russia", "china", "taiwan", "israel", "iran", "gaza",
                "military", "missile", "defense", "defence", "treaty", "sovereignty");

        // Politics
        addTerms(CAT_POLITICS, 5, true,
                "politics", "political", "election", "elections", "parliament", "lok sabha",
                "rajya sabha", "vidhan sabha", "bjp", "congress", "aap", "senate",
                "white house", "capitol", "prime minister", "president", "chief minister",
                "supreme court", "manifesto", "legislation", "referendum", "coalition",
                "opposition", "constituency", "dhruv rathee", "ravish kumar", "nitish rajput",
                "mohak mangal", "soch by mohak", "deshbhakt", "akash banerjee");
        addTerms(CAT_POLITICS, 2, false,
                "policy", "bill", "law", "government", "minister", "vote", "voters", "debate",
                "campaign", "scam", "protest", "tax");

        // News & Current Affairs
        addTerms(CAT_NEWS, 4, true,
                "news", "breaking news", "breaking", "headlines", "bulletin", "journalist",
                "press conference", "live update", "current affairs", "special report",
                "bbc news", "reuters", "al jazeera", "wion", "ndtv", "aaj tak", "abp news",
                "the hindu", "indian express", "lallantop", "newslaundry", "dw news",
                "france 24", "cnn", "fox news", "sky news", "ground report", "investigates");
        addTerms(CAT_NEWS, 2, false,
                "report", "interview", "update", "today", "briefing", "explained");

        // Tech / Programming / AI / Hardware
        addTerms(CAT_TECH, 4, true,
                "tech", "technology", "ai", "artificial intelligence", "llm", "chatgpt",
                "openai", "anthropic", "claude", "gemini", "copilot", "machine learning",
                "deep learning", "neural", "coding", "programming", "software", "developer",
                "python", "java", "kotlin", "javascript", "typescript", "rust", "golang",
                "react", "nextjs", "android", "ios", "linux", "ubuntu", "arch linux",
                "docker", "kubernetes", "git", "github", "cybersecurity", "hacker",
                "iphone", "samsung", "galaxy", "pixel", "macbook", "ipad", "laptop",
                "gpu", "cpu", "nvidia", "rtx", "amd", "ryzen", "intel", "snapdragon",
                "benchmark", "unboxing", "hands on", "gadget", "gadgets", "smartphone",
                "mkbhd", "marques brownlee", "linus tech tips", "ltt", "dave2d",
                "mrwhosetheboss", "fireship", "networkchuck", "theprimeagen", "geekyranjit",
                "tech burner", "trakin tech", "gyan therapy", "beebom", "jerryrigeverything");

        // Movies, Series & Film Trailers
        addTerms(CAT_MOVIES, 4, true,
                "movie", "movies", "film", "cinema", "web series", "movie trailer",
                "film trailer", "box office", "ending explained", "movie recap",
                "netflix", "prime video", "hotstar", "jiohotstar", "imdb", "bollywood",
                "hollywood", "tollywood", "marvel", "mcu", "dc", "batman", "superman",
                "avengers", "christopher nolan", "tarantino", "oscar", "imdb",
                "screenrant", "honest trailers", "filmi indian", "bnftv", "comicverse",
                "pj explained", "men of culture", "scene", "deleted scenes");

        // Anime & Manga
        addTerms(CAT_ANIME, 5, true,
                "anime", "manga", "manhwa", "otaku", "crunchyroll", "shonen", "seinen",
                "amv", "one piece", "naruto", "shippuden", "bleach", "jujutsu kaisen",
                "jjk", "demon slayer", "kimetsu", "attack on titan", "aot", "chainsaw man",
                "solo leveling", "dragon ball", "goku", "luffy", "frieren", "studio ghibli",
                "vinland saga", "dandadan", "sakamoto days", "isekai", "waifu");

        // Science & Space
        addTerms(CAT_SCIENCE, 4, true,
                "science", "physics", "quantum", "space", "nasa", "isro", "spacex",
                "starship", "rocket", "astronomy", "astrophysics", "black hole", "cosmology",
                "biology", "chemistry", "neuroscience", "genetics", "evolution", "math",
                "mathematics", "calculus", "veritasium", "kurzgesagt", "3blue1brown",
                "vsauce", "nilered", "mark rober", "smartereveryday", "minute physics",
                "pbsspacetime", "sabine hossenfelder", "antariksh tv", "gareeb scientist");

        // Economy & Finance
        addTerms(CAT_ECONOMY, 4, true,
                "finance", "economy", "economics", "stock market", "stocks", "nifty", "sensex",
                "crypto", "bitcoin", "ethereum", "investing", "investment", "mutual fund",
                "sip", "startup", "startups", "business", "gdp", "inflation", "rbi", "sebi",
                "federal reserve", "recession", "tariff", "tariffs", "budget", "billionaire",
                "finshots", "zero1", "akshat shrivastava", "pranjal kamra", "anwar",
                "patrick boyle", "the plain bagel", "money", "wall street");

        // Music
        addTerms(CAT_MUSIC, 4, true,
                "music", "song", "songs", "official music video", "music video", "official audio",
                "lyric video", "lyrics", "acoustic", "remix", "lofi", "lo-fi", "chill beats",
                "album", "concert", "live session", "soundtrack", "ost", "bgm", "synthwave",
                "playlist mix", "unplugged", "coke studio", "arijit singh", "ar rahman");

        // Sports
        addTerms(CAT_SPORTS, 4, true,
                "cricket", "ipl", "test match", "t20", "odi", "bcci", "icc", "virat kohli",
                "rohit sharma", "dhoni", "bumrah", "football", "soccer", "premier league",
                "champions league", "la liga", "fifa", "messi", "ronaldo", "f1", "formula 1",
                "ufc", "mma", "nba", "basketball", "tennis", "match highlights", "highlights",
                "goals", "wicket", "innings");

        // Education & Tutorials
        addTerms(CAT_EDUCATION, 3, true,
                "tutorial", "course", "full course", "crash course", "lecture", "roadmap",
                "how to", "beginners guide", "for beginners", "step by step", "documentary",
                "history of", "ancient history", "philosophy", "psychology", "study");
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
        List<String> titleTokens = tokenizeAscii(title);
        List<String> channelTokens = tokenizeAscii(channelName);

        if (titleTokens.isEmpty() && channelTokens.isEmpty()) {
            return CATEGORY_OTHER;
        }

        Map<String, Integer> scores = new HashMap<>(8);

        scoreTokens(titleTokens, false, scores);
        scoreTokens(channelTokens, true, scores);

        // Disambiguation: generic "trailer" / "teaser" / "showcase" combined with any gaming cue
        // becomes Game Trailers; combined with movie/anime cues boosts Movies/Anime instead.
        int gameTrailerRaw = scoreOf(scores, CAT_GAME_TRAILERS);
        int gamesScore = scoreOf(scores, CAT_GAMES);
        int gameplayScore = scoreOf(scores, CAT_GAMEPLAY);
        int moviesScore = scoreOf(scores, CAT_MOVIES);
        int animeScore = scoreOf(scores, CAT_ANIME);

        boolean hasTrailerWord = containsToken(titleTokens, "trailer")
                || containsToken(titleTokens, "teaser")
                || containsToken(titleTokens, "reveal");

        if (hasTrailerWord) {
            if (gamesScore >= 3 || gameplayScore >= 3) {
                scores.put(CAT_GAME_TRAILERS, gameTrailerRaw + 6);
            } else if (moviesScore >= 3 && animeScore == 0) {
                scores.put(CAT_MOVIES, moviesScore + 3);
            } else if (animeScore >= 3) {
                scores.put(CAT_ANIME, animeScore + 3);
            }
        }

        // Gameplay cue + Games cue cleanly favors Gameplay when explicit gameplay signals exist.
        if (gameplayScore >= 4 && gamesScore >= 4) {
            scores.put(CAT_GAMEPLAY, gameplayScore + 2);
        }

        String bestCategory = CATEGORY_OTHER;
        int bestScore = 0;
        int bestOrder = Integer.MAX_VALUE;

        for (Map.Entry<String, Integer> entry : scores.entrySet()) {
            int s = entry.getValue();
            if (s < 3) continue; // Ignore weak single generic token hits (< weight 3).
            int order = CATEGORY_ORDER.getOrDefault(entry.getKey(), Integer.MAX_VALUE);
            if (s > bestScore || (s == bestScore && order < bestOrder)) {
                bestScore = s;
                bestCategory = entry.getKey();
                bestOrder = order;
            }
        }

        return bestCategory;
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
            int bonus = isChannel ? Math.max(2, term.weight / 2) : term.weight;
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

    /**
     * Normalized key identifying a YouTube channel across playlists: prefers stable browseId ("UC..."),
     * falling back to trimmed lowercase channel display name.
     */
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

    /**
     * Infers a dominant category per channel based on auto-classified videos of that channel.
     * Useful when a channel publishes videos with vague titles (e.g. "We need to talk...").
     *
     * @param categoryCountsByChannel map of channelKey -> (autoCategory -> videoCount)
     * @return map of channelKey -> inferred category (excluding {@link #CATEGORY_OTHER})
     */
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

    /**
     * Splits text into lowercase alphanumeric tokens in a single zero-regex pass.
     */
    public static List<String> tokenizeAscii(String text) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> tokens = new ArrayList<>(12);
        StringBuilder current = new StringBuilder(16);
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                current.append(Character.toLowerCase(c));
            } else if (c == '\'' && current.length() > 0 && i + 1 < len && Character.isLetter(text.charAt(i + 1))) {
                // Keep contractions clean ("let's" -> "lets") or drop apostrophe without splitting.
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
}
