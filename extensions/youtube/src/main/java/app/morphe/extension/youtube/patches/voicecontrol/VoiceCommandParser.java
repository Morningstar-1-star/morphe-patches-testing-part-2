/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.voicecontrol;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for hands-free spoken player, queue, search, and scroll commands.
 */
public final class VoiceCommandParser {

    public enum ListenMode {
        /** Requires a wake word (e.g. "tube next") so speaker audio does not self-trigger. */
        WAKE_WORD,
        /** Direct commands without wake word (ideal with earphones or quiet room). */
        DIRECT,
        /** Listens for one utterance and automatically stops. */
        SINGLE
    }

    public enum ActionType {
        NONE,
        STOP_LISTENING,
        PAUSE,
        PLAY,
        NEXT_VIDEO,
        PREVIOUS_VIDEO,
        SKIP_SPONSOR_OR_10S,
        SEEK_RELATIVE,
        RESTART,
        SPEED_SET,
        SPEED_FASTER,
        SPEED_SLOWER,
        MUTE,
        UNMUTE,
        VOLUME_UP,
        VOLUME_DOWN,
        FULLSCREEN,
        MINIMIZE,
        NAVIGATE_BACK,
        SCROLL_DOWN,
        SCROLL_UP,
        SCROLL_TOP,
        SAVE_WATCH_LATER,
        OPEN_TAGS_OR_QUEUE,
        SEARCH,
        PLAY_QUERY,
        PLAY_VISIBLE_INDEX
    }

    public record ParsedCommand(
            @NonNull ActionType type,
            long valueMs,
            float floatValue,
            int indexValue,
            @Nullable String query
    ) {
        public static ParsedCommand simple(ActionType type) {
            return new ParsedCommand(type, 0L, 0f, -1, null);
        }
    }

