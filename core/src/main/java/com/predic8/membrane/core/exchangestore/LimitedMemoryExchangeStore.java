/* Copyright 2009, 2011 predic8 GmbH, www.predic8.com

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
import com.predic8.membrane.core.interceptor.Interceptor.Flow;
import com.predic8.membrane.core.model.*;
import com.predic8.membrane.core.proxies.*;
import org.slf4j.*;

import java.text.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static com.predic8.membrane.core.interceptor.Interceptor.Flow.*;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * @description Stores exchange objects in-memory until a memory threshold is reached. When the threshold is reached and
 * new exchanges arrive then old exchanges will be dropped (starting from oldest ascending) until the exchange can be
 * stored. The LimitedMemoryExchangeStore is the default ExchangeStore Membrane uses.
 */
@MCElement(name="limitedMemoryExchangeStore")
public class LimitedMemoryExchangeStore extends AbstractExchangeStore {

	private static final Logger log = LoggerFactory.getLogger(LimitedMemoryExchangeStore.class);

	/**
	 * Time to block long-polling for new data (milliseconds). Below the default
	 * <code>forceSocketCloseOnHotDeployAfter</code>, so a pending long poll does not delay a reload.
	 */
	public static final int WAIT_FOR_MODIFICATION_MS = 25_000;

	private int maxSize = 1_000_000;
	private int maxBodySize = 100_000;

	private final AtomicInteger currentSize = new AtomicInteger(0);

	private BodyCollectingMessageObserver.Strategy bodyExceedingMaxSizeStrategy = BodyCollectingMessageObserver.Strategy.TRUNCATE;

	/**
	 * EVERY time that exchanges or inflight is changed, modify() MUST be called afterwards
	 */

	private final Queue<AbstractExchange> exchanges = new ConcurrentLinkedQueue<>();
	private final Queue<AbstractExchange> inflight = new ConcurrentLinkedQueue<>();

	private long lastModification = System.currentTimeMillis();

	public void snap(final AbstractExchange exc, final Flow flow) {
		newSnap(exc, flow);
		notifyListenersOnExchangeAdd(exc.getProxy(), exc);
	}

	private void newSnap(AbstractExchange exc, Flow flow) {
		try {
			if (flow == REQUEST) {
				AbstractExchange excCopy = getOrCreateSnapshot(exc);

				// Attach the request before the call is listed, so no reader sees it without one.
				if (exc.getRequest() != null)
					excCopy.setRequest(exc.getRequest().createSnapshot(() -> {
						{
							currentSize.getAndAdd(- excCopy.resetHeapSizeEstimation() + excCopy.getHeapSizeEstimation());
							log.debug("newSnap currentSize: " + currentSize);
							modify();
						}
					}, bodyExceedingMaxSizeStrategy, maxBodySize));
				store(exc, excCopy, flow);

				exc.addExchangeViewerListener(new AbstractExchangeViewerListener() {
					@Override
					public void setExchangeFinished() {
						try {
							snapInternal(exc, RESPONSE);
						} catch (Exception e) {
							log.error("Error snapping exchange", e);
						}
					}
				});
			} else {
				AbstractExchange excCopy = getOrCreateSnapshot(exc);

				if (exc.getResponse() != null)
					excCopy.setResponse(exc.getResponse().createSnapshot(() -> {
						currentSize.getAndAdd(- excCopy.resetHeapSizeEstimation() + excCopy.getHeapSizeEstimation());
						log.debug("newSnap currentSize: " + currentSize);
						modify();
					}, bodyExceedingMaxSizeStrategy, maxBodySize));
				store(exc, excCopy, flow);
			}
		} catch (Exception e) {
			log.warn("exception during snapshotting: ", e);
			throw new RuntimeException(e);
		}
	}

	private AbstractExchange snapInternal(AbstractExchange orig, Flow flow) {
		return store(orig, getOrCreateSnapshot(orig), flow);
	}

	private AbstractExchange getOrCreateSnapshot(AbstractExchange orig) {
		AbstractExchange exc = getExchangeById(orig.getId());

		if (exc == null) {
			exc = orig.createSnapshot(null, null, 0);
			AbstractExchange exc2 = exc;
			exc.addExchangeViewerListener(new AbstractExchangeViewerListener() {
				@Override
				public void addRequest(Request request) {
					currentSize.getAndAdd(- exc2.resetHeapSizeEstimation() + exc2.getHeapSizeEstimation());
					log.debug("addRequest currentSize: " + currentSize);
				}

				@Override
				public void addResponse(Response response) {
					currentSize.getAndAdd(- exc2.resetHeapSizeEstimation() + exc2.getHeapSizeEstimation());
					log.debug("addResponse currentSize: " + currentSize);
				}
			});
		}
		return exc;
	}
	/**
	 * Lists the snapshot as in flight or completed and signals the change to waiting readers.
	 */
	private AbstractExchange store(AbstractExchange orig, AbstractExchange exc, Flow flow) {
		makeSpaceIfNeeded(exc);

		if (flow == REQUEST) {
			if (inflight.add(exc))
				currentSize.getAndAdd(exc.getHeapSizeEstimation());
		} else {
			if (inflight.remove(exc))
				currentSize.getAndAdd(- exc.getHeapSizeEstimation());
			if (!exchanges.contains(exc)) {
				exchanges.add(exc);
				currentSize.getAndAdd(exc.getHeapSizeEstimation());
			}
			Exchange.updateCopy(orig, exc, null, null, 0);
		}
		modify();

		return exc;
	}

