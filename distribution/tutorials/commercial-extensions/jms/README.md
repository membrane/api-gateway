# Membrane API Gateway Tutorial - JMS

Connect HTTP APIs with message queues: send requests to a queue and process messages from a queue in a flow.

**These tutorials need the commercial Membrane JMS Extension**, see [Get an Extension](../README.md#get-an-extension).

## Preparation

1. Copy these two jars into the `lib` folder of Membrane:
   - `membrane-jms-extension-X.Y.Z.jar`, the extension
   - [artemis-jakarta-client-all-2.57.0.jar](https://repo1.maven.org/maven2/org/apache/artemis/artemis-jakarta-client-all/2.57.0/artemis-jakarta-client-all-2.57.0.jar),
     the JMS client of the broker

2. Start the Apache Artemis broker in this folder. It needs Docker:

   ```
   docker compose up -d
   ```

   The console of the broker is at http://localhost:8161. User and password are `artemis`.

The same preparation is needed if you start Membrane with `run-docker-jms.sh` or `run-docker-jms.cmd`: they mount the
`lib` folder of Membrane into the container.

Started with Java, Membrane logs the warning `Environment variable 'BROKER_HOST' not found`. You can ignore it: the
tutorials then use the broker on `localhost`.

## Tutorials

Each step is explained directly in the configuration file, which is also the Membrane config you run.

1. [10-HTTP-to-Queue.yaml](10-HTTP-to-Queue.yaml) - send the body of an HTTP request to a queue
2. [20-Queue-to-Flow.yaml](20-Queue-to-Flow.yaml) - process the messages of a queue in a flow
3. [30-Queue-to-Queue.yaml](30-Queue-to-Queue.yaml) - forward messages to other queues
4. [40-Queue-to-Backend.yaml](40-Queue-to-Backend.yaml) - deliver messages to an HTTP backend

Stop the broker with `docker compose down`. This also deletes the messages.
