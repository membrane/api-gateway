/* Copyright 2009, 2012 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.exchangestore;

import com.predic8.membrane.annot.*;
import com.predic8.membrane.core.exchange.*;
import com.predic8.membrane.core.http.*;
import com.predic8.membrane.core.interceptor.Interceptor.*;
import com.predic8.membrane.core.proxies.*;
import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.TimerManager;
import org.apache.commons.io.*;
import org.slf4j.*;

import java.io.*;
import java.nio.file.*;
import java.text.*;
import java.util.*;
import java.util.concurrent.atomic.*;

import static com.predic8.membrane.core.util.TimerTaskUtil.createTimerTask;
import static com.predic8.membrane.core.util.xml.XMLTextUtil.*;
import static java.nio.charset.StandardCharsets.*;
import static java.util.Calendar.*;

/**
 * The output file is UTF-8 encoded.
 */
@MCElement(name = "fileExchangeStore")
public class FileExchangeStore extends AbstractExchangeStore {

    private static final Logger log = LoggerFactory.getLogger(FileExchangeStore.class
            .getName());

    private static final AtomicInteger counter = new AtomicInteger();

    private static final String DATE_FORMAT = "'h'HH'm'mm's'ss'ms'SSS";

    private static final ThreadLocal<DateFormat> dateFormat = new ThreadLocal<>();

    private static final String separator = FileSystems.getDefault().getSeparator();

    public static final String MESSAGE_FILE_PATH = "message.file.path";

    private String dir;

    private boolean raw = false;
    private boolean saveBodyOnly = false;
    private int maxDays = -1;

    private TimerManager cleanupTimerManager;

    @Override
    public synchronized void init(Router router) {
        super.init(router);

        if (this.maxDays < 0) {
            return; // don't do anything if this feature is deactivated
        }

        final var timerManager = router.getTimerManager();
        if (timerManager == cleanupTimerManager)
            return;
        cleanupTimerManager = timerManager;

        // schedule first run for the night
        Calendar firstRun = Calendar.getInstance();
        firstRun.set(Calendar.HOUR_OF_DAY, 3);
        firstRun.set(Calendar.MINUTE, 14);

        // schedule for the next day if the scheduled execution time is before now
        if (firstRun.before(Calendar.getInstance()))
            firstRun.add(DAY_OF_MONTH, 1);

        timerManager.schedulePeriodicTask(createTimerTask(() -> {
                    try {
                        deleteOldFolders(Calendar.getInstance());
                    } catch (IOException | RuntimeException e) {
                        // An uncaught exception would cancel the router's shared timer and all its tasks.
                        log.error("Could not clean up old exchange files in {}.", dir, e);
                    }
                }),
                Math.max(0, firstRun.getTimeInMillis() - System.currentTimeMillis()),
                24 * 60 * 60 * 1000,        // one day
                "Clean up old log files"
        );
    }

