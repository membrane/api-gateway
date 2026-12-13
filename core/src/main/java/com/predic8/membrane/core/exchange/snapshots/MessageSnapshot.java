/* Copyright 2018 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.exchange.snapshots;

import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.util.functionalInterfaces.ExceptionThrowingConsumer;
import org.apache.commons.io.IOUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

public class MessageSnapshot {

    Map<String,String> header = new HashMap<>();
    byte[] body = null;

    /**
     * @param msg the message to snapshot
     * @param bodyCopiedCallback will be called once the body has been filled. if null, the body stream will be read
     *                 into memory immediately.
     * @param aes parameter for the callback
     * @param strategy how to handle body lengths exceeding the {@code limit}.
     * @param limit maximum length of the body.
     */
    public MessageSnapshot(Message msg, ExceptionThrowingConsumer<AbstractExchangeSnapshot> bodyCopiedCallback, AbstractExchangeSnapshot aes, BodyCollectingMessageObserver.Strategy strategy, long limit) throws IOException {
        header = new HashMap<>();
        Stream.of(msg.getHeader().getAllHeaderFields()).forEach(headerField -> {
            String key = headerField.getHeaderName().toString();
            header.merge(key, headerField.getValue(), (a, b) -> a + ", " + b);
        });
        if (bodyCopiedCallback == null) {
            body = readBody(msg, strategy, limit);
        } else {
            msg.addObserver(new SnapshottingObserver(strategy, limit, bodyCopiedCallback, aes));
        }
    }

    public MessageSnapshot() {
    }

    private static byte[] readBody(Message msg, BodyCollectingMessageObserver.Strategy strategy, long limit) throws IOException {
        try (final var in = msg.getBodyAsStreamDecoded()) {
            if (limit == -1)
                return in.readAllBytes();
            // One byte more than the limit tells an over-limit body apart from one of exactly the limit.
            final var read = in.readNBytes((int) Math.min(limit + 1, Integer.MAX_VALUE - 8));
            if (read.length <= limit)
                return read;
            return switch (strategy) {
                case TRUNCATE -> Arrays.copyOf(read, (int) limit);
                case ERROR -> throw new IOException("Body too large. (limit = " + limit + ")");
            };
        }
    }

    public Map<String, String> getHeader() {
        return header;
    }

    public void setHeader(Map<String, String> header) {
        this.header = header;
    }

    public byte[] getBody() {
        return body;
    }

    public void setBody(byte[] body) {
        this.body = body;
    }

    public Header convertHeader(){
        return new Header(header.entrySet().stream()
                .map(entry -> new HeaderField(entry.getKey(), entry.getValue()))
                .toList()
        );
    }

    public AbstractBody convertBody(){
        if(body == null)
            return new EmptyBody();
        return new Body(body);
    }

    private class SnapshottingObserver extends BodyCollectingMessageObserver {
        private final ExceptionThrowingConsumer<AbstractExchangeSnapshot> bodyCopiedCallback;
        private final AbstractExchangeSnapshot aes;

        public SnapshottingObserver(Strategy strategy, long limit, ExceptionThrowingConsumer<AbstractExchangeSnapshot> bodyCopiedCallback, AbstractExchangeSnapshot aes) {
            super(strategy, limit);
            this.bodyCopiedCallback = bodyCopiedCallback;
            this.aes = aes;
        }

        @Override
        public void bodyRequested(AbstractBody body) {

        }

        @Override
        public void bodyComplete(AbstractBody body2) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try {
                InputStream body1 = getBody(body2).getContentAsStream();
                IOUtils.copy(body1, baos);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            body = baos.toByteArray();
            try {
                bodyCopiedCallback.accept(aes);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }
}