	public  void remove(AbstractExchange exc) {
		exchanges.remove(exc);
		modify();
	}

	public  void removeAllExchanges(Proxy proxy) {
		exchanges.removeAll(getExchangeList(proxy.getKey()));
		modify();
	}

	private  List<AbstractExchange> getExchangeList(RuleKey key) {
		List<AbstractExchange> c = new ArrayList<>();
		for (AbstractExchange exc : inflight) {
			if (exc.getProxy().getKey().equals(key)) {
				c.add(exc);
			}
		}
		for(AbstractExchange exc : exchanges) {
			if (exc.getProxy().getKey().equals(key)) {
				c.add(exc);
			}
		}
		return c;
	}

	public  AbstractExchange[] getExchanges(RuleKey ruleKey) {
		return getExchangeList(ruleKey).toArray(new AbstractExchange[0]);
	}

	public  int getNumberOfExchanges(RuleKey ruleKey) {
		return getExchangeList(ruleKey).size();
	}

	public  StatisticCollector getStatistics(RuleKey key) {
		StatisticCollector statistics = new StatisticCollector(false);
		List<AbstractExchange> exchangesList = getExchangeList(key);
		if (exchangesList.isEmpty())
			return statistics;

		for (AbstractExchange abstractExchange : exchangesList)
			statistics.collectFrom(abstractExchange);

		return statistics;
	}

	public  Object[] getAllExchanges() {
		return exchanges.toArray(new AbstractExchange[0]);
	}

	public  List<AbstractExchange> getAllExchangesAsList() {
		List<AbstractExchange> ret = new LinkedList<>();

		for (AbstractExchange ex : inflight) {
			Exchange newEx = new Exchange(null);
			newEx.setId(ex.getId());
			newEx.setRequest(ex.getRequest());
			newEx.setProxy(ex.getProxy());
			newEx.setDestinations(new ArrayList<>(ex.getDestinations()));
			newEx.setUsedDestination(ex.getUsedDestination());
			newEx.setRemoteAddr(ex.getRemoteAddr());
			newEx.setTime(ex.getTime());
			newEx.setTimeReqSent(ex.getTimeReqSent() != 0 ? ex.getTimeReqSent() : ex.getTimeReqReceived());
			newEx.setTimeResReceived(System.currentTimeMillis());
			ret.add(newEx);
		}
		ret.addAll(exchanges);

		return ret;
	}

	public  void removeAllExchanges(AbstractExchange[] candidates) {
		exchanges.removeAll(Arrays.asList(candidates));
		modify();
	}


	@Override
	public  AbstractExchange getExchangeById(long id) {
		return exchanges.stream().filter(exc -> exc.getId() == id).findAny()
				.orElseGet(() ->
						inflight.stream().filter(exc -> exc.getId() == id).findAny()
								.orElse(null));
	}

	public List<AbstractExchange> search(String e) {
		return exchanges.stream().filter(exc -> exc.getRequest().getBodyAsStringDecoded().contains(e) ).toList();
	}

	@Override
	public  List<? extends ClientStatistics> getClientStatistics() {
		Map<String, ClientStatisticsCollector> clients = new HashMap<>();

		for (AbstractExchange exc : getAllExchangesAsList()) {
			if (!clients.containsKey(exc.getRemoteAddr())) {
				clients.put(exc.getRemoteAddr(), new ClientStatisticsCollector(exc.getRemoteAddr()));
			}
			clients.get(exc.getRemoteAddr()).collect(exc);
		}
		return new ArrayList<ClientStatistics>(clients.values());
	}

	public  int getCurrentSize() {
		return exchanges.stream().map(AbstractExchange::getHeapSizeEstimation).reduce(0, Integer::sum);
	}

	public  Long getOldestTimeResSent() {
		AbstractExchange exc = exchanges.peek();
		return exc == null ? null : exc.getTimeResSent();
	}

	private  void makeSpaceIfNeeded(AbstractExchange exc) {
		while (!hasEnoughSpace(exc)) {
			AbstractExchange removedExc = exchanges.poll();
			if (removedExc == null)
				break;
			currentSize.getAndAdd( - removedExc.getHeapSizeEstimation());
		}
	}

	private boolean hasEnoughSpace(AbstractExchange exc) {
		return exc.getHeapSizeEstimation()+getCurrentSize() <= maxSize;
	}

