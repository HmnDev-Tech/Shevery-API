package rikka.shizuku.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Host tests use real POSIX child processes, pipes and exit status. */
public class CommandCaptureTest {
    private static final int LIMIT = 256 * 1024;

    @BeforeClass
    public static void requirePosix() {
        assumeTrue(new File("/bin/sh").canExecute());
    }

    private static CommandCapture run(String script) throws IOException {
        return CommandCapture.start(new String[]{"/bin/sh", "-c", script}, null, null, LIMIT);
    }

    @Test(timeout = 10000)
    public void keepsDrainingBothStreamsBeyondLimit() throws Exception {
        try (CommandCapture command = run("dd if=/dev/zero bs=8192 count=128 2>/dev/null & "
                + "dd if=/dev/zero bs=8192 count=128 >&2 2>/dev/null || exit 1; "
                + "wait $! || exit 2; exit 23")) {
            assertTrue(command.process.waitFor(5, TimeUnit.SECONDS));
            command.awaitOutput();
            assertEquals(23, command.process.exitValue());
            assertArrayEquals(new byte[LIMIT], command.stdout.toByteArray());
            assertArrayEquals(new byte[LIMIT], command.stderr.toByteArray());
        }
    }

    @Test(timeout = 5000)
    public void closesStdinAndPreservesSeparatedOutput() throws Exception {
        try (CommandCapture command = run("cat; printf ok; printf error >&2")) {
            assertTrue(command.waitForLegacy(2000));
            command.awaitOutput();
            assertArrayEquals("ok".getBytes(StandardCharsets.UTF_8), command.stdout.toByteArray());
            assertArrayEquals("error".getBytes(StandardCharsets.UTF_8), command.stderr.toByteArray());
        }
    }

    @Test(timeout = 5000)
    public void timeoutClosesRunningProcess() throws Exception {
        Process process;
        try (CommandCapture command = run("exec sleep 20")) {
            process = command.process;
            assertFalse(command.waitForLegacy(20));
        }
        assertTrue(process.waitFor(2, TimeUnit.SECONDS));
    }

    @Test(timeout = 5000)
    public void interruptionReleasesProcessAndReaders() throws Exception {
        CommandCapture command = run("exec sleep 20");
        try (command) {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> command.waitForLegacy(2000));
        } finally {
            Thread.interrupted();
        }
        command.awaitOutput();
        assertTrue(command.process.waitFor(2, TimeUnit.SECONDS));
    }

    @Test(timeout = 10000)
    public void rejectsBeforeSpawnAndRecoversAfterFailedStartsAndExit() throws Exception {
        for (int i = 0; i <= CommandCapture.MAX_CONCURRENT; i++) {
            assertThrows(IOException.class, () -> CommandCapture.start(
                    new String[]{"/dev/null/invalid"}, null, null, LIMIT));
        }
        CommandCapture[] held = new CommandCapture[CommandCapture.MAX_CONCURRENT];
        try {
            for (int i = 0; i < held.length; i++) held[i] = run("exit 0");
            assertThrows(IllegalStateException.class, () -> CommandCapture.start(
                    new String[]{"/dev/null/invalid"}, null, null, LIMIT));
        } finally {
            for (CommandCapture command : held) {
                if (command != null) {
                    command.close();
                    command.awaitOutput();
                }
            }
        }
        try (CommandCapture next = run("exit 0")) {
            assertTrue(next.process.waitFor(2, TimeUnit.SECONDS));
            assertEquals(0, next.process.exitValue());
        }
    }
}
