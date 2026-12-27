# Extending Membrane Tutorial

Extend Membrane with your own Java code: write interceptors and use them in the flow of an API,
or embed Membrane into your own application.

Before you start, make sure you have completed the
[Getting Started](../getting-started) tutorial. You also need JDK 21 or newer and Maven.

## Write your own interceptors

Start with step 10, which also builds the interceptors for the others. The Java code is in
[custom-interceptors](custom-interceptors).

- [10-Hello-World-Interceptor.yaml](10-Hello-World-Interceptor.yaml): change a message and
  configure an interceptor
- [11-Stopwatch-Interceptor.yaml](11-Stopwatch-Interceptor.yaml): work with the request and the
  response of a call
- [12-Status-Page-Interceptor.yaml](12-Status-Page-Interceptor.yaml): initialize an interceptor,
  use a component of the router and answer a request directly
- [13-Health-Check-Interceptor.yaml](13-Health-Check-Interceptor.yaml): access other
  resources with an HTTP client and schedule a task with a timer

If a short script is enough, see the [Scripting](../scripting) tutorial instead.

## Embed Membrane into your application

This part does not depend on the interceptor steps. The Java code is in
[embedding-membrane](embedding-membrane).

- [20-Embedding-Membrane.md](20-Embedding-Membrane.md): start Membrane from your own Java code