    private static final Pattern NUMBER_AND_UNIT_PATTERN = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(seconds?|secs?|s|minutes?|mins?|m)?\\b"
    );
    private static final Pattern PLAY_INDEX_PATTERN = Pattern.compile(
            "^(?:play|open|select|click)\\s+(?:video\\s+|number\\s+|#)?(\\d+|first|second|third|fourth|fifth|1st|2nd|3rd|4th|5th)$"
    );
    private static final Pattern SPEED_PATTERN = Pattern.compile(
            "\\b(?:speed|rate)\\s*(?:to\\s*)?(\\d+(?:\\.\\d+)?)x?\\b"
    );

    private VoiceCommandParser() {
    }

    @Nullable
    public static ParsedCommand parseBest(
            @Nullable List<String> candidates,
            @NonNull ListenMode mode,
            @Nullable String wakeWord
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        for (String candidate : candidates) {
            ParsedCommand parsed = parse(candidate, mode, wakeWord);
            if (parsed != null && parsed.type() != ActionType.NONE) {
                return parsed;
            }
        }
        return null;
    }

    @Nullable
    public static ParsedCommand parse(
            @Nullable String rawUtterance,
            @NonNull ListenMode mode,
            @Nullable String wakeWord
    ) {
        if (rawUtterance == null) {
            return null;
        }
        String normalized = rawUtterance.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[.,!?]+$", "")
                .replaceAll("\\s+", " ");
        if (normalized.isEmpty()) {
            return null;
        }

        if (mode == ListenMode.WAKE_WORD) {
            String stripped = stripWakeWord(normalized, wakeWord);
            if (stripped == null) {
                return null;
            }
            normalized = stripped;
        } else {
            // Even in direct/single mode, strip optional wake word if user spoke it anyway.
            String stripped = stripWakeWord(normalized, wakeWord);
            if (stripped != null) {
                normalized = stripped;
            }
        }

        if (normalized.isEmpty()) {
            return null;
        }

        // Stop listening
        if (normalized.equals("stop listening")
                || normalized.equals("mic off")
                || normalized.equals("turn off mic")
                || normalized.equals("sleep")) {
            return ParsedCommand.simple(ActionType.STOP_LISTENING);
        }

        // Play / Pause
        if (normalized.equals("pause") || normalized.equals("pause video") || normalized.equals("stop")) {
            return ParsedCommand.simple(ActionType.PAUSE);
        }
        if (normalized.equals("play") || normalized.equals("resume") || normalized.equals("play video")) {
            return ParsedCommand.simple(ActionType.PLAY);
        }

        // Next / Previous
        if (normalized.equals("next")
                || normalized.equals("next video")
                || normalized.equals("skip video")
                || normalized.equals("play next")) {
            return ParsedCommand.simple(ActionType.NEXT_VIDEO);
        }
        if (normalized.equals("previous")
                || normalized.equals("previous video")
                || normalized.equals("past video")
                || normalized.equals("last video")
                || normalized.equals("go to previous")) {
            return ParsedCommand.simple(ActionType.PREVIOUS_VIDEO);
        }

        // Sponsor / generic skip
        if (normalized.equals("skip")
                || normalized.equals("skip sponsor")
                || normalized.equals("skip intro")
                || normalized.equals("skip segment")
                || normalized.equals("skip ahead")) {
            return ParsedCommand.simple(ActionType.SKIP_SPONSOR_OR_10S);
        }

        // Restart
        if (normalized.equals("restart") || normalized.equals("start over") || normalized.equals("from start")) {
            return ParsedCommand.simple(ActionType.RESTART);
        }

        // Speed
        if (normalized.equals("faster") || normalized.equals("speed up")) {
            return ParsedCommand.simple(ActionType.SPEED_FASTER);
        }
        if (normalized.equals("slower") || normalized.equals("slow down")) {
            return ParsedCommand.simple(ActionType.SPEED_SLOWER);
        }
        if (normalized.equals("normal speed") || normalized.equals("regular speed")) {
            return new ParsedCommand(ActionType.SPEED_SET, 0L, 1.0f, -1, null);
        }
        Matcher speedMatcher = SPEED_PATTERN.matcher(normalized);
        if (speedMatcher.find()) {
            try {
                float speed = Float.parseFloat(speedMatcher.group(1));
                if (speed >= 0.25f && speed <= 4.0f) {
                    return new ParsedCommand(ActionType.SPEED_SET, 0L, speed, -1, null);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        // Volume & Mute
        if (normalized.equals("mute") || normalized.equals("mute audio")) {
            return ParsedCommand.simple(ActionType.MUTE);
        }
        if (normalized.equals("unmute") || normalized.equals("unmute audio")) {
            return ParsedCommand.simple(ActionType.UNMUTE);
        }
        if (normalized.equals("volume up") || normalized.equals("louder")) {
            return ParsedCommand.simple(ActionType.VOLUME_UP);
        }
        if (normalized.equals("volume down") || normalized.equals("quieter") || normalized.equals("lower volume")) {
            return ParsedCommand.simple(ActionType.VOLUME_DOWN);
        }

        // Player window & screen navigation
        if (normalized.equals("fullscreen") || normalized.equals("full screen")) {
            return ParsedCommand.simple(ActionType.FULLSCREEN);
        }
        if (normalized.equals("minimize") || normalized.equals("exit fullscreen") || normalized.equals("small player")) {
            return ParsedCommand.simple(ActionType.MINIMIZE);
        }
        if (normalized.equals("go back") || normalized.equals("back screen") || normalized.equals("close")) {
            return ParsedCommand.simple(ActionType.NAVIGATE_BACK);
        }

        // Scroll
        if (normalized.equals("scroll down") || normalized.equals("page down") || normalized.equals("down")) {
            return ParsedCommand.simple(ActionType.SCROLL_DOWN);
        }
        if (normalized.equals("scroll up") || normalized.equals("page up") || normalized.equals("up")) {
            return ParsedCommand.simple(ActionType.SCROLL_UP);
        }
        if (normalized.equals("scroll top") || normalized.equals("go to top") || normalized.equals("top")) {
            return ParsedCommand.simple(ActionType.SCROLL_TOP);
        }

        // Save / Queue / Tags
        if (normalized.equals("watch later") || normalized.equals("save video") || normalized.equals("save to watch later")) {
            return ParsedCommand.simple(ActionType.SAVE_WATCH_LATER);
        }
        if (normalized.equals("open queue") || normalized.equals("open tags") || normalized.equals("show queue")) {
            return ParsedCommand.simple(ActionType.OPEN_TAGS_OR_QUEUE);
        }

        // Seek forward / backward
        if (normalized.startsWith("forward")
                || normalized.startsWith("seek forward")
                || normalized.startsWith("skip ")
                || normalized.startsWith("fast forward")) {
            long deltaMs = extractDurationMs(normalized, 10_000L);
            return new ParsedCommand(ActionType.SEEK_RELATIVE, deltaMs, 0f, -1, null);
        }
        if (normalized.equals("back")
                || normalized.startsWith("back ")
                || normalized.startsWith("backward")
                || normalized.startsWith("rewind")
                || normalized.startsWith("seek back")) {
            long deltaMs = extractDurationMs(normalized, 10_000L);
            return new ParsedCommand(ActionType.SEEK_RELATIVE, -deltaMs, 0f, -1, null);
        }

        // Search
        if (normalized.startsWith("search ")) {
            String query = normalized.substring("search ".length()).trim();
            if (!query.isEmpty()) {
                return new ParsedCommand(ActionType.SEARCH, 0L, 0f, -1, query);
            }
        }
        if (normalized.startsWith("find ")) {
            String query = normalized.substring("find ".length()).trim();
            if (!query.isEmpty()) {
                return new ParsedCommand(ActionType.SEARCH, 0L, 0f, -1, query);
            }
        }

        // Play visible Nth video ("play number 2", "open second")
        Matcher indexMatcher = PLAY_INDEX_PATTERN.matcher(normalized);
        if (indexMatcher.matches()) {
            int idx = parseOrdinalOrInt(indexMatcher.group(1));
            if (idx >= 1 && idx <= 20) {
                return new ParsedCommand(ActionType.PLAY_VISIBLE_INDEX, 0L, 0f, idx - 1, null);
            }
        }

        // Play <query> ("play level1techs", "play taarak mehta")
        if (normalized.startsWith("play ")) {
            String query = normalized.substring("play ".length()).trim();
            if (!query.isEmpty()) {
                return new ParsedCommand(ActionType.PLAY_QUERY, 0L, 0f, -1, query);
            }
        }

        return ParsedCommand.simple(ActionType.NONE);
    }

    @Nullable
    private static String stripWakeWord(String normalized, @Nullable String customWakeWord) {
        String custom = customWakeWord == null ? "tube" : customWakeWord.trim().toLowerCase(Locale.ROOT);
        if (custom.isEmpty()) {
            custom = "tube";
        }
        String[] prefixes = {
                "hey " + custom + " ",
                "ok " + custom + " ",
                custom + " ",
                "hey youtube ",
                "youtube ",
                "hey player ",
                "player "
        };
        for (String prefix : prefixes) {
            if (normalized.startsWith(prefix)) {
                return normalized.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static long extractDurationMs(String text, long defaultMs) {
        String replaced = replaceSpokenNumbers(text);
        Matcher m = NUMBER_AND_UNIT_PATTERN.matcher(replaced);
        if (m.find()) {
            try {
                double val = Double.parseDouble(m.group(1));
                String unit = m.group(2);
                boolean isMinutes = unit != null && unit.startsWith("m");
                long ms = Math.round(val * (isMinutes ? 60_000.0 : 1_000.0));
                if (ms > 0L) {
                    return Math.min(ms, 3_600_000L);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return defaultMs;
    }

    private static String replaceSpokenNumbers(String text) {
        return text
                .replace(" thirty ", " 30 ")
                .replace(" twenty ", " 20 ")
                .replace(" fifteen ", " 15 ")
                .replace(" ten ", " 10 ")
                .replace(" five ", " 5 ")
                .replace(" two ", " 2 ")
                .replace(" one ", " 1 ")
                .replaceAll("\\bthirty$", "30")
                .replaceAll("\\btwenty$", "20")
                .replaceAll("\\bfifteen$", "15")
                .replaceAll("\\bten$", "10")
                .replaceAll("\\bfive$", "5")
                .replaceAll("\\btwo$", "2")
                .replaceAll("\\bone$", "1");
    }

    private static int parseOrdinalOrInt(@Nullable String token) {
        if (token == null) return -1;
        return switch (token) {
            case "first", "1st" -> 1;
            case "second", "2nd" -> 2;
            case "third", "3rd" -> 3;
            case "fourth", "4th" -> 4;
            case "fifth", "5th" -> 5;
            default -> {
                try {
                    yield Integer.parseInt(token);
                } catch (NumberFormatException ex) {
                    yield -1;
                }
            }
        };
    }
}
