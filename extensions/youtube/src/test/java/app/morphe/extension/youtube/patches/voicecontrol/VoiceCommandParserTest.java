/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches.voicecontrol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import app.morphe.extension.youtube.patches.voicecontrol.VoiceCommandParser.ActionType;
import app.morphe.extension.youtube.patches.voicecontrol.VoiceCommandParser.ListenMode;
import app.morphe.extension.youtube.patches.voicecontrol.VoiceCommandParser.ParsedCommand;

public class VoiceCommandParserTest {

    @Test
    public void wakeWordModeIgnoresSpeakerDialogueWithoutWakeWord() {
        assertNull(VoiceCommandParser.parse("skip this part right now", ListenMode.WAKE_WORD, "tube"));
        assertNull(VoiceCommandParser.parse("next", ListenMode.WAKE_WORD, "tube"));

        ParsedCommand cmd = VoiceCommandParser.parse("tube next", ListenMode.WAKE_WORD, "tube");
        assertNotNull(cmd);
        assertEquals(ActionType.NEXT_VIDEO, cmd.type());
    }

    @Test
    public void directModeParsesPlaybackSeekSearchAndPlayCommands() {
        assertEquals(ActionType.PAUSE,
                VoiceCommandParser.parse("pause", ListenMode.DIRECT, "tube").type());
        assertEquals(ActionType.PREVIOUS_VIDEO,
                VoiceCommandParser.parse("past video", ListenMode.DIRECT, "tube").type());
        assertEquals(ActionType.SKIP_SPONSOR_OR_10S,
                VoiceCommandParser.parse("skip", ListenMode.DIRECT, "tube").type());

        ParsedCommand fwd = VoiceCommandParser.parse("forward thirty seconds", ListenMode.DIRECT, "tube");
        assertNotNull(fwd);
        assertEquals(ActionType.SEEK_RELATIVE, fwd.type());
        assertEquals(30_000L, fwd.valueMs());

        ParsedCommand rew = VoiceCommandParser.parse("back 2 minutes", ListenMode.DIRECT, "tube");
        assertNotNull(rew);
        assertEquals(ActionType.SEEK_RELATIVE, rew.type());
        assertEquals(-120_000L, rew.valueMs());

        ParsedCommand search = VoiceCommandParser.parse("search level1techs", ListenMode.DIRECT, "tube");
        assertNotNull(search);
        assertEquals(ActionType.SEARCH, search.type());
        assertEquals("level1techs", search.query());

        ParsedCommand playNth = VoiceCommandParser.parse("play second", ListenMode.DIRECT, "tube");
        assertNotNull(playNth);
        assertEquals(ActionType.PLAY_VISIBLE_INDEX, playNth.type());
        assertEquals(1, playNth.indexValue());
    }
}
