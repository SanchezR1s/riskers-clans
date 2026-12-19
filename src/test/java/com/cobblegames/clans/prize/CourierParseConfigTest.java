package com.cobblegames.clans.prize;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.peer.CourierResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** C9 courier.parse and courier.perMinute: defaults behave as before, a changed value changes the behaviour. */
class CourierParseConfigTest {
    @Test
    void defaultsParseExactlyLikeTheOldConstants() {
        ClansConfig.Parse d = new ClansConfig.Parse();
        assertEquals(CourierResult.Status.SENT, ConsoleCourierPort.parse(List.of("Sent preset gift to 1 players"), d).status());
        assertEquals(CourierResult.Status.FAILED, ConsoleCourierPort.parse(List.of("Sent preset gift to 0 players"), d).status());
        assertEquals(CourierResult.Status.LIMIT, ConsoleCourierPort.parse(List.of("daily limit"), d).status());
        assertEquals(90L, DefaultPrizeWorker.limitDelaySeconds("Minute limit", d));
        assertEquals(1200L, DefaultPrizeWorker.limitDelaySeconds("hour limit", d));
        assertEquals(3600L, DefaultPrizeWorker.limitDelaySeconds("daily limit", d));
    }

    @Test
    void changedPatternsAndDelaysChangeTheOutcome() {
        ClansConfig.Parse p = new ClansConfig.Parse();
        p.sentPattern = "enviado\\s+a\\s+1";
        p.limitPattern = "tope";
        p.zeroPlayersPattern = "a\\s+0";
        p.retryLimitMinuteSeconds = 30;
        p.retryLimitDefaultSeconds = 7200;
        assertEquals(CourierResult.Status.SENT, ConsoleCourierPort.parse(List.of("Enviado a 1 jugador"), p).status());
        assertEquals(CourierResult.Status.LIMIT, ConsoleCourierPort.parse(List.of("llegaste al tope"), p).status());
        assertEquals(CourierResult.Status.UNKNOWN, ConsoleCourierPort.parse(List.of("Sent preset gift to 1 players"), p).status(), "the old text no longer matches");
        assertEquals(30L, DefaultPrizeWorker.limitDelaySeconds("minute", p));
        assertEquals(7200L, DefaultPrizeWorker.limitDelaySeconds("daily", p));
        assertTrue(p.zero().matcher("a 0 jugadores").find());
    }

    @Test
    void sendRateFollowsPerMinuteLive() {
        ClansConfig c = new ClansConfig();
        assertEquals(12_000L, DefaultPrizeWorker.tickMs(c), "5 per minute = the old 12 s");
        c.courier.perMinute = 20;
        assertEquals(3_000L, DefaultPrizeWorker.tickMs(c));
        c.courier.perMinute = 600;
        assertEquals(2_000L, DefaultPrizeWorker.tickMs(c), "never faster than every 2 s");
        c.courier.perMinute = 0;
        assertEquals(60_000L, DefaultPrizeWorker.tickMs(c));
    }
}
