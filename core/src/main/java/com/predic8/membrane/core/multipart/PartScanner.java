/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.multipart;

import com.predic8.membrane.core.http.Header;
import com.predic8.membrane.core.http.Message;
import com.predic8.membrane.core.util.MessageUtil;
import jakarta.mail.internet.ParseException;
import org.apache.commons.fileupload.MultipartStream;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.regex.Pattern;

import static com.predic8.membrane.core.multipart.MultipartUtil.boundaryOf;
import static com.predic8.membrane.core.multipart.MultipartUtil.isMultipart;
import static java.io.OutputStream.nullOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Traverses a multipart message part by part, letting the caller decide from each part's header
 * whether its body is needed at all. Use this over {@link MultipartUtil#split} whenever the parts
 * can be large or only some of them are of interest.
 *
 * <p>Skipping a part only avoids a copy of it. The body of the message itself is kept in memory, including the skipped
 * parts, because it may still have to be forwarded. To bound that, limit the length of the body before, e.g. with the
 * <code>limit</code> plugin.</p>
 *
 * <p>Example:
 * <pre>{@code
 * PartScanner.forEachPart(exchange.getRequest(), 1024 * 1024, new PartScanner.PartHandler() {
 *     public PartAction decide(Header partHeader) {
 *         return isJson(partHeader.getContentType()) ? PartAction.INSPECT : PartAction.SKIP;
 *     }
 *     public void handle(Part part) {
 *         // only the JSON parts ever reach this point, and each is bounded
 *     }
 * });
 * }</pre>
 */
public class PartScanner {

    private static final Pattern BARE_LINE_BREAK = Pattern.compile("(?<!\r)\n|\r(?!\n)");

    /** What is checked in addition to the structure of the body. */
    private enum Checks {
        NONE,
        /** Rejects nested multiparts and transfer encodings that are not supported. */
        SUPPORTED_PARTS,
        /** Like SUPPORTED_PARTS, and rejects content after the closing delimiter. */
        FORM
    }

    /** What {@link PartHandler} wants done with a part, decided from its header alone. */
    public enum PartAction {
        /** Buffer the body (bounded) and pass it to {@link PartHandler#handle}. */
        INSPECT,
        /** Read over the body without copying it, and continue with the next part. */
        SKIP,
        /** Stop the traversal immediately; no further part is passed to the handler or copied. */
        STOP
    }

    /**
     * Decides from a part's header alone whether its body is needed, so that unwanted parts are
     * never copied.
     */
    public interface PartHandler {
        PartAction decide(Header partHeader);

        void handle(Part part) throws IOException;
    }

    /**
     * Passes the parts of a multipart message to a handler, copying at most one part body at a time.
     * Parts the handler does not want are not copied, and a part exceeding {@code maxPartSize} aborts
     * the traversal instead of being copied whole. The body of the message itself stays in memory.
     *
     * <p>XOP/MTOM messages are traversed as their raw parts and are deliberately not reassembled:
     * reassembly would have to buffer every attachment and a base64-inflated copy of it before the
     * handler could decide anything. Callers that need the reassembled document (schema validation,
     * for example) use {@link XOPReconstitutor} directly.</p>
     *
     * <p>Content-Encodings (gzip, deflate, brotli) are decoded; the bodies passed to the handler are
     * the logical content.</p>
     *
     * @param message     a multipart request or response
     * @param maxPartSize maximum number of bytes a single part's body may occupy
     * @throws IOException    on I/O or parse errors, if a part is itself multipart, or, as
     *                        {@link PartTooLargeException}, if a part exceeds {@code maxPartSize}
     * @throws ParseException if the Content-Type header cannot be parsed
     */
    public static void forEachPart(Message message, int maxPartSize, PartHandler handler) throws IOException, ParseException {
        forEachPart(message, boundaryOf(message), maxPartSize, handler);
    }

    /**
     * Streams the parts to a handler using an explicit boundary, for callers that know it already.
     *
     * @see #forEachPart(Message, int, PartHandler)
     */
    @SuppressWarnings("deprecation")
    public static void forEachPart(Message message, String boundary, int maxPartSize, PartHandler handler) throws IOException {
        forEachPart(message, boundary, maxPartSize, handler, Checks.SUPPORTED_PARTS);
    }

    /**
     * Like {@link #forEachPart(Message, int, PartHandler)}, but also fails if anything except whitespace follows the
     * closing delimiter. RFC 2046, 5.1.1 allows it, but forms do not have it, and some recipients read further parts
     * from it.
     */
    static void forEachFormPart(Message message, int maxPartSize, PartHandler handler) throws IOException, ParseException {
        forEachPart(message, boundaryOf(message), maxPartSize, handler, Checks.FORM);
    }

    // Raw traversal for MultipartUtil's recursive transfer-decoding path.
    static void forEachRawPart(Message message, int maxPartSize, PartHandler handler) throws IOException, ParseException {
        forEachPart(message, boundaryOf(message), maxPartSize, handler, Checks.NONE);
    }

    @SuppressWarnings("deprecation")
    private static void forEachPart(Message message, String boundary, int maxPartSize, PartHandler handler,
                                    Checks checks) throws IOException {
        if (boundary.isBlank())
            throw new IOException("Empty multipart boundary");
        // RFC 2046, 5.1.1 allows only ASCII. Recipients encode other characters differently, so each finds other parts.
        if (!boundary.chars().allMatch(c -> c >= ' ' && c <= '~'))
            throw new IOException("Multipart boundary contains characters that are not printable ASCII");
        try (var input = MessageUtil.getContentAsStream(message)) {
            final var ms = createMultipartStream(input, boundary);
            boolean hasNext = ms.skipPreamble();
            while (hasNext) {
                final var headerBlock = ms.readHeaders();
                checkLineBreaks(headerBlock);
                Header partHeader = new Header(headerBlock);
                // Everything that can reject a part is decided from its header, before any body byte is buffered.
                if (checks != Checks.NONE)
                    checkSupported(partHeader);

                switch (handler.decide(partHeader)) {
                    case STOP -> {
                        return;
                    }
                    case SKIP -> ms.readBodyData(new DelimiterGuard(nullOutputStream(), boundary));
                    case INSPECT -> {
                        BoundedOutputStream body = new BoundedOutputStream(maxPartSize);
                        try {
                            ms.readBodyData(new DelimiterGuard(body, boundary));
                        } catch (LimitExceeded e) {
                            throw new PartTooLargeException(partHeader, maxPartSize, e);
                        }
                        handler.handle(new Part(partHeader, body.toByteArray()));
                    }
                }
                hasNext = ms.readBoundary();
            }
            if (checks == Checks.FORM)
                checkNoEpilogue(ms, input);
        }
    }

    @SuppressWarnings("deprecation")
    private static MultipartStream createMultipartStream(InputStream input, String boundary) throws IOException {
        try {
            return new MultipartStream(input, boundary.getBytes(UTF_8));
        } catch (IllegalArgumentException e) {
            // The boundary does not fit into the buffer of the stream
            throw new IOException("Multipart boundary is too long", e);
        }
    }

    /**
     * The header of a part ends at the first empty line. Some recipients accept a bare LF or CR as line break, so for
     * them the header ends earlier, and what is a header field here belongs to the body there.
     */
    private static void checkLineBreaks(String headerBlock) throws IOException {
        if (BARE_LINE_BREAK.matcher(headerBlock).find())
            throw new IOException("Malformed multipart part header: a line does not end with CRLF.");
    }

    @SuppressWarnings("deprecation")
    private static void checkNoEpilogue(MultipartStream ms, InputStream input) throws IOException {
        while (true) {
            final byte b;
            try {
                b = ms.readByte();
            } catch (IOException e) {
                if (input.read() == -1)
                    return; // MultipartStream reports the end of the body as an exception
                throw e;
            }
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n')
                throw new IOException("Multipart body has content after the closing delimiter");
        }
    }

    private static void checkSupported(Header partHeader) throws IOException {
        if (isMultipart(partHeader.getContentType()))
            throw new IOException("Nested multipart is not supported: part has Content-Type " + partHeader.getContentType());
        checkContentTransferEncoding(partHeader);
    }

    /** Only binary-safe encodings are supported; base64/QP would corrupt binary parts. */
    private static void checkContentTransferEncoding(Header partHeader) throws IOException {
        String cte = partHeader.getFirstValue("Content-Transfer-Encoding");
        if (cte != null && !cte.equalsIgnoreCase("binary")
                && !cte.equalsIgnoreCase("8bit")
                && !cte.equalsIgnoreCase("7bit")) {
            throw new IOException("Content-Transfer-Encoding '" + cte + "' is not supported.");
        }
    }

    /**
     * Rejects the body of a part if one of its lines starts with the delimiter. A delimiter follows a CRLF (RFC 2046,
     * 5.1.1), so {@link MultipartStream} reads any other one as content. Some recipients also accept it after a bare LF
     * or CR, or as the very first bytes of the body, so for them another part begins there.
     */
    private static class DelimiterGuard extends FilterOutputStream {
        private static final int NOT_AT_LINE_START = -1;

        private final byte[] delimiter;
        /** Number of delimiter bytes the current line starts with, kept across writes. */
        private int matched;

        DelimiterGuard(OutputStream out, String boundary) {
            super(out);
            delimiter = ("--" + boundary).getBytes(UTF_8);
        }

        @Override
        public void write(int b) throws IOException {
            check((byte) b);
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            for (var i = off; i < off + len; i++)
                check(b[i]);
            out.write(b, off, len);
        }

        private void check(byte b) throws IOException {
            if (b == '\r' || b == '\n') {
                matched = 0;
                return;
            }
            if (matched == NOT_AT_LINE_START)
                return;
            if (b != delimiter[matched]) {
                matched = NOT_AT_LINE_START;
                return;
            }
            if (++matched == delimiter.length)
                throw new IOException("Malformed multipart body: a delimiter does not follow a CRLF.");
        }
    }

    /**
     * Buffers up to a fixed number of bytes and fails as soon as that is exceeded, so an oversized
     * part stops the read early instead of being materialised in full.
     */
    private static class BoundedOutputStream extends ByteArrayOutputStream {
        private final int limit;

        BoundedOutputStream(int limit) {
            this.limit = limit;
        }

        @Override
        public synchronized void write(int b) {
            checkRoomFor(1);
            super.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            checkRoomFor(len);
            super.write(b, off, len);
        }

        private void checkRoomFor(int additional) {
            if (size() + additional > limit)
                throw new LimitExceeded();
        }
    }

    /** Unchecked so it can escape {@link java.io.OutputStream#write}; converted by {@link #forEachPart}. */
    private static class LimitExceeded extends RuntimeException {
    }
}