    public void snap(final AbstractExchange exc, final Flow flow) {
        try {
            Message m = flow == Flow.REQUEST ? exc.getRequest() : exc.getResponse();
            // TODO: [fix me] support multi-snap
            // TODO: [fix me] snap message headers *here*, not in observer
            if (m != null)
                m.addObserver(new SnapshottingObserver(exc, flow));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void snapInternal(AbstractExchange exc, Flow flow, AbstractBody body) {
        int fileNumber = counter.incrementAndGet();

        StringBuilder buf = getDirectoryNameBuffer(exc.getTime());

        File directory = new File(buf.toString());

        //noinspection ResultOfMethodCallIgnored
        directory.mkdirs();

        if (directory.exists() && directory.isDirectory()) {
            buf.append(separator);
            buf.append(getDateFormat().format(exc.getTime().getTime()));
            buf.append("-");
            buf.append(fileNumber);
            exc.setProperty(MESSAGE_FILE_PATH, buf.toString());
            buf.append("-");
            StringBuilder buf2 = new StringBuilder(buf);
            buf.append("Request.msg");
            buf2.append("Response.msg");
            try {
                switch (flow) {
                    case REQUEST -> writeFile(exc.getRequest(), buf.toString(), body);
                    case ABORT, RESPONSE -> {
                        if (exc.getResponse() != null)
                            writeFile(exc.getResponse(), buf2.toString(), body);
                    }
                }
            } catch (Exception e) {
                log.error("While writing {} {} to a file.", exc.getRequest().getUri(), flow, e);
            }
        } else {
            log.error("Directory does not exists or file is not a directory: {}", buf);
        }

    }

    private StringBuilder getDirectoryNameBuffer(Calendar time) {
        StringBuilder buf = new StringBuilder();
        buf.append(dir);
        buf.append(separator);
        buf.append(time.get(Calendar.YEAR));
        buf.append(separator);
        buf.append((time.get(Calendar.MONTH) + 1));
        buf.append(separator);
        buf.append(time.get(DAY_OF_MONTH));
        return buf;
    }

    private static DateFormat getDateFormat() {
        DateFormat df = dateFormat.get();
        if (df == null) {
            df = new SimpleDateFormat(DATE_FORMAT);
            dateFormat.set(df);
        }
        return df;
    }

    private void writeFile(Message msg, String path, AbstractBody body) throws Exception {
        File file = new File(path);

        //noinspection ResultOfMethodCallIgnored
        file.createNewFile();

        try (FileOutputStream os = new FileOutputStream(file)) {
            if (raw || !saveBodyOnly) {
                msg.writeStartLine(os);
                msg.getHeader().write(os);
                os.write(Constants.CRLF_BYTES);
            }

            if (raw) {
                IOUtils.copy(body.getContentAsStream(), os);
            } else {
                if (msg.isXML()) {
                    os.write(formatXML(body.getContentAsStream(), /*asHTML*/ false).getBytes(UTF_8));
                    return;
                }
                IOUtils.copy(body.getContentAsStream(), os);
            }
        }
    }

    public void deleteOldFolders(Calendar now) throws IOException {
        if (this.maxDays < 0) {
            return; // don't do anything if this feature is deactivated
        }

        now.add(DAY_OF_MONTH, -maxDays);

        ArrayList<File> folders3 = new DepthWalker(3).getDirectories(new File(dir));

        ArrayList<File> deletion = new ArrayList<>();

        for (File f : folders3) {
            int day = Integer.parseInt(f.getName());
            int mon = Integer.parseInt(f.getParentFile().getName());
            int year = Integer.parseInt(f.getParentFile().getParentFile().getName());
            Calendar folderTime = Calendar.getInstance();
            folderTime.clear();
            folderTime.set(year, mon - 1, day);
            if (folderTime.before(now)) {
                deletion.add(f);
            }
        }

        for (File d : deletion) {
            FileUtils.deleteDirectory(d);
        }
    }

    public AbstractExchange[] getExchanges(RuleKey ruleKey) {
        throw new RuntimeException(
                "Method getExchanges() is not supported by FileExchangeStore");
    }

    public void remove(AbstractExchange exchange) {
        throw new RuntimeException(
                "Method remove() is not supported by FileExchangeStore");
    }

    public void removeAllExchanges(Proxy proxy) {
        // ignore: files are not stored per API, maxDays cleans them up
    }

    public StatisticCollector getStatistics(RuleKey ruleKey) {
        return null;
    }

    public Object[] getAllExchanges() {
        return null;
    }

    public List<AbstractExchange> getAllExchangesAsList() {
        return null;
    }

    public void removeAllExchanges(AbstractExchange[] exchanges) {
        // ignore
    }

    public String getDir() {
        return dir;
    }

    /**
     * @description Directory where the exchanges are saved.
     * @example logs
     */
    @Required
    @MCAttribute
    public void setDir(String dir) {
        this.dir = dir;
    }

    public boolean isRaw() {
        return raw;
    }

    /**
     * @default false
     * @description If this is true, headers will always be printed (overriding
     * saveBodyOnly) and the body of the exchange won't be
     * formatted nicely.
     * @example true
     */
    @MCAttribute
    public void setRaw(boolean raw) {
        this.raw = raw;
    }

    public boolean isSaveBodyOnly() {
        return saveBodyOnly;
    }

    /**
     * @default false
     * @description If this is true, no headers will be written to the exchange
     * log files.
     * @example true
     */
    @MCAttribute
    public void setSaveBodyOnly(boolean saveBodyOnly) {
        this.saveBodyOnly = saveBodyOnly;
    }

    public int getMaxDays() {
        return maxDays;
    }

    /**
     * @default -1
     * @description Number of days for which exchange logs are preserved. A
     * value smaller than zero deactivates the deletion of old
     * logs.
     * @example 60
     */
    @MCAttribute
    public void setMaxDays(int maxDays) {
        this.maxDays = maxDays;
    }

    private class SnapshottingObserver extends BodyCollectingMessageObserver {
        private final AbstractExchange exc;
        private final Flow flow;

        public SnapshottingObserver(AbstractExchange exc, Flow flow) {
            super(Strategy.ERROR, -1);
            this.exc = exc;
            this.flow = flow;
        }

        public void bodyRequested(AbstractBody body) {
        }

        public void bodyComplete(AbstractBody body) {
            snapInternal(exc, flow, getBody(body));
        }
    }
}