	public int getMaxSize() {
		return maxSize;
	}

	static final int additionalMemoryToAddInMb = 100;

	/**
	 * @description Threshold limit in bytes until old exchanges are dropped.
	 * @example 1048576<i>(1Mb)</i>
	 * @default 1000000
	 */
	@MCAttribute
	public void setMaxSize(int maxSize) {
		this.maxSize = maxSize;
		if(this.maxSize > (Runtime.getRuntime().totalMemory()-additionalMemoryToAddInMb*1024*1024))
			showWarningNotEnoughMemory();
	}

	private void showWarningNotEnoughMemory() {

		String separator = "=========================================================================================";
		log.warn(separator);
		log.warn(separator);
		log.warn("You current LimitedMemoryExchangeStore max size is near the max available JVM heap space.");
		log.warn("LimitedMemoryExchangeStore max size: {}",formatTwoDecimals(getLmesMaxSizeInMb()) + "mb");
		log.warn("Java Virtual Machine heap size: {} mb", formatTwoDecimals(getJvmHeapSizeInMb()));
		log.warn("Suggestion: add \"-Xmx{}m\" as additional parameter in the Membrane starter script", Math.round(getLmesMaxSizeInMb()+additionalMemoryToAddInMb+1));
		log.warn(separator);
		log.warn(separator);
	}

	private float getJvmHeapSizeInMb() {
		return ((float)Runtime.getRuntime().totalMemory()/1024)/1024;
	}


	private float getLmesMaxSizeInMb() {
		return ((float)(maxSize) /1024)/1024;
	}

	private String formatTwoDecimals(float number){
		DecimalFormat formatter = new DecimalFormat("#.##");
		return formatter.format(number);
	}

	private synchronized void modify() {
		// Strictly increasing: a reader that saw an earlier change in the same millisecond must not miss this one.
		lastModification = Math.max(System.currentTimeMillis(), lastModification + 1);
		notifyAll();
	}

	@Override
	public  long getLastModified() {
		return lastModification;
	}

	/**
	 * Wait until the store is modified, for at most {@link #WAIT_FOR_MODIFICATION_MS} milliseconds.
	 * <p>
	 * The value is an opaque token, not a time: it can run ahead of wall time, and after a restart the client
	 * still holds a token of the old store. Any token other than the current one returns immediately.
	 * @param lastKnownModification last observed {@code lastModification} token
	 */
	@Override
	public void waitForModification(long lastKnownModification) throws InterruptedException {
		waitForModification(lastKnownModification, WAIT_FOR_MODIFICATION_MS);
	}

	/**
	 * Wait until the store is modified or the time limit elapses. The limit lets a long poll end without a
	 * modification, e.g. during a reload, when the ports are closed and no new exchange can arrive.
	 * Handles spurious wakeups by re-checking {@code lastModification}.
	 * @param lastKnownModification last observed {@code lastModification} token
	 * @param maxWaitMillis how long to wait at most
	 */
	void waitForModification(final long lastKnownModification, final long maxWaitMillis) throws InterruptedException {
		final var deadline = System.nanoTime() + MILLISECONDS.toNanos(maxWaitMillis);
		synchronized (this) {
			while (lastKnownModification == lastModification) {
				final var remaining = deadline - System.nanoTime();
				if (remaining <= 0) {
					log.debug("No modification within {} ms (lastKnown={}, lastModification={}).", maxWaitMillis, lastKnownModification, lastModification);
					return;
				}
				NANOSECONDS.timedWait(this, remaining);
			}
		}
	}

	public int getMaxBodySize() {
		return maxBodySize;
	}

	/**
	 * @description <p>Maximum body size limit in bytes. If bodies are collected, which exceed this limit, the
	 * strategy determines, what happens.</p>
	 * @default 100000
	 */
	@MCAttribute
	public void setMaxBodySize(int maxBodySize) {
		this.maxBodySize = maxBodySize;
	}

	public BodyCollectingMessageObserver.Strategy getBodyExceedingMaxSizeStrategy() {
		return bodyExceedingMaxSizeStrategy;
	}

	/**
	 * @description The strategy to use (TRUNCATE or ERROR) when a HTTP message body is larger than the <tt>maxBodySize</tt>.
	 * <tt>TRUNCATE</tt> means that only the first bytes are kept in memory. <tt>ERROR</tt> means that HTTP requests
	 * exceeding this limit will cause an error and not be processed any further: If the request exceeds the limit, it will
	 * not be processed further; if the response exceeds the limit, it will not be processed further. ("Further processing"
	 * usually includes transmission over a network.)
	 * @default TRUNCATE
	 */
	@MCAttribute
	public void setBodyExceedingMaxSizeStrategy(BodyCollectingMessageObserver.Strategy bodyExceedingMaxSizeStrategy) {
		this.bodyExceedingMaxSizeStrategy = bodyExceedingMaxSizeStrategy;
	}
}
