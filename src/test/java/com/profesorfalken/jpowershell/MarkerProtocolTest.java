/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.profesorfalken.jpowershell;

import org.junit.Assert;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringReader;

/** Unit tests for the response protocol; they run on every operating system. */
public class MarkerProtocolTest {

    private static final String MARKER = "JPWS-test";

    @Test
    public void successfulResponseContainsOutputAndStatus() throws Exception {
        PowerShellResponse response = response("hola\n\n" + MARKER + ":True\n", true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
        Assert.assertEquals("hola\n", response.getCommandOutput());
    }

    @Test
    public void failedCommandIsNotAnInfrastructureError() throws Exception {
        PowerShellResponse response = response("boom\n\n" + MARKER + ":False\n", true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.FAILURE, response.getCommandStatus());
        Assert.assertEquals("boom\n", response.getCommandOutput());
    }

    @Test
    public void commandWithoutOutputFinishes() throws Exception {
        PowerShellResponse response = response("\n" + MARKER + ":True\n", true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals("", response.getCommandOutput());
    }

    @Test
    public void markerCanBeSplitAcrossReads() throws Exception {
        String raw = "first\nsecond\n\n" + MARKER + ":True\n";
        BufferedReader reader = new BufferedReader(new ChunkedReader(raw, 3), 1);

        PowerShellResponse response = processor(reader, true).call();

        Assert.assertFalse(response.isError());
        Assert.assertEquals("first\nsecond\n", response.getCommandOutput());
    }

    @Test
    public void statusCanArriveInReadsAfterTheMarker() throws Exception {
        String raw = "out\n\n" + MARKER + ":True\n";
        BufferedReader reader = new BufferedReader(new ChunkedReader(raw, 1), 1);

        PowerShellResponse response = processor(reader, true).call();

        Assert.assertFalse(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.SUCCESS, response.getCommandStatus());
        Assert.assertEquals("out\n", response.getCommandOutput());
    }

    @Test
    public void splitCrlfDoesNotContaminateTheNextResponse() throws Exception {
        String esc = "\u001B";
        String raw = "one\r\n\r\n" + MARKER + ":True\r\n" + esc + "[?1h"
                + "two\r\n\r\n" + MARKER + ":False\r\n";
        ChunkedReader chunks = new ChunkedReader(raw, 1);
        BufferedReader reader = new BufferedReader(chunks, 1);

        PowerShellResponse first = processor(reader, true).call();
        PowerShellResponse second = processor(reader, true).call();

        Assert.assertEquals(PowerShellCommandStatus.SUCCESS, first.getCommandStatus());
        Assert.assertEquals("one\r\n", first.getCommandOutput());
        Assert.assertEquals("Second response: error=" + second.isError() + ", output="
                        + second.getCommandOutput().replace("\r", "\\r").replace("\n", "\\n"),
                PowerShellCommandStatus.FAILURE, second.getCommandStatus());
        Assert.assertEquals("two\r\n", second.getCommandOutput());
    }

    @Test
    public void eofBeforeMarkerIsAnErrorAndPreservesPartialOutput() throws Exception {
        PowerShellResponse response = response("partial\n", false);

        Assert.assertTrue(response.isError());
        Assert.assertFalse(response.isTimeout());
        Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
        Assert.assertEquals("partial\n", response.getCommandOutput());
    }

    @Test
    public void malformedStatusIsAnError() throws Exception {
        PowerShellResponse response = response("out\n\n" + MARKER + ":Perhaps\n", true);

        Assert.assertTrue(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
        Assert.assertEquals("out\n", response.getCommandOutput());
    }

    @Test
    public void unknownStatusAlsoRemovesTheProtocolSeparator() throws Exception {
        PowerShellResponse response = response("before\n\n" + MARKER + ":UNKNOWN\n", true);

        Assert.assertTrue(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
        Assert.assertEquals("before\n", response.getCommandOutput());
    }

    @Test
    public void truncatedCrlfTrailerIsAnError() throws Exception {
        PowerShellResponse response = response("out\n\n" + MARKER + ":True\r", false);

        Assert.assertTrue(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
        Assert.assertEquals("out\n", response.getCommandOutput());
    }

    @Test
    public void carriageReturnWithoutLineFeedIsMalformed() throws Exception {
        PowerShellResponse response = response("out\n\n" + MARKER + ":True\rX", true);

        Assert.assertTrue(response.isError());
        Assert.assertEquals(PowerShellCommandStatus.UNKNOWN, response.getCommandStatus());
        Assert.assertEquals("out\n", response.getCommandOutput());
    }

    @Test
    public void outputWithoutTrailingNewlineIsNotGluedToMarker() throws Exception {
        PowerShellResponse response = response("progreso\n" + MARKER + ":True\n", true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals("progreso", response.getCommandOutput());
    }

    @Test
    public void intentionalTrailingBlankLinesArePreserved() throws Exception {
        PowerShellResponse response = response("a\n\n\n\n" + MARKER + ":True\n", true);

        Assert.assertEquals("a\n\n\n", response.getCommandOutput());
    }

    @Test
    public void windowsLineEndingsAreHandled() throws Exception {
        PowerShellResponse response = response("out\r\n\r\n" + MARKER + ":True\r\n", true);

        Assert.assertEquals("out\r\n", response.getCommandOutput());
    }

    @Test
    public void intentionalWindowsBlankLineIsPreserved() throws Exception {
        PowerShellResponse response = response("out\r\n\r\n\r\n" + MARKER + ":True\r\n", true);

        Assert.assertEquals("out\r\n\r\n", response.getCommandOutput());
    }

    @Test
    public void userCarriageReturnBeforeUnixSeparatorIsPreserved() throws Exception {
        PowerShellResponse response = response("abc\r\n" + MARKER + ":True\n", true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals("abc\r", response.getCommandOutput());
    }

    @Test
    public void userLineFeedBeforeWindowsSeparatorIsPreserved() throws Exception {
        PowerShellResponse response = response("abc\n\r\n" + MARKER + ":True\r\n", true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals("abc\n", response.getCommandOutput());
    }

    @Test
    public void ansiSequencesAreRemovedWithoutLosingOutput() throws Exception {
        String esc = "\u001B";
        String raw = esc + "[?1h" + esc + "[?1lout\n\n" + esc + "[?1h"
                + MARKER + ":True\n" + esc + "[?1h";

        PowerShellResponse response = response(raw, true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals("out\n", response.getCommandOutput());
        Assert.assertFalse(response.getCommandOutput().contains(esc));
    }

    @Test
    public void largeOutputIsNotTruncated() throws Exception {
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            output.append("line").append(i).append('\n');
        }
        String raw = output.append('\n').append(MARKER).append(":True\n").toString();

        PowerShellResponse response = response(raw, true);

        Assert.assertFalse(response.isError());
        Assert.assertEquals(2000, response.getCommandOutput().split("\\n").length);
    }

    private static PowerShellResponse response(String raw, boolean alive) throws Exception {
        return processor(new BufferedReader(new StringReader(raw)), alive).call();
    }

    private static PowerShellCommandProcessor processor(BufferedReader reader, boolean alive) {
        return new PowerShellCommandProcessor(reader, new FakeProcess(alive), 1, MARKER);
    }

    private static final class ChunkedReader extends Reader {
        private final String content;
        private final int chunkSize;
        private int position;

        private ChunkedReader(String content, int chunkSize) {
            this.content = content;
            this.chunkSize = chunkSize;
        }

        @Override
        public int read(char[] buffer, int offset, int length) {
            if (position >= content.length()) {
                return -1;
            }
            int count = Math.min(Math.min(length, chunkSize), content.length() - position);
            content.getChars(position, position + count, buffer, offset);
            position += count;
            return count;
        }

        @Override
        public boolean ready() {
            return true;
        }

        @Override
        public void close() {
            // Nothing to close.
        }
    }

    private static final class FakeProcess extends Process {
        private final boolean alive;

        private FakeProcess(boolean alive) {
            this.alive = alive;
        }

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {
            // Nothing to destroy.
        }

        @Override
        public boolean isAlive() {
            return alive;
        }
    }
}
